# Performance Benchmark & Bottleneck Analysis (50,000 Transactions)

## Execution Setup
- **Workload:** 50,000 deterministic transactions (35% Deposit, 35% Withdrawal, 30% Transfer, ~2% Duplicate IDs) across 1,000 accounts.
- **Database:** PostgreSQL 16 (Docker), HikariCP pool size = 25.

## Benchmark Results Template (Populate after running `Main.java`)

| Workers | Total Time (ms) | Successful | Failed | Rejected | TPS | Observed Bottleneck |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **1** | *(record)* | *(record)* | *(record)* | *(record)* | *(calc)* | Single-thread network RTT per commit |
| **5** | *(record)* | *(record)* | *(record)* | *(record)* | *(calc)* | Near-linear scaling; minimal row lock waits |
| **10** | *(record)* | *(record)* | *(record)* | *(record)* | *(calc)* | Disk WAL `fsync` saturation & moderate lock queues |
| **20** | *(record)* | *(record)* | *(record)* | *(record)* | *(calc)* | Row-level lock contention on shared accounts & context switching |

## Why Throughput Plateaus at Higher Thread Counts (10 to 20 Workers)
1. **Row-Level Lock Contention:** Transfers lock two rows per transaction; as worker concurrency rises, threads spend more time blocked on `FOR UPDATE` locks held by peer transactions on overlapping accounts.
2. **WAL Commit I/O (`fsync`):** Every transaction commits synchronously (a visible success is returned only after the database commit succeeds), bottlenecking on PostgreSQL Write-Ahead Log disk flush latency.
3. **Context Switching & Pool Contention:** Beyond the CPU core count and disk IOPS ceiling, extra worker threads add JVM thread scheduling overhead without increasing database commit throughput.
