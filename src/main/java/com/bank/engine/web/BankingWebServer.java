package com.bank.engine.web;

import com.bank.engine.config.DatabaseConfig;
import com.bank.engine.model.Account;
import com.bank.engine.model.TransactionRequest;
import com.bank.engine.model.TransactionResult;
import com.bank.engine.model.TransactionStatus;
import com.bank.engine.model.TransactionType;
import com.bank.engine.repository.AccountRepository;
import com.bank.engine.repository.TransactionRepository;
import com.bank.engine.service.TransactionService;
import com.bank.engine.simulator.WorkloadSimulator;
import com.bank.engine.simulator.WorkloadSimulator.BenchmarkMetrics;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BankingWebServer {
    private static final Logger log = LoggerFactory.getLogger(BankingWebServer.class);
    private static final Pattern JSON_PAIR = Pattern.compile(
            "\"([a-zA-Z0-9_]+)\"\\s*:\\s*(?:\"((?:\\\\.|[^\"\\\\])*)\"|(-?\\d+(?:\\.\\d+)?)|(true|false|null))"
    );

    private final HikariDataSource dataSource;
    private final AccountRepository accountRepository;
    private final TransactionService transactionService;
    private final WorkloadSimulator workloadSimulator;
    private final Object benchmarkLock = new Object();

    public BankingWebServer(HikariDataSource dataSource) {
        this.dataSource = dataSource;
        this.accountRepository = new AccountRepository();
        TransactionRepository transactionRepository = new TransactionRepository();
        this.transactionService = new TransactionService(dataSource, accountRepository, transactionRepository);
        this.workloadSimulator = new WorkloadSimulator(dataSource, transactionService);
    }

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getProperty("web.port", "8080"));
        HikariDataSource dataSource = DatabaseConfig.createDataSource();
        BankingWebServer app = new BankingWebServer(dataSource);
        HttpServer server = app.start(port);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Shutting down BankingWebServer...");
            server.stop(1);
            DatabaseConfig.close(dataSource);
        }));

        System.out.printf("Banking Transaction Console running at http://localhost:%d%n", port);
    }

    public HttpServer start(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newFixedThreadPool(16));

        server.createContext("/", ex -> serveStatic(ex, "/web/index.html", "text/html; charset=utf-8"));
        server.createContext("/styles.css", ex -> serveStatic(ex, "/web/styles.css", "text/css; charset=utf-8"));
        server.createContext("/app.js", ex -> serveStatic(ex, "/web/app.js", "application/javascript; charset=utf-8"));

        server.createContext("/api/health", this::handleHealth);
        server.createContext("/api/overview", this::handleOverview);
        server.createContext("/api/accounts", this::handleAccounts);
        server.createContext("/api/transactions", this::handleTransactions);
        server.createContext("/api/benchmark", this::handleBenchmark);
        server.createContext("/api/concurrency-demo", this::handleConcurrencyDemo);

        server.start();
        log.info("BankingWebServer listening on port {}", port);
        return server;
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT 1")) {
            rs.next();
            sendJson(exchange, 200, "{\"status\":\"UP\",\"database\":\"PostgreSQL\"}");
        } catch (SQLException e) {
            sendJson(exchange, 503, "{\"status\":\"DOWN\",\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
        }
    }

    private void handleOverview(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        String sql = """
            SELECT
                (SELECT COUNT(*) FROM customer) AS total_customers,
                (SELECT COUNT(*) FROM account WHERE status = 'ACTIVE') AS active_accounts,
                (SELECT COUNT(*) FROM account WHERE status = 'FROZEN') AS frozen_accounts,
                (SELECT COALESCE(SUM(balance), 0) FROM account) AS total_liquidity,
                (SELECT COUNT(*) FROM transaction_record) AS total_transactions,
                (SELECT COUNT(*) FROM transaction_record WHERE status = 'SUCCESS') AS success_count,
                (SELECT COUNT(*) FROM transaction_record WHERE status = 'FAILED') AS failed_count,
                (SELECT COUNT(*) FROM transaction_record WHERE status = 'REJECTED') AS rejected_count
            """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            String json = String.format(
                    "{\"totalCustomers\":%d,\"activeAccounts\":%d,\"frozenAccounts\":%d," +
                    "\"totalLiquidity\":\"%s\",\"totalTransactions\":%d,\"successful\":%d," +
                    "\"failed\":%d,\"rejected\":%d}",
                    rs.getLong("total_customers"),
                    rs.getLong("active_accounts"),
                    rs.getLong("frozen_accounts"),
                    rs.getBigDecimal("total_liquidity").toPlainString(),
                    rs.getLong("total_transactions"),
                    rs.getLong("success_count"),
                    rs.getLong("failed_count"),
                    rs.getLong("rejected_count")
            );
            conn.commit();
            sendJson(exchange, 200, json);
        } catch (SQLException e) {
            sendJson(exchange, 500, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
        }
    }

    private void handleAccounts(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String statusFilter = query.getOrDefault("status", "").trim().toUpperCase();
        String search = query.getOrDefault("search", "").trim();
        int limit = parseIntBounded(query.get("limit"), 40, 1, 200);

        StringBuilder sql = new StringBuilder("""
            SELECT a.account_id, a.customer_id, c.full_name, a.balance, a.status, a.updated_at
            FROM account a
            JOIN customer c ON a.customer_id = c.customer_id
            WHERE 1=1
            """);
        List<Object> params = new ArrayList<>();
        if (!statusFilter.isEmpty() && !"ALL".equals(statusFilter)) {
            sql.append(" AND a.status = ?");
            params.add(statusFilter);
        }
        if (!search.isEmpty()) {
            sql.append(" AND (a.account_id ILIKE ? OR c.full_name ILIKE ? OR a.customer_id ILIKE ?)");
            String pattern = "%" + search + "%";
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }
        sql.append(" ORDER BY a.account_id ASC LIMIT ?");
        params.add(limit);

        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                StringBuilder sb = new StringBuilder("[");
                boolean first = true;
                while (rs.next()) {
                    if (!first) sb.append(",");
                    first = false;
                    sb.append("{")
                      .append("\"accountId\":\"").append(escapeJson(rs.getString("account_id"))).append("\",")
                      .append("\"customerId\":\"").append(escapeJson(rs.getString("customer_id"))).append("\",")
                      .append("\"customerName\":\"").append(escapeJson(rs.getString("full_name"))).append("\",")
                      .append("\"balance\":\"").append(rs.getBigDecimal("balance").toPlainString()).append("\",")
                      .append("\"status\":\"").append(escapeJson(rs.getString("status"))).append("\",")
                      .append("\"updatedAt\":\"").append(escapeJson(rs.getString("updated_at"))).append("\"")
                      .append("}");
                }
                sb.append("]");
                conn.commit();
                sendJson(exchange, 200, sb.toString());
            }
        } catch (SQLException e) {
            sendJson(exchange, 500, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
        }
    }

    private void handleTransactions(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if ("GET".equalsIgnoreCase(method)) {
            listTransactions(exchange);
        } else if ("POST".equalsIgnoreCase(method)) {
            submitTransaction(exchange);
        } else {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
        }
    }

    private void listTransactions(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String statusFilter = query.getOrDefault("status", "").trim().toUpperCase();
        int limit = parseIntBounded(query.get("limit"), 40, 1, 200);

        StringBuilder sql = new StringBuilder("""
            SELECT t.transaction_id, t.transaction_type, t.source_account, t.destination_account,
                   t.amount, t.status, t.created_at,
                   COALESCE((SELECT a.duration_ms FROM transaction_audit a
                             WHERE a.transaction_id = t.transaction_id
                             ORDER BY a.audit_id DESC LIMIT 1), 0) AS duration_ms,
                   (SELECT f.error_category FROM failed_transaction f
                    WHERE f.transaction_id = t.transaction_id
                    ORDER BY f.failure_id DESC LIMIT 1) AS error_category,
                   (SELECT f.failure_reason FROM failed_transaction f
                    WHERE f.transaction_id = t.transaction_id
                    ORDER BY f.failure_id DESC LIMIT 1) AS failure_reason
            FROM transaction_record t
            WHERE 1=1
            """);
        List<Object> params = new ArrayList<>();
        if (!statusFilter.isEmpty() && !"ALL".equals(statusFilter)) {
            sql.append(" AND t.status = ?");
            params.add(statusFilter);
        }
        sql.append(" ORDER BY t.created_at DESC LIMIT ?");
        params.add(limit);

        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                StringBuilder sb = new StringBuilder("[");
                boolean first = true;
                while (rs.next()) {
                    if (!first) sb.append(",");
                    first = false;
                    sb.append("{")
                      .append("\"transactionId\":\"").append(escapeJson(rs.getString("transaction_id"))).append("\",")
                      .append("\"type\":\"").append(escapeJson(rs.getString("transaction_type"))).append("\",")
                      .append("\"sourceAccount\":").append(jsonStringOrNull(rs.getString("source_account"))).append(",")
                      .append("\"destinationAccount\":").append(jsonStringOrNull(rs.getString("destination_account"))).append(",")
                      .append("\"amount\":\"").append(rs.getBigDecimal("amount").toPlainString()).append("\",")
                      .append("\"status\":\"").append(escapeJson(rs.getString("status"))).append("\",")
                      .append("\"durationMs\":").append(rs.getLong("duration_ms")).append(",")
                      .append("\"errorCategory\":").append(jsonStringOrNull(rs.getString("error_category"))).append(",")
                      .append("\"failureReason\":").append(jsonStringOrNull(rs.getString("failure_reason"))).append(",")
                      .append("\"createdAt\":\"").append(escapeJson(rs.getString("created_at"))).append("\"")
                      .append("}");
                }
                sb.append("]");
                conn.commit();
                sendJson(exchange, 200, sb.toString());
            }
        } catch (SQLException e) {
            sendJson(exchange, 500, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
        }
    }

    private void submitTransaction(HttpExchange exchange) throws IOException {
        Map<String, String> body = parseFlatJson(readBody(exchange));
        String txnId = body.get("transactionId");
        if (txnId == null || txnId.isBlank()) {
            txnId = "UI-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        }

        TransactionType type = null;
        String rawType = body.get("type");
        if (rawType != null && !rawType.isBlank()) {
            try {
                type = TransactionType.valueOf(rawType.trim().toUpperCase());
            } catch (IllegalArgumentException ignored) {
                sendJson(exchange, 400, "{\"error\":\"Unsupported transaction type: " + escapeJson(rawType) + "\"}");
                return;
            }
        }

        BigDecimal amount = null;
        String rawAmount = body.get("amount");
        if (rawAmount != null && !rawAmount.isBlank()) {
            try {
                amount = new BigDecimal(rawAmount.trim());
            } catch (NumberFormatException ignored) {
                sendJson(exchange, 400, "{\"error\":\"Invalid numeric amount: " + escapeJson(rawAmount) + "\"}");
                return;
            }
        }

        TransactionRequest req = new TransactionRequest(
                txnId.trim(),
                blankToNull(body.get("sourceAccount")),
                blankToNull(body.get("destinationAccount")),
                amount,
                type
        );
        TransactionResult result = transactionService.process(req);
        sendJson(exchange, 200, resultToJson(result));
    }

    private void handleBenchmark(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        Map<String, String> body = parseFlatJson(readBody(exchange));
        int totalCount = parseIntBounded(body.get("count"), 2000, 100, 50_000);
        String threadsSpec = body.getOrDefault("threads", "1,5,10,20");
        List<Integer> workerCounts = parseWorkerCounts(threadsSpec);

        synchronized (benchmarkLock) {
            try {
                List<BenchmarkMetrics> results = new ArrayList<>();
                String runKey = "WEB-" + System.currentTimeMillis();
                for (int workers : workerCounts) {
                    workloadSimulator.resetDatabaseState();
                    List<TransactionRequest> workload = workloadSimulator.generateDeterministicWorkload(
                            totalCount, runKey + "-" + workers + "W"
                    );
                    results.add(workloadSimulator.runBenchmark(workers, workload));
                }

                StringBuilder sb = new StringBuilder();
                sb.append("{\"totalTransactions\":").append(totalCount).append(",\"runs\":[");
                for (int i = 0; i < results.size(); i++) {
                    BenchmarkMetrics m = results.get(i);
                    if (i > 0) sb.append(",");
                    sb.append(String.format(
                            "{\"workers\":%d,\"totalTimeMs\":%d,\"successful\":%d,\"failed\":%d,\"rejected\":%d,\"tps\":%.2f}",
                            m.workers(), m.totalTimeMs(), m.successful(), m.failed(), m.rejected(), m.tps()
                    ));
                }
                sb.append("]}");
                sendJson(exchange, 200, sb.toString());
            } catch (Exception e) {
                log.error("Benchmark execution failed", e);
                sendJson(exchange, 500, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
            }
        }
    }

    private void handleConcurrencyDemo(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        synchronized (benchmarkLock) {
            try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute("INSERT INTO customer VALUES ('CUST_DEMO', 'Concurrency Demo User', 'demo@bank.in', '9000000000') ON CONFLICT DO NOTHING");
                st.execute("INSERT INTO account VALUES ('ACC_DEMO_RACE', 'CUST_DEMO', 10000.00, 'ACTIVE') ON CONFLICT (account_id) DO UPDATE SET balance = 10000.00, status = 'ACTIVE'");
                conn.commit();
            } catch (SQLException e) {
                sendJson(exchange, 500, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
                return;
            }

            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch gate = new CountDownLatch(1);
            try {
                String tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
                Callable<TransactionResult> t1 = () -> {
                    gate.await();
                    return transactionService.process(new TransactionRequest(
                            "RACE-7K-" + tag, "ACC_DEMO_RACE", null, new BigDecimal("7000.00"), TransactionType.WITHDRAWAL
                    ));
                };
                Callable<TransactionResult> t2 = () -> {
                    gate.await();
                    return transactionService.process(new TransactionRequest(
                            "RACE-5K-" + tag, "ACC_DEMO_RACE", null, new BigDecimal("5000.00"), TransactionType.WITHDRAWAL
                    ));
                };

                Future<TransactionResult> f1 = pool.submit(t1);
                Future<TransactionResult> f2 = pool.submit(t2);
                gate.countDown();

                TransactionResult r1 = f1.get();
                TransactionResult r2 = f2.get();

                String finalBalance;
                try (Connection conn = dataSource.getConnection()) {
                    Account acc = accountRepository.findById(conn, "ACC_DEMO_RACE").orElseThrow();
                    finalBalance = acc.balance().toPlainString();
                    conn.commit();
                }

                String json = "{\"accountId\":\"ACC_DEMO_RACE\",\"initialBalance\":\"10000.00\"," +
                        "\"finalBalance\":\"" + finalBalance + "\"," +
                        "\"thread7000\":" + resultToJson(r1) + "," +
                        "\"thread5000\":" + resultToJson(r2) + "}";
                sendJson(exchange, 200, json);
            } catch (Exception e) {
                sendJson(exchange, 500, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
            } finally {
                pool.shutdownNow();
            }
        }
    }

    private void serveStatic(HttpExchange exchange, String resourcePath, String contentType) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        try (InputStream is = BankingWebServer.class.getResourceAsStream(resourcePath)) {
            if (is == null) {
                byte[] notFound = "Not Found".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(404, notFound.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(notFound);
                }
                return;
            }
            byte[] bytes = is.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private String resultToJson(TransactionResult result) {
        return "{"
                + "\"transactionId\":" + jsonStringOrNull(result.transactionId()) + ","
                + "\"status\":\"" + result.status().name() + "\","
                + "\"message\":" + jsonStringOrNull(result.message()) + ","
                + "\"errorCategory\":" + jsonStringOrNull(result.errorCategory()) + ","
                + "\"durationMs\":" + result.durationMs()
                + "}";
    }

    private void sendJson(HttpExchange exchange, int statusCode, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private String readBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Map<String, String> parseFlatJson(String json) {
        Map<String, String> map = new HashMap<>();
        if (json == null || json.isBlank()) {
            return map;
        }
        Matcher m = JSON_PAIR.matcher(json);
        while (m.find()) {
            String key = m.group(1);
            if (m.group(2) != null) {
                map.put(key, m.group(2).replace("\\\"", "\"").replace("\\\\", "\\"));
            } else if (m.group(3) != null) {
                map.put(key, m.group(3));
            } else if (m.group(4) != null && !"null".equals(m.group(4))) {
                map.put(key, m.group(4));
            }
        }
        return map;
    }

    private Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private List<Integer> parseWorkerCounts(String spec) {
        List<Integer> list = new ArrayList<>();
        for (String part : spec.split(",")) {
            try {
                int val = Integer.parseInt(part.trim());
                if (val >= 1 && val <= 64) {
                    list.add(val);
                }
            } catch (NumberFormatException ignored) {
                // Skip invalid entries
            }
        }
        if (list.isEmpty()) {
            return List.of(1, 5, 10, 20);
        }
        return list;
    }

    private int parseIntBounded(String value, int fallback, int min, int max) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private String jsonStringOrNull(String value) {
        return value == null ? "null" : "\"" + escapeJson(value) + "\"";
    }

    private String escapeJson(String value) {
        if (value == null) return "";
        return value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
