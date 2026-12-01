package com.bank.engine.service;

import com.bank.engine.exception.AccountNotFoundException;
import com.bank.engine.exception.BankingException;
import com.bank.engine.exception.DuplicateTransactionException;
import com.bank.engine.exception.InsufficientBalanceException;
import com.bank.engine.exception.InvalidTransactionException;
import com.bank.engine.model.Account;
import com.bank.engine.model.TransactionRequest;
import com.bank.engine.model.TransactionResult;
import com.bank.engine.model.TransactionStatus;
import com.bank.engine.model.TransactionType;
import com.bank.engine.repository.AccountRepository;
import com.bank.engine.repository.TransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;

public class TransactionService {
    private static final Logger log = LoggerFactory.getLogger(TransactionService.class);

    private final DataSource dataSource;
    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;

    public TransactionService(DataSource dataSource,
                              AccountRepository accountRepository,
                              TransactionRepository transactionRepository) {
        this.dataSource = dataSource;
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
    }

    public TransactionResult process(TransactionRequest request) {
        long startNs = System.nanoTime();
        String threadName = Thread.currentThread().getName();
        String txnId = request != null ? request.transactionId() : "NULL_TXN";
        String operation = (request != null && request.type() != null) ? request.type().name() : "UNKNOWN";
        String accountRef = resolvePrimaryAccount(request);

        try {
            validateRequestStructure(request);
        } catch (BankingException ex) {
            long durationMs = elapsedMs(startNs);
            recordNonMonetaryOutcome(request, ex.getTargetStatus(), ex.getErrorCategory(),
                    ex.getMessage(), threadName, durationMs);
            log.warn("txnId={} account={} thread={} operation={} result={} durationMs={} errorCategory={} reason=\"{}\"",
                    txnId, accountRef, threadName, operation, ex.getTargetStatus(), durationMs,
                    ex.getErrorCategory(), ex.getMessage());
            return new TransactionResult(txnId, ex.getTargetStatus(), ex.getMessage(),
                    ex.getErrorCategory(), durationMs);
        }

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Layer 1 Idempotency: application pre-check before acquiring account row locks
                Optional<TransactionStatus> existingStatus =
                        transactionRepository.findStatusByTransactionId(conn, txnId);
                if (existingStatus.isPresent()) {
                    throw new DuplicateTransactionException(
                            "Duplicate transaction ID: " + txnId + " (existing status: " + existingStatus.get() + ")");
                }

                switch (request.type()) {
                    case DEPOSIT -> executeDeposit(conn, request);
                    case WITHDRAWAL -> executeWithdrawal(conn, request);
                    case TRANSFER -> executeTransfer(conn, request);
                }

                // Layer 2 Idempotency: primary key constraint guard (ON CONFLICT DO NOTHING)
                boolean inserted = transactionRepository.insertTransactionIfAbsent(
                        conn, request, TransactionStatus.SUCCESS);
                if (!inserted) {
                    conn.rollback();
                    throw new DuplicateTransactionException(
                            "Duplicate transaction ID detected at database layer: " + txnId);
                }

                long durationMs = elapsedMs(startNs);
                transactionRepository.recordAudit(
                        conn, txnId, threadName, operation, TransactionStatus.SUCCESS.name(), durationMs);
                conn.commit();

                log.info("txnId={} account={} thread={} operation={} result={} durationMs={}",
                        txnId, accountRef, threadName, operation, TransactionStatus.SUCCESS, durationMs);
                return new TransactionResult(txnId, TransactionStatus.SUCCESS,
                        "Transaction processed successfully", null, durationMs);
            } catch (BankingException ex) {
                safeRollback(conn);
                long durationMs = elapsedMs(startNs);
                recordNonMonetaryOutcome(request, ex.getTargetStatus(), ex.getErrorCategory(),
                        ex.getMessage(), threadName, durationMs);
                log.warn("txnId={} account={} thread={} operation={} result={} durationMs={} errorCategory={} reason=\"{}\"",
                        txnId, accountRef, threadName, operation, ex.getTargetStatus(), durationMs,
                        ex.getErrorCategory(), ex.getMessage());
                return new TransactionResult(txnId, ex.getTargetStatus(), ex.getMessage(),
                        ex.getErrorCategory(), durationMs);
            } catch (SQLException ex) {
                safeRollback(conn);
                throw ex;
            }
        } catch (SQLException ex) {
            long durationMs = elapsedMs(startNs);
            log.error("txnId={} account={} thread={} operation={} result=FAILED durationMs={} errorCategory=DATABASE_ERROR reason=\"{}\"",
                    txnId, accountRef, threadName, operation, durationMs, ex.getMessage(), ex);
            return new TransactionResult(txnId, TransactionStatus.FAILED,
                    "Database error: " + ex.getMessage(), "DATABASE_ERROR", durationMs);
        }
    }

    private void executeDeposit(Connection conn, TransactionRequest request) throws SQLException {
        Account destination = lockActiveAccount(conn, request.destinationAccount(), "Destination");
        BigDecimal newBalance = destination.balance().add(request.amount());
        accountRepository.updateBalance(conn, destination.accountId(), newBalance);
    }

    private void executeWithdrawal(Connection conn, TransactionRequest request) throws SQLException {
        Account source = lockActiveAccount(conn, request.sourceAccount(), "Source");
        ensureSufficientBalance(source, request.amount());
        BigDecimal newBalance = source.balance().subtract(request.amount());
        accountRepository.updateBalance(conn, source.accountId(), newBalance);
    }

    private void executeTransfer(Connection conn, TransactionRequest request) throws SQLException {
        String srcId = request.sourceAccount();
        String dstId = request.destinationAccount();

        // Deterministic global lock ordering prevents circular wait deadlocks
        boolean srcFirst = srcId.compareTo(dstId) < 0;
        String firstLockId = srcFirst ? srcId : dstId;
        String secondLockId = srcFirst ? dstId : srcId;

        Account firstLocked = accountRepository.findByIdForUpdate(conn, firstLockId)
                .orElseThrow(() -> new AccountNotFoundException("Account not found: " + firstLockId));
        Account secondLocked = accountRepository.findByIdForUpdate(conn, secondLockId)
                .orElseThrow(() -> new AccountNotFoundException("Account not found: " + secondLockId));

        Account source = srcFirst ? firstLocked : secondLocked;
        Account destination = srcFirst ? secondLocked : firstLocked;

        ensureAccountActive(source, "Source");
        ensureAccountActive(destination, "Destination");
        ensureSufficientBalance(source, request.amount());

        accountRepository.updateBalance(conn, source.accountId(), source.balance().subtract(request.amount()));
        accountRepository.updateBalance(conn, destination.accountId(), destination.balance().add(request.amount()));
    }

    private Account lockActiveAccount(Connection conn, String accountId, String role) throws SQLException {
        Account account = accountRepository.findByIdForUpdate(conn, accountId)
                .orElseThrow(() -> new AccountNotFoundException(role + " account not found: " + accountId));
        ensureAccountActive(account, role);
        return account;
    }

    private void ensureAccountActive(Account account, String role) {
        if (!account.isActive()) {
            throw new InvalidTransactionException(
                    role + " account " + account.accountId() + " is not ACTIVE (status=" + account.status() + ")");
        }
    }

    private void ensureSufficientBalance(Account account, BigDecimal amount) {
        if (account.balance().compareTo(amount) < 0) {
            throw new InsufficientBalanceException(
                    "Insufficient balance in account " + account.accountId()
                            + ": available=" + account.balance() + ", requested=" + amount);
        }
    }

    private void validateRequestStructure(TransactionRequest request) {
        if (request == null) {
            throw new InvalidTransactionException("Transaction request must not be null");
        }
        if (isBlank(request.transactionId())) {
            throw new InvalidTransactionException("Transaction ID must not be null or blank");
        }
        if (request.type() == null) {
            throw new InvalidTransactionException("Transaction type must not be null");
        }
        if (request.amount() == null || request.amount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidTransactionException("Transaction amount must be greater than zero");
        }

        switch (request.type()) {
            case DEPOSIT -> {
                if (isBlank(request.destinationAccount())) {
                    throw new InvalidTransactionException("Destination account is required for DEPOSIT");
                }
            }
            case WITHDRAWAL -> {
                if (isBlank(request.sourceAccount())) {
                    throw new InvalidTransactionException("Source account is required for WITHDRAWAL");
                }
            }
            case TRANSFER -> {
                if (isBlank(request.sourceAccount()) || isBlank(request.destinationAccount())) {
                    throw new InvalidTransactionException(
                            "Both source and destination accounts are required for TRANSFER");
                }
                if (request.sourceAccount().equals(request.destinationAccount())) {
                    throw new InvalidTransactionException(
                            "Source and destination accounts cannot be the same for TRANSFER");
                }
            }
        }
    }

    private void recordNonMonetaryOutcome(TransactionRequest request,
                                          TransactionStatus status,
                                          String errorCategory,
                                          String reason,
                                          String threadName,
                                          long durationMs) {
        if (!canPersistOutcome(request)) {
            return;
        }
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                transactionRepository.insertTransactionIfAbsent(conn, request, status);
                transactionRepository.recordAudit(
                        conn, request.transactionId(), threadName, request.type().name(), status.name(), durationMs);
                transactionRepository.recordFailure(
                        conn, request.transactionId(), errorCategory, reason != null ? reason : "Unknown failure");
                conn.commit();
            } catch (SQLException inner) {
                safeRollback(conn);
                throw inner;
            }
        } catch (SQLException ex) {
            log.error("Unable to persist failed/rejected audit record for txnId={}: {}",
                    request.transactionId(), ex.getMessage());
        }
    }

    private boolean canPersistOutcome(TransactionRequest request) {
        return request != null
                && !isBlank(request.transactionId())
                && request.type() != null
                && request.amount() != null
                && request.amount().compareTo(BigDecimal.ZERO) > 0;
    }

    private String resolvePrimaryAccount(TransactionRequest request) {
        if (request == null) {
            return "NONE";
        }
        if (!isBlank(request.sourceAccount())) {
            return request.sourceAccount();
        }
        if (!isBlank(request.destinationAccount())) {
            return request.destinationAccount();
        }
        return "NONE";
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private long elapsedMs(long startNs) {
        return Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
    }

    private void safeRollback(Connection conn) {
        if (conn != null) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                log.error("Failed to rollback transaction: {}", rollbackEx.getMessage());
            }
        }
    }
}
