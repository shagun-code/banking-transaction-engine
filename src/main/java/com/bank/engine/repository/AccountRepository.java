package com.bank.engine.repository;

import com.bank.engine.model.Account;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

public class AccountRepository {
    public Optional<Account> findByIdForUpdate(Connection conn, String accountId) throws SQLException {
        String sql = "SELECT account_id, customer_id, balance, status FROM account WHERE account_id = ? FOR UPDATE";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new Account(
                        rs.getString("account_id"),
                        rs.getString("customer_id"),
                        rs.getBigDecimal("balance"),
                        rs.getString("status")
                    ));
                }
                return Optional.empty();
            }
        }
    }

    public Optional<Account> findById(Connection conn, String accountId) throws SQLException {
        String sql = "SELECT account_id, customer_id, balance, status FROM account WHERE account_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new Account(
                        rs.getString("account_id"),
                        rs.getString("customer_id"),
                        rs.getBigDecimal("balance"),
                        rs.getString("status")
                    ));
                }
                return Optional.empty();
            }
        }
    }

    public void updateBalance(Connection conn, String accountId, BigDecimal newBalance) throws SQLException {
        String sql = "UPDATE account SET balance = ?, updated_at = NOW() WHERE account_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBigDecimal(1, newBalance);
            ps.setString(2, accountId);
            int updated = ps.executeUpdate();
            if (updated != 1) {
                throw new SQLException("Expected 1 updated row for account " + accountId + ", got " + updated);
            }
        }
    }
}
