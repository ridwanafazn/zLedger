# 01. Product Vision & Technical Requirements (PRD & TRD)

## 1. Product Vision: The "FinLedger Engine"
**FinLedger Engine** is a production-grade, double-entry ledger backend designed to simulate the core transactional engine of a massive retail ecosystem (like Alfagift). 
It focuses on achieving zero data-inconsistency during high-concurrency scenarios (e.g., Flash Sales, Multi-Tender Checkouts) while maintaining a strict, append-only financial audit trail.

## 2. The "Mobile-First" Backend Promise
This API is designed to make iOS and Android developers smile:
- **Predictable Error Contracts:** Adheres strictly to RFC 7807 (Problem Details for HTTP APIs). No more guessing error structures.
- **Idempotency Out-of-the-Box:** Mobile apps can safely retry requests during network drops without fear of double-charging users.
- **Measured, not promised:** Latency figures come from local load tests; see `05_LOAD_TEST_PROOFS.md`. No response time is guaranteed.

## 3. Tech Stack & Infrastructure (Aligning with Enterprise Needs)
- **Core:** Java 21 LTS, Spring Boot 3.4.0, Maven.
- **Database:** PostgreSQL 16 (Relational/ACID strictness) + Hibernate 6.6.
- **Concurrency Control:** JPA pessimistic locking (PostgreSQL row locks, ordered by UUID). Redis handles idempotency keys and token revocation; no distributed locks are used.
- **Event Streaming (Message Broker):** Apache Kafka 3.5 (Spring Kafka).
- **Documentation:** OpenAPI 3.0 (Springdoc v2.7.0).
- **Testing:** JUnit 5, Mockito, Testcontainers (PostgreSQL, Redis, S3Mock).
- **Deployment:** Docker, CI (GitHub Actions), single VPS via Docker Compose and Caddy (see `deploy/README.md`).

## 4. Key Business Use Cases (The "Alfagift" Scenarios)
1. **Multi-Tender Checkout:** Combining IDR (Fiat) and A-Poin (Loyalty Points) in a single atomic transaction.
2. **High-Concurrency Flash Sale:** Safely redeeming limited vouchers using A-Poin without race conditions or overselling.
3. **Async Point Earning (in progress):** Awarding cashback points via Kafka without blocking the main checkout thread. Today the consumer only logs the event; no points are credited yet.
4. **Immutable Audit Trail:** Reversals/Refunds only. No `UPDATE` or `DELETE` on ledger balances.