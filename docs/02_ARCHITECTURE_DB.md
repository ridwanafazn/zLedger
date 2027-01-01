# 02. System Architecture & Database Design

## 1. Architectural Pattern: Modular Monolith
The project strictly follows Clean Architecture principles:
`Controller (Delivery)` -> `Service (Use Cases)` -> `Repository (Data Access)` -> `Domain (Entities)`.
Modules call each other only through ports. The same build runs as one process (the default, used on the VPS) or as three
services, `ledger`, `order` and `inventory`, each with its own database behind Spring Cloud Gateway. See
[ADR-013](ADR/013-service-split.md) and [ADR-014](ADR/014-order-saga.md).

## 2. Double-Entry Database Schema (PostgreSQL)

### Table: `accounts`
Stores the balances. Locked pessimistically during transactions.
- `id` (UUID, PK)
- `owner_id` (VARCHAR): Belongs to User, Merchant, or System.
- `account_name` (VARCHAR): Human-readable label.
- `account_type` (ENUM): ASSET, LIABILITY, REVENUE, EXPENSE.
- `currency` (ENUM): IDR, A_POIN.
- `balance` (DECIMAL 19,4)
- `opening_balance` (DECIMAL 19,4): saldo awal baseline rekonsiliasi; saldo ekspektasi = `opening_balance + CREDIT − DEBIT`.
- `status` (ENUM): ACTIVE, SUSPENDED, CLOSED.
- `version` (BIGINT): JPA Optimistic Lock.

### Table: `journal_transactions`
The header for a business event (e.g., "Checkout #123").
- `id` (UUID, PK)
- `idempotency_key` (VARCHAR 255, UNIQUE): Redis-backed lock prevents duplicates.
- `reference_type` (ENUM): PAYMENT, REDEMPTION, REFUND, REWARD, SETTLEMENT.

System-generated keys use the prefixes `REWARD-`, `REVERSAL-` and `VOUCHER-`; checkout rejects them from clients.

**Earn points.** `floor(IDR tender / 1000)` points per payment.
1. Checkout writes a `POINTS_AWARDED` event to the outbox in the same transaction.
2. The relay publishes it to Kafka. After 5 failures the event becomes `FAILED` and is retried every 5 minutes.
3. The consumer locks the payment journal, recomputes the points from its ledger entries and posts a
   `REWARD` journal (DEBIT promo pool `system`, CREDIT customer) keyed `REWARD-<paymentId>`, so
   duplicate events credit once.
4. Reversing a payment also reverses its reward in the same transaction. If the points were already
   spent, the points balance goes negative. A payment refunded before step 3 never earns points.

Checkout only moves money from `LIABILITY` (customer) to `REVENUE` (merchant) accounts, so two
wallets cannot pay each other back and forth to mint points.

### Table: `ledger_entries`
The immutable movements (Debits/Credits). 
*Rule: Total DEBIT must exactly equal Total CREDIT per transaction.*
- `id` (UUID, PK)
- `transaction_id` (UUID, FK)
- `account_id` (UUID, FK)
- `entry_type` (ENUM): DEBIT, CREDIT.
- `amount` (DECIMAL 19,4)

### Table: `app_users`
User store for authentication (migration `V6`).
- `id` (UUID, PK)
- `username` (VARCHAR 64, UNIQUE, lowercase)
- `password_hash` (VARCHAR 100): BCrypt, never returned by the API.
- `email` (VARCHAR 255, UNIQUE, nullable)
- `full_name` (VARCHAR 128, nullable)
- `enabled` (BOOLEAN): disabling revokes refresh tokens and active access tokens (Redis).
- `must_change_password` (BOOLEAN, V11): set by an admin reset; login is refused until the owner picks a new password.
- `version` (BIGINT): JPA optimistic lock.

### Table: `app_user_roles`
RBAC roles per user (`ADMIN`, `MERCHANT`, `CUSTOMER`), composite PK `(user_id, role)`.
Demo users are seeded once from `app.security.users` only when they do not exist yet.

### Tables: `vouchers` & `voucher_redemptions`
Voucher catalog with limited quota. Quota is decremented under `PESSIMISTIC_WRITE`
so concurrent redeems cannot oversell; `(voucher_id, owner_id)` is unique so a
user can redeem the same voucher only once.
- `vouchers`: `code`, `points_cost`, `total_quota`, `remaining_quota`, period, status.
- `voucher_redemptions`: link to voucher, owner, ledger `transaction_id`, points spent.

### Tables: `merchant_settlements` & `settlement_items` (Fase I)
Batch settlement pendapatan merchant; nilai batch adalah **snapshot** dan tidak
berubah setelah dibuat.
- `merchant_settlements`: `merchant_id`, `currency`, periode `[period_start, period_end)`,
  `gross_amount`, `refund_amount`, `fee_percent`, `fee_amount`, `net_amount`,
  status `PENDING|PAID|CANCELLED`, `payout_transaction_id` (jurnal `SETTLEMENT`),
  `idempotency_key` (UNIQUE).
