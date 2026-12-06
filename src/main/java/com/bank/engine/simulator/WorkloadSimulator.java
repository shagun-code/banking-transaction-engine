package com.bank.engine.simulator;

import com.bank.engine.model.TransactionRequest;
import com.bank.engine.model.TransactionResult;
import com.bank.engine.model.TransactionStatus;
import com.bank.engine.model.TransactionType;
import com.bank.engine.service.TransactionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class WorkloadSimulator {
    private static final Logger log = LoggerFactory.getLogger(WorkloadSimulator.class);

    private final DataSource dataSource;
    private final TransactionService transactionService;

    public record BenchmarkMetrics(
            int workers,
            long totalTimeMs,
            long successful,
            long failed,
            long rejected,
            double tps
    ) {}

    public WorkloadSimulator(DataSource dataSource, TransactionService transactionService) {
        this.dataSource = dataSource;
        this.transactionService = transactionService;
    }

    public List<TransactionRequest> generateDeterministicWorkload(int totalCount, String runPrefix) {
        Random random = new Random(42L); // Fixed seed ensures identical workload across 1/5/10/20 thread runs
        List<TransactionRequest> requests = new ArrayList<>(totalCount);

        for (int i = 1; i <= totalCount; i++) {
            // Inject ~2% duplicate transaction IDs to test idempotency under load
            String txnId = (i % 50 == 0 && i > 1)
                    ? runPrefix + "-TXN-" + (i - 1)
                    : runPrefix + "-TXN-" + i;

            int opRoll = random.nextInt(100);
            int acc1Num = random.nextInt(1000) + 1;
            int acc2Num = random.nextInt(1000) + 1;
            if (acc1Num == acc2Num) {
                acc2Num = (acc1Num % 1000) + 1;
            }

            String acc1 = String.format("ACC%04d", acc1Num);
            String acc2 = String.format("ACC%04d", acc2Num);
            BigDecimal amount = BigDecimal.valueOf(100 + random.nextInt(4900));

            if (opRoll < 35) {
                requests.add(new TransactionRequest(txnId, null, acc1, amount, TransactionType.DEPOSIT));
            } else if (opRoll < 70) {
                requests.add(new TransactionRequest(txnId, acc1, null, amount, TransactionType.WITHDRAWAL));
            } else {
                requests.add(new TransactionRequest(txnId, acc1, acc2, amount, TransactionType.TRANSFER));
            }
        }
        return requests;
    }

    public void resetDatabaseState() throws SQLException {
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("TRUNCATE TABLE failed_transaction, transaction_audit, transaction_record RESTART IDENTITY");
            st.execute("UPDATE account SET balance = 500000.00, updated_at = NOW() WHERE account_id ~ '^ACC[0-9]{4}$'");
            conn.commit();
        }
        log.info("Database state reset for deterministic benchmark run");
    }

    public BenchmarkMetrics runBenchmark(int workers, List<TransactionRequest> workload)
            throws InterruptedException, ExecutionException {
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        List<Future<TransactionResult>> futures = new ArrayList<>(workload.size());

        long startNs = System.nanoTime();
        try {
            for (TransactionRequest req : workload) {
                futures.add(executor.submit(() -> transactionService.process(req)));
            }

            long successful = 0;
            long failed = 0;
            long rejected = 0;

            for (Future<TransactionResult> future : futures) {
                TransactionResult result = future.get();
                if (result.status() == TransactionStatus.SUCCESS) {
                    successful++;
                } else if (result.status() == TransactionStatus.FAILED) {
                    failed++;
                } else if (result.status() == TransactionStatus.REJECTED) {
                    rejected++;
                }
            }

            long totalTimeMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
            double tps = (workload.size() * 1000.0) / totalTimeMs;

            log.info("Benchmark completed: workers={} total={} timeMs={} success={} failed={} rejected={} tps={}",
                    workers, workload.size(), totalTimeMs, successful, failed, rejected, String.format("%.2f", tps));

            return new BenchmarkMetrics(workers, totalTimeMs, successful, failed, rejected, tps);
        } finally {
            executor.shutdownNow();
        }
    }
}
