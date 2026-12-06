# Architecture & Engineering Design Note

## 1. Locking Strategy & Deadlock Prevention
- **Approach Selected:** Pessimistic Row-Level Locking (`SELECT ... FOR UPDATE`) combined with explicit JDBC transaction boundaries (`setAutoCommit(false)`).
- **Why It Prevents Corruption:** Under high concurrency on hot accounts, pessimistic locking serializes access at the database row level before balance validation (`balance >= amount`), eliminating lost updates, dirty reads, and negative balances without the retry storms associated with optimistic locking under high contention.
- **Deadlock Prevention:** For `TRANSFER` operations involving two accounts (`sourceAccount` and `destinationAccount`), rows are always locked in ascending lexicographical order of `account_id` (`firstLockId.compareTo(secondLockId) < 0`). Because every thread acquires locks in a strict global order, circular wait conditions cannot form.

## 2. Two-Layer Idempotency
1. **Application Check:** Before acquiring account row locks, `TransactionService` queries `transaction_record` for an existing `transaction_id`. If found, it immediately returns `REJECTED` without modifying balances.
2. **Database Primary Key Constraint:** `transaction_record.transaction_id` is enforced as a `PRIMARY KEY` with `INSERT ... ON CONFLICT (transaction_id) DO NOTHING`. If two identical requests bypass the initial read simultaneously, only the first commit succeeds; the second rolls back its monetary changes.

## 3. Index Justifications
- `idx_account_customer_id`: Accelerates customer-to-account joins in Report 1 and Report 5.
- `idx_txn_source_account` / `idx_txn_dest_account` (Partial Indexes): Speeds up per-account and per-customer history queries while excluding `NULL` entries on single-sided deposits/withdrawals.
- `idx_txn_created_at_type`: Supports range scans and daily aggregations by transaction type.
- `idx_failed_txn_category`: Accelerates failure classification counts in Report 2.
- `idx_audit_txn_id`: Speeds up audit trail lookups by `transaction_id`.
