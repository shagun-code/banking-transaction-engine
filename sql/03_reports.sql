-- 1. Top 10 accounts by transaction volume
SELECT
    a.account_id,
    c.full_name,
    COUNT(t.transaction_id) AS total_transactions,
    COALESCE(SUM(t.amount), 0) AS total_volume
FROM account a
JOIN customer c ON a.customer_id = c.customer_id
LEFT JOIN transaction_record t
    ON t.source_account = a.account_id OR t.destination_account = a.account_id
GROUP BY a.account_id, c.full_name
ORDER BY total_transactions DESC, total_volume DESC
LIMIT 10;

-- 2. Failed and rejected transactions grouped by reason and error category
SELECT
    ft.error_category,
    ft.failure_reason,
    COUNT(*) AS failure_count
FROM failed_transaction ft
GROUP BY ft.error_category, ft.failure_reason
ORDER BY failure_count DESC;

-- 3. Daily transaction amount by transaction type (successful transactions)
SELECT
    DATE(created_at) AS txn_date,
    transaction_type,
    COUNT(*) AS txn_count,
    SUM(amount) AS total_amount
FROM transaction_record
WHERE status = 'SUCCESS'
GROUP BY DATE(created_at), transaction_type
ORDER BY txn_date DESC, transaction_type;

-- 4. Accounts with more than N transactions (e.g., N = 50)
SELECT
    acc_id AS account_id,
    COUNT(*) AS txn_count
FROM (
    SELECT source_account AS acc_id FROM transaction_record WHERE source_account IS NOT NULL
    UNION ALL
    SELECT destination_account AS acc_id FROM transaction_record WHERE destination_account IS NOT NULL
) activity
GROUP BY acc_id
HAVING COUNT(*) > 50
ORDER BY txn_count DESC;

-- 5. Complete transaction history for a specific customer (e.g., CUST0001)
SELECT
    c.customer_id,
    c.full_name,
    a.account_id,
    t.transaction_id,
    t.transaction_type,
    t.source_account,
    t.destination_account,
    t.amount,
    t.status,
    t.created_at
FROM customer c
JOIN account a ON c.customer_id = a.customer_id
JOIN transaction_record t
    ON t.source_account = a.account_id OR t.destination_account = a.account_id
WHERE c.customer_id = 'CUST0001'
ORDER BY t.created_at DESC;
