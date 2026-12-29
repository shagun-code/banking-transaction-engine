# Multi-Threaded Banking Transaction Processing System

A concurrent Java 17 + PostgreSQL transaction processing engine supporting `DEPOSIT`, `WITHDRAWAL`, and `TRANSFER` operations with pessimistic row-level locking, deadlock-free lock ordering, two-layer idempotency, structured SLF4J logging, and full audit trails.

## Architecture Overview

```text
[Workload Simulator / Client]
        |
        v
[Bounded ExecutorService (1 / 5 / 10 / 20 Workers)]
        |
        v
[TransactionService] --> 1. Structural Validation
        |            --> 2. Idempotency Pre-Check
        |            --> 3. Ordered Row Lock (SELECT ... FOR UPDATE)
        |            --> 4. Atomic Debit/Credit + Audit + Commit
        v
[HikariCP Connection Pool] --> [PostgreSQL 16]
                                  |-- customer
                                  |-- account (CHECK balance >= 0)
                                  |-- transaction_record (PK transaction_id)
                                  |-- transaction_audit
                                  +-- failed_transaction
```

## Prerequisites
- Java 17+
- Maven 3.8+
- Docker & Docker Compose (or local PostgreSQL 15+)

## Setup & Execution

1. Start PostgreSQL and auto-load schema + seed data:
   ```bash
   docker-compose up -d
   ```

2. Run Automated Unit, Concurrency & Idempotency Tests:
   ```bash
   mvn test
   ```

3. Run the 50,000-Transaction Benchmark (1, 5, 10, and 20 Workers):
   ```bash
   mvn compile exec:java -Dexec.mainClass="com.bank.engine.Main"
   ```

4. Run Analytical Reports & Query Plans:
   ```bash
   docker exec -i banking-postgres psql -U bank_user -d banking_db < sql/03_reports.sql
   docker exec -i banking-postgres psql -U bank_user -d banking_db < sql/04_explain_analyze.sql
   ```

5. Launch the Live Operations Web Console (Frontend + REST API):
   ```bash
   mvn compile exec:java -Dexec.mainClass="com.bank.engine.web.BankingWebServer"
   ```
   Then open `http://localhost:8080` in your browser (pass `-Dweb.port=8085` to use an alternate port).
