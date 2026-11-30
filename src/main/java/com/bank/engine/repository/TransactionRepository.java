package com.bank.engine.repository;

import com.bank.engine.model.TransactionRequest;
import com.bank.engine.model.TransactionStatus;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Optional;

public class TransactionRepository {

    public Optional<TransactionStatus> findStatusByTransactionId(Connection conn, String transactionId) throws SQLException {
        String sql = "SELECT status FROM transaction_record WHERE transaction_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, transactionId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(TransactionStatus.valueOf(rs.getString("status")));
                }
                return Optional.empty();
            }
        }
    }

    public boolean accountExists(Connection conn, String accountId) throws SQLException {
        if (accountId == null) return false;
        String sql = "SELECT 1 FROM account WHERE account_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public boolean insertTransactionIfAbsent(Connection conn, TransactionRequest req, TransactionStatus status) throws SQLException {
        String sql = """
            INSERT INTO transaction_record (transaction_id, transaction_type, source_account,
            destination_account, amount, status)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (transaction_id) DO NOTHING
            """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, req.transactionId());
            ps.setString(2, req.type().name());
            if (req.sourceAccount() != null && accountExists(conn, req.sourceAccount())) {
                ps.setString(3, req.sourceAccount());
            } else {
                ps.setNull(3, Types.VARCHAR);
            }
            if (req.destinationAccount() != null && accountExists(conn, req.destinationAccount())) {
                ps.setString(4, req.destinationAccount());
            } else {
                ps.setNull(4, Types.VARCHAR);
            }
            ps.setBigDecimal(5, req.amount());
            ps.setString(6, status.name());
            return ps.executeUpdate() > 0;
        }
    }

    public void updateTransactionStatus(Connection conn, String transactionId, TransactionStatus status) throws SQLException {
        String sql = "UPDATE transaction_record SET status = ? WHERE transaction_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status.name());
            ps.setString(2, transactionId);
            ps.executeUpdate();
        }
    }

    public void recordAudit(Connection conn, String transactionId, String workerThread, String operation, String outcome, long durationMs) throws SQLException {
        String sql = """
            INSERT INTO transaction_audit (transaction_id, worker_thread, operation, outcome, duration_ms, recorded_at)
            VALUES (?, ?, ?, ?, ?, NOW())
            """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, transactionId);
            ps.setString(2, workerThread);
            ps.setString(3, operation);
            ps.setString(4, outcome);
            ps.setLong(5, durationMs);
            ps.executeUpdate();
        }
    }

    public void recordFailure(Connection conn, String transactionId, String errorCategory, String failureReason) throws SQLException {
        String sql = """
            INSERT INTO failed_transaction (transaction_id, error_category, failure_reason, failed_at)
            VALUES (?, ?, ?, NOW())
            """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, transactionId);
            ps.setString(2, errorCategory);
            ps.setString(3, failureReason);
            ps.executeUpdate();
        }
    }
}
