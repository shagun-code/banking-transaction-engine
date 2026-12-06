# Performance Benchmark & Bottleneck Analysis (50,000 Transactions)

## Execution Setup
- **Workload:** 50,000 deterministic transactions (35% Deposit, 35% Withdrawal, 30% Transfer, ~2% Duplicate IDs) across 1,000 accounts.
- **Database:** PostgreSQL 18 (local instance), HikariCP pool size = 25.

## Live Benchmark Results (`Main.java` — 50,000 Transactions per Run)

| Workers | Total Time (ms) | Successful | Failed | Rejected | TPS | Observed Bottleneck |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **1** | 155,365 | 47,719 | 0 | 2,281 | 321.82 | Single-thread network RTT & synchronous commit per transaction |
| **5** | 35,568 | 47,725 | 0 | 2,275 | 1,405.76 | Near-linear scaling (4.37x); minimal row lock waits |
| **10** | 18,669 | 47,725 | 0 | 2,275 | 2,678.24 | Disk WAL `fsync` saturation & moderate lock queues (8.32x) |
| **20** | 15,520 | 47,723 | 0 | 2,277 | 3,221.65 | Row-level lock contention on shared accounts & context switching (10.01x) |

## Why Throughput Plateaus at Higher Thread Counts (10 to 20 Workers)
1. **Row-Level Lock Contention:** Transfers lock two rows per transaction; as worker concurrency rises, threads spend more time blocked on `FOR UPDATE` locks held by peer transactions on overlapping accounts.
2. **WAL Commit I/O (`fsync`):** Every transaction commits synchronously (a visible success is returned only after the database commit succeeds), bottlenecking on PostgreSQL Write-Ahead Log disk flush latency.
3. **Context Switching & Pool Contention:** Beyond the CPU core count and disk IOPS ceiling, extra worker threads add JVM thread scheduling overhead without increasing database commit throughput.
