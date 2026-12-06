-- Query Plan 1: Pessimistic row lock lookup during transaction execution
EXPLAIN ANALYZE
SELECT account_id, customer_id, balance, status
FROM account
WHERE account_id = 'ACC0042'
FOR UPDATE;

-- Query Plan 2: Customer full transaction history lookup utilizing partial indexes
EXPLAIN ANALYZE
SELECT t.transaction_id, t.transaction_type, t.amount, t.status, t.created_at
FROM transaction_record t
JOIN account a ON t.source_account = a.account_id OR t.destination_account = a.account_id
WHERE a.customer_id = 'CUST0001'
ORDER BY t.created_at DESC;

-- Query Plan 3: Daily aggregation grouped by date and transaction type
EXPLAIN ANALYZE
SELECT DATE(created_at) AS txn_date, transaction_type, COUNT(*), SUM(amount)
FROM transaction_record
WHERE status = 'SUCCESS'
GROUP BY DATE(created_at), transaction_type;
