package com.bank.engine;

import com.bank.engine.config.DatabaseConfig;
import com.bank.engine.model.TransactionRequest;
import com.bank.engine.repository.AccountRepository;
import com.bank.engine.repository.TransactionRepository;
import com.bank.engine.service.TransactionService;
import com.bank.engine.simulator.WorkloadSimulator;
import com.bank.engine.simulator.WorkloadSimulator.BenchmarkMetrics;
import com.zaxxer.hikari.HikariDataSource;

import java.util.ArrayList;
import java.util.List;

public class Main {
    public static void main(String[] args) throws Exception {
        int totalTransactions = args.length > 0 ? Integer.parseInt(args[0]) : 50_000;
        int[] threadCounts = {1, 5, 10, 20};

        HikariDataSource dataSource = DatabaseConfig.createDataSource();
        try {
            TransactionService service = new TransactionService(
                    dataSource, new AccountRepository(), new TransactionRepository()
            );
            WorkloadSimulator simulator = new WorkloadSimulator(dataSource, service);

            List<BenchmarkMetrics> results = new ArrayList<>();
            for (int workers : threadCounts) {
                simulator.resetDatabaseState();
                List<TransactionRequest> workload = simulator.generateDeterministicWorkload(
                        totalTransactions, "RUN-" + workers + "W"
                );
                System.out.printf("Running %,d transactions with %d worker thread(s)...%n",
                        totalTransactions, workers);
                BenchmarkMetrics metrics = simulator.runBenchmark(workers, workload);
                results.add(metrics);
            }

            System.out.println("\n=== PERFORMANCE COMPARISON (50,000+ WORKLOAD) ===");
            System.out.printf("%-10s | %-14s | %-12s | %-10s | %-10s | %-10s%n",
                    "Workers", "Total Time(ms)", "Successful", "Failed", "Rejected", "TPS");
            System.out.println("----------------------------------------------------------------------------");
            for (BenchmarkMetrics m : results) {
                System.out.printf("%-10d | %-14d | %-12d | %-10d | %-10d | %-10.2f%n",
                        m.workers(), m.totalTimeMs(), m.successful(), m.failed(), m.rejected(), m.tps());
            }
        } finally {
            DatabaseConfig.close(dataSource);
        }
    }
}
