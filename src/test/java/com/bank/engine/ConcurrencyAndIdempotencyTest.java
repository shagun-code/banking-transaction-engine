package com.bank.engine;

import com.bank.engine.config.DatabaseConfig;
import com.bank.engine.model.Account;
import com.bank.engine.model.TransactionRequest;
import com.bank.engine.model.TransactionResult;
import com.bank.engine.model.TransactionStatus;
import com.bank.engine.model.TransactionType;
import com.bank.engine.repository.AccountRepository;
import com.bank.engine.repository.TransactionRepository;
import com.bank.engine.service.TransactionService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrencyAndIdempotencyTest {

    private static HikariDataSource dataSource;
    private static AccountRepository accountRepo;
    private static TransactionService service;

    @BeforeAll
    static void setup() throws Exception {
        dataSource = DatabaseConfig.createDataSource();
        accountRepo = new AccountRepository();
        service = new TransactionService(dataSource, accountRepo, new TransactionRepository());

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("INSERT INTO customer VALUES ('CUST_CONC', 'Concurrency User', 'conc@bank.in', '8888888888') ON CONFLICT DO NOTHING");
            conn.commit();
        }
    }

    @AfterAll
    static void tearDown() {
        DatabaseConfig.close(dataSource);
    }

    @Test
    void mandatoryScenario_concurrentWithdrawalsOf7000And5000On10000Balance() throws Exception {
        for (int iteration = 1; iteration <= 10; iteration++) {
            final int iter = iteration;
            try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute("INSERT INTO account VALUES ('ACC_CONC_1', 'CUST_CONC', 10000.00, 'ACTIVE') " +
                        "ON CONFLICT (account_id) DO UPDATE SET balance = 10000.00, status = 'ACTIVE'");
                conn.commit();
            }

            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch startGate = new CountDownLatch(1);
            try {
                Callable<TransactionResult> withdraw7000 = () -> {
                    startGate.await();
                    return service.process(new TransactionRequest(
                            "CONC-7K-" + iter + "-" + UUID.randomUUID(),
                            "ACC_CONC_1", null, new BigDecimal("7000.00"), TransactionType.WITHDRAWAL
                    ));
                };
                Callable<TransactionResult> withdraw5000 = () -> {
                    startGate.await();
                    return service.process(new TransactionRequest(
                            "CONC-5K-" + iter + "-" + UUID.randomUUID(),
                            "ACC_CONC_1", null, new BigDecimal("5000.00"), TransactionType.WITHDRAWAL
                    ));
                };

                Future<TransactionResult> f1 = pool.submit(withdraw7000);
                Future<TransactionResult> f2 = pool.submit(withdraw5000);
                startGate.countDown();

                List<TransactionResult> results = List.of(f1.get(), f2.get());
                long successCount = results.stream().filter(r -> r.status() == TransactionStatus.SUCCESS).count();
                long failedCount = results.stream().filter(r -> r.status() == TransactionStatus.FAILED).count();

                assertEquals(1, successCount, "Exactly one withdrawal must succeed on iteration " + iteration);
                assertEquals(1, failedCount, "Exactly one withdrawal must fail on iteration " + iteration);
                assertTrue(results.stream().anyMatch(r -> "INSUFFICIENT_BALANCE".equals(r.errorCategory())));

                try (Connection conn = dataSource.getConnection()) {
                    Account updated = accountRepo.findById(conn, "ACC_CONC_1").orElseThrow();
                    assertTrue(updated.balance().compareTo(BigDecimal.ZERO) >= 0, "Balance must never go negative");
                    assertTrue(
                            updated.balance().compareTo(new BigDecimal("3000.00")) == 0
                                    || updated.balance().compareTo(new BigDecimal("5000.00")) == 0,
                            "Final balance must be 3000.00 or 5000.00, was " + updated.balance()
                    );
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void concurrentDuplicateTransactionId_executesOnlyOnce() throws Exception {
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("INSERT INTO account VALUES ('ACC_CONC_DUP', 'CUST_CONC', 10000.00, 'ACTIVE') " +
                    "ON CONFLICT (account_id) DO UPDATE SET balance = 10000.00, status = 'ACTIVE'");
            conn.commit();
        }

        int threads = 10;
        String sharedTxnId = "DUP-TXN-" + UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<TransactionResult>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    startGate.await();
                    return service.process(new TransactionRequest(
                            sharedTxnId, null, "ACC_CONC_DUP", new BigDecimal("1000.00"), TransactionType.DEPOSIT
                    ));
                }));
            }
            startGate.countDown();

            int successes = 0;
            int duplicates = 0;
            for (Future<TransactionResult> f : futures) {
                TransactionResult res = f.get();
                if (res.status() == TransactionStatus.SUCCESS) {
                    successes++;
                } else if (res.status() == TransactionStatus.REJECTED
                        && "DUPLICATE_TRANSACTION".equals(res.errorCategory())) {
                    duplicates++;
                }
            }

            assertEquals(1, successes, "Only one request with the same transactionId may succeed");
            assertEquals(threads - 1, duplicates, "All concurrent replays must be rejected as duplicates");

            try (Connection conn = dataSource.getConnection()) {
                Account updated = accountRepo.findById(conn, "ACC_CONC_DUP").orElseThrow();
                assertEquals(0, new BigDecimal("11000.00").compareTo(updated.balance()));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentBidirectionalTransfers_deadlockFreeAndPreservesTotalBalance() throws Exception {
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("INSERT INTO account VALUES ('ACC_CONC_A', 'CUST_CONC', 10000.00, 'ACTIVE') " +
                    "ON CONFLICT (account_id) DO UPDATE SET balance = 10000.00, status = 'ACTIVE'");
            st.execute("INSERT INTO account VALUES ('ACC_CONC_B', 'CUST_CONC', 10000.00, 'ACTIVE') " +
                    "ON CONFLICT (account_id) DO UPDATE SET balance = 10000.00, status = 'ACTIVE'");
            conn.commit();
        }

        int pairs = 10;
        ExecutorService pool = Executors.newFixedThreadPool(pairs * 2);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<TransactionResult>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < pairs; i++) {
                futures.add(pool.submit(() -> {
                    startGate.await();
                    return service.process(new TransactionRequest(
                            "TRF-AB-" + UUID.randomUUID(),
                            "ACC_CONC_A", "ACC_CONC_B", new BigDecimal("100.00"), TransactionType.TRANSFER
                    ));
                }));
                futures.add(pool.submit(() -> {
                    startGate.await();
                    return service.process(new TransactionRequest(
                            "TRF-BA-" + UUID.randomUUID(),
                            "ACC_CONC_B", "ACC_CONC_A", new BigDecimal("100.00"), TransactionType.TRANSFER
                    ));
                }));
            }
            startGate.countDown();

            for (Future<TransactionResult> f : futures) {
                assertEquals(TransactionStatus.SUCCESS, f.get().status());
            }

            try (Connection conn = dataSource.getConnection()) {
                Account accA = accountRepo.findById(conn, "ACC_CONC_A").orElseThrow();
                Account accB = accountRepo.findById(conn, "ACC_CONC_B").orElseThrow();
                BigDecimal total = accA.balance().add(accB.balance());
                assertEquals(0, new BigDecimal("20000.00").compareTo(total));
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