- `settlement_items`: satu baris per jurnal kontribusi (`transaction_id`, `reference_type`,
  `entry_type`, `amount`, `signed_amount`, `occurred_at`), UNIQUE `(settlement_id, transaction_id)`.

Rumus: `gross` = total CREDIT merchant dari jurnal `PAYMENT` dalam periode;
`refund` = total DEBIT merchant dari jurnal `REFUND` (reversal `PAYMENT`);
`fee = (gross − refund) × fee_percent / 100` (skala 4, HALF_UP);
`net = gross − refund − fee`. Payout memposting jurnal `SETTLEMENT`
(DEBIT akun merchant sebesar net + fee, CREDIT akun clearing `system-settlement` sebesar net,
CREDIT akun pendapatan `system-fee` sebesar fee; tanpa entri fee bila fee nol).

### Tables: `reconciliation_runs` & `reconciliation_discrepancies` (Fase I)
Audit trail rekonsiliasi saldo terhadap ledger.
- `reconciliation_runs`: `status` (`BALANCED|DISCREPANCY`), `accounts_checked`,
  `discrepancy_count`, `unbalanced_journal_count`, `total_abs_variance`,
  `triggered_by`, `started_at`, `completed_at`.
- `reconciliation_discrepancies`: `run_id`, `account_id` (nullable), `discrepancy_type`
  (`BALANCE_MISMATCH|UNBALANCED_JOURNAL`), `expected_balance`, `actual_balance`, `variance`, `detail`.

Saldo ekspektasi = `opening_balance + ΣCREDIT − ΣDEBIT`. Selisih dilaporkan sebagai temuan,
bukan diperbaiki otomatis, agar jejak audit tetap utuh.

### Table: `payment_proofs` (Fase J)
Metadata bukti bayar; byte file berada di object storage (MinIO/S3/local), bukan di PostgreSQL.
- `transaction_id` (FK `journal_transactions`), `uploader_id`
- `object_key` (UNIQUE), `original_filename`, `content_type`, `size_bytes`
- `checksum_sha256` (UNIQUE per transaksi bila terisi) — mencegah unggahan file yang sama dua kali
- `status` (`PENDING|UPLOADED`), `upload_method` (`MULTIPART|PRESIGNED`), `expires_at`
- `created_at`

Dua jalur unggah:
1. **multipart** (≤ 5 MB) — divalidasi di server (MIME + magic bytes + ukuran) sebelum disimpan;
2. **presigned** (≤ 50 MB) — server membuat metadata `PENDING` + URL PUT bertanda tangan,
   klien mengunggah langsung ke storage, lalu `POST /payment-proofs/{id}/complete`
   memverifikasi ukuran, tipe, dan checksum (dibaca dari storage) sebelum menandai `UPLOADED`.

Retensi: job harian menghapus bukti `UPLOADED` yang lebih tua dari
`app.storage.retention-days` (default 365) dan metadata `PENDING` yang presigned-nya
kedaluwarsa, termasuk objek di storage. Dapat dipicu manual oleh ADMIN.

Detail keputusan: [`BLOB_STORAGE_DECISION.md`](BLOB_STORAGE_DECISION.md).

## 3. Observability (Fase K)

- **Metrik:** Micrometer → `/actuator/prometheus` (registry Prometheus).
  - HTTP: `http_server_requests_seconds{...}` (histogram, p50/p95/p99).
  - Domain: `finledger.checkout` (timer), `finledger.settlement.created|paid|cancelled|rejected`,
    `finledger.settlement.payout.amount`, `finledger.reconciliation.runs|discrepancies|duration`,
    `finledger.payment_proof.uploaded|rejected|size.bytes`.
  - Runtime: JVM, HikariCP, Tomcat.
  - Tag global `application=finledger-engine`.
- **Scrape:** Prometheus (`observability/prometheus.yml`, port 9090) menarik
  `host.docker.internal:8080/actuator/prometheus` setiap 15 detik.
- **Jejak permintaan (F5.1):** OpenTelemetry lewat Micrometer Tracing. Satu jejak mencakup gateway, ketiga service, dan
  consumer Kafka, karena `traceparent` ikut disimpan di outbox. Mati secara bawaan; nyalakan dengan `TRACING_SAMPLING` dan
  `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT`.
- **Saga:** `finledger.saga.*`, dan `finledger.circuit.open` per service tujuan di mode terpisah.
- **Alert rules:** `observability/alert-rules.yml` (3 grup, 8 aturan):
  `FinLedgerDown`, `FinLedgerHigh5xxRate`, `FinLedgerHighLatencyP95`,
  `FinLedgerReconciliationDiscrepancy`, `FinLedgerSettlementRejected`,
  `FinLedgerPaymentProofRejectedSpike`, `FinLedgerPresignedUploadExpired`,
  `FinLedgerHikariPoolSaturated`. Lihat `http://localhost:9090/alerts`.
- **Visualisasi:** Grafana (port 3000) dengan datasource & dashboard yang di-provision otomatis
  (`observability/grafana/`).
- `/actuator/prometheus` dibuka untuk scrape; di produksi batasi lewat network policy
  atau `management.server.port` terpisah.