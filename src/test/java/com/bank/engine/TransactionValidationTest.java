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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransactionValidationTest {

    private static HikariDataSource dataSource;
    private static AccountRepository accountRepo;
    private static TransactionService service;

    @BeforeAll
    static void setup() throws Exception {
        dataSource = DatabaseConfig.createDataSource();
        accountRepo = new AccountRepository();
        service = new TransactionService(dataSource, accountRepo, new TransactionRepository());

        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("INSERT INTO customer VALUES ('CUST_T1', 'Test User', 't1@bank.in', '9999999999') ON CONFLICT DO NOTHING");
            st.execute("INSERT INTO account VALUES ('ACC_T_ACT', 'CUST_T1', 5000.00, 'ACTIVE') ON CONFLICT (account_id) DO UPDATE SET balance = 5000.00, status = 'ACTIVE'");
            st.execute("INSERT INTO account VALUES ('ACC_T_ACT2', 'CUST_T1', 5000.00, 'ACTIVE') ON CONFLICT (account_id) DO UPDATE SET balance = 5000.00, status = 'ACTIVE'");
            st.execute("INSERT INTO account VALUES ('ACC_T_FRZ', 'CUST_T1', 5000.00, 'FROZEN') ON CONFLICT (account_id) DO UPDATE SET balance = 5000.00, status = 'FROZEN'");
            conn.commit();
        }
    }

    @BeforeEach
    void resetBalances() throws Exception {
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("UPDATE account SET balance = 5000.00, status = 'ACTIVE' WHERE account_id IN ('ACC_T_ACT', 'ACC_T_ACT2')");
            st.execute("UPDATE account SET balance = 5000.00, status = 'FROZEN' WHERE account_id = 'ACC_T_FRZ'");
            conn.commit();
        }
    }

    @AfterAll
    static void tearDown() {
        DatabaseConfig.close(dataSource);
    }

    @Test
    void rejectsNegativeOrZeroAmount() {
        String txnId = "TEST-" + UUID.randomUUID();
        TransactionResult res = service.process(
                new TransactionRequest(txnId, null, "ACC_T_ACT", new BigDecimal("-100.00"), TransactionType.DEPOSIT)
        );
        assertEquals(TransactionStatus.REJECTED, res.status());
        assertEquals("INVALID_TRANSACTION", res.errorCategory());

        String zeroTxnId = "TEST-" + UUID.randomUUID();
        TransactionResult zeroRes = service.process(
                new TransactionRequest(zeroTxnId, null, "ACC_T_ACT", BigDecimal.ZERO, TransactionType.DEPOSIT)
        );
        assertEquals(TransactionStatus.REJECTED, zeroRes.status());
        assertEquals("INVALID_TRANSACTION", zeroRes.errorCategory());
    }

    @Test
    void rejectsNullRequestOrBlankTransactionId() {
        TransactionResult nullRes = service.process(null);
        assertEquals(TransactionStatus.REJECTED, nullRes.status());
        assertEquals("INVALID_TRANSACTION", nullRes.errorCategory());

        TransactionResult blankIdRes = service.process(
                new TransactionRequest("   ", null, "ACC_T_ACT", new BigDecimal("100.00"), TransactionType.DEPOSIT)
        );
        assertEquals(TransactionStatus.REJECTED, blankIdRes.status());
        assertEquals("INVALID_TRANSACTION", blankIdRes.errorCategory());
    }

    @Test
    void rejectsFrozenAccountTransactions() {
        TransactionResult depositRes = service.process(
                new TransactionRequest("TEST-" + UUID.randomUUID(), null, "ACC_T_FRZ",
                        new BigDecimal("500.00"), TransactionType.DEPOSIT)
        );
        assertEquals(TransactionStatus.REJECTED, depositRes.status());
        assertEquals("INVALID_TRANSACTION", depositRes.errorCategory());

        TransactionResult withdrawRes = service.process(
                new TransactionRequest("TEST-" + UUID.randomUUID(), "ACC_T_FRZ", null,
                        new BigDecimal("500.00"), TransactionType.WITHDRAWAL)
        );
        assertEquals(TransactionStatus.REJECTED, withdrawRes.status());
        assertEquals("INVALID_TRANSACTION", withdrawRes.errorCategory());
    }

    @Test
    void rejectsSameAccountTransfer() {
        TransactionResult res = service.process(
                new TransactionRequest("TEST-" + UUID.randomUUID(), "ACC_T_ACT", "ACC_T_ACT",
                        new BigDecimal("250.00"), TransactionType.TRANSFER)
        );
        assertEquals(TransactionStatus.REJECTED, res.status());
        assertEquals("INVALID_TRANSACTION", res.errorCategory());
    }

    @Test
    void rejectsMissingAccount() {
        TransactionResult res = service.process(
                new TransactionRequest("TEST-" + UUID.randomUUID(), "ACC_NON_EXISTENT", null,
                        new BigDecimal("100.00"), TransactionType.WITHDRAWAL)
        );
        assertEquals(TransactionStatus.REJECTED, res.status());
        assertEquals("ACCOUNT_NOT_FOUND", res.errorCategory());
    }

    @Test
    void failsWhenInsufficientBalance() {
        TransactionResult res = service.process(
                new TransactionRequest("TEST-" + UUID.randomUUID(), "ACC_T_ACT", null,
                        new BigDecimal("10000.00"), TransactionType.WITHDRAWAL)
        );
        assertEquals(TransactionStatus.FAILED, res.status());
        assertEquals("INSUFFICIENT_BALANCE", res.errorCategory());
    }

    @Test
    void processesValidDepositWithdrawalAndTransfer() throws Exception {
        TransactionResult dep = service.process(
                new TransactionRequest("TEST-" + UUID.randomUUID(), null, "ACC_T_ACT",
                        new BigDecimal("1000.00"), TransactionType.DEPOSIT)
        );
        assertEquals(TransactionStatus.SUCCESS, dep.status());

        TransactionResult wdr = service.process(
                new TransactionRequest("TEST-" + UUID.randomUUID(), "ACC_T_ACT", null,
                        new BigDecimal("500.00"), TransactionType.WITHDRAWAL)
        );
        assertEquals(TransactionStatus.SUCCESS, wdr.status());

        TransactionResult trf = service.process(
                new TransactionRequest("TEST-" + UUID.randomUUID(), "ACC_T_ACT", "ACC_T_ACT2",
                        new BigDecimal("1500.00"), TransactionType.TRANSFER)
        );
        assertEquals(TransactionStatus.SUCCESS, trf.status());

        try (Connection conn = dataSource.getConnection()) {
            Account acc1 = accountRepo.findById(conn, "ACC_T_ACT").orElseThrow();
            Account acc2 = accountRepo.findById(conn, "ACC_T_ACT2").orElseThrow();
            assertEquals(0, new BigDecimal("4000.00").compareTo(acc1.balance()));
            assertEquals(0, new BigDecimal("6500.00").compareTo(acc2.balance()));
            assertTrue(acc1.isActive());
        }
    }
}
