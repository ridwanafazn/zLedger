# Kiosq

> Backend for a grocery store checkout. Customers pay with rupiah and loyalty points, and every payment is recorded in a **double-entry ledger** called zLedger.
>
> [Try the app](https://finledger-pos.vercel.app) · [API docs](https://zledger.191-222-34-92.sslip.io/swagger-ui/index.html) · [Front-end code](https://github.com/ridwanafazn/finledger-pos)
>
> Personal portfolio project. All balances and transactions are demo data.

[![Java 21](https://img.shields.io/badge/Java-21%20LTS-007396?logo=java)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot 3.4](https://img.shields.io/badge/Spring%20Boot-3.4-6DB33F?logo=spring-boot)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-336791?logo=postgresql)](https://www.postgresql.org/)
[![Redis](https://img.shields.io/badge/Redis-7-DC382D?logo=redis)](https://redis.io/)
[![Apache Kafka](https://img.shields.io/badge/Kafka-3.5-231F2D?logo=apache-kafka)](https://kafka.apache.org/)
[![Maven](https://img.shields.io/badge/Maven-3.10+-C71A36?logo=apache-maven)](https://maven.apache.org/)
[![CI](https://img.shields.io/github/actions/workflow/status/ridwanafazn/zLedger/ci.yml?label=CI)](https://github.com/ridwanafazn/zLedger/actions/workflows/ci.yml)
[![Security Scan](https://img.shields.io/github/actions/workflow/status/ridwanafazn/zLedger/security-scan.yml?label=security)](https://github.com/ridwanafazn/zLedger/actions/workflows/security-scan.yml)

---

## Tentang Proyek

Kiosq adalah aplikasi belanja toko sembako. Repo ini berisi backend-nya: zLedger, ledger **double-entry** yang mencatat setiap pembayaran, poin, pengembalian, dan pencairan ke toko. Di kode dan konfigurasi, backend ini masih memakai nama lama `finledger`.

1. **Multi-Tender Payment** — Pelanggan membayar item dengan campuran saldo IDR dan poin.
2. **Flash Sale Redemption** — Tebasan voucher terbatas dengan poin di bawah tekanan concurrency tinggi.
3. **Earn Points (Asynchronous)** — Setiap Rp1.000 yang dibayar dengan IDR menghasilkan 1 poin. Checkout menulis event ke outbox, Kafka mengantarnya, dan consumer mengkreditkan poin lewat jurnal `REWARD`. Refund menarik poin itu kembali.
4. **Ledger Audit** — Riwayat semua pergerakan saldo dan poin yang tidak pernah diubah (tidak ada DELETE/UPDATE pada entri ledger).
5. **Merchant Settlement & Reconciliation** — Batch pendapatan merchant (gross − refund − fee), payout sebagai jurnal `SETTLEMENT`, plus rekonsiliasi saldo akun terhadap ledger.
6. **Payment Proof Storage** — Unggah bukti bayar ke object storage (S3-compatible) dengan validasi magic bytes dan checksum SHA-256.
7. **Observability** — Metrik Prometheus (`/actuator/prometheus`) + dashboard Grafana yang di-provision otomatis.

Proyek ini dibangun sebagai **Modular Monolith** dengan **Clean Architecture**, mematuhi semua prinsip **SOLID**, dan siap untuk dokumentasi API produksi melalui **Springdoc OpenAPI 3 (Swagger UI)**.

---

## Arsitektur & Struktur Paket

```
finledger (paket utama)
├── domain          # Entities & Enums (Account, JournalTransaction, LedgerEntry, ...)
├── repository      # Spring Data JPA repositories
├── service         # Business logic interfaces + implementations
├── controller      # REST APIs (dokumentasikan via OpenAPI 3)
└── infrastructure  # Kafka config, Redis config, AOP aspects (@Idempotent), Exceptions
```

### Aturan Teknis Ketat (dari PRD/TRD)

| # | Aturan | Pelaksanaan |
|---|--------|-------------|
| 1 | **Double-Entry** | Jumlah DEBIT = Jumlah CREDIT untuk setiap `JournalTransaction` |
| 2 | **Idempotency** | `@Idempotent` (AOP + Redis): kiriman ulang dengan `X-Idempotency-Key` yang sama mendapat respons pertama; checkout juga dicek ke jurnal bila Redis kosong |
| 3 | **Concurrency** | `LockModeType.PESSIMISTIC_WRITE` pada akun dalam transaksi |
| 4 | **Immutability** | Tidak ada DELETE/UPDATE pada `LedgerEntry`; reversal via compensating entry |

---

## Teknologi

| Layer | Teknologi | Versi |
|-------|-----------|-------|
| Bahasa | Java | 21 LTS |
| Framework | Spring Boot | 3.4 |
| Database | PostgreSQL | 16 |
| Idempotency / Token | Redis (klien Redisson) | 7 / 3.33 |
| Locking | PostgreSQL row lock (`PESSIMISTIC_WRITE`) | — |
| Message Broker | Apache Kafka (`cp-kafka` 7.5.0) | 3.5 (KRaft) |
| API Docs | Springdoc OpenAPI | 2.7.0 |
| Migrasi DB | Flyway | 10.17.1 |
| Build | Maven | 3.10+ |
| Pengujian | JUnit 5, Mockito, Testcontainers | 1.21.x |

---

## Memulai Proyek (Local Development)

### Prasyarat

Pastikan berikut terpasang:

```bash
java --version      # Java 21 LTS
mvn --version       # Maven 3.10+
docker --version    # Docker Desktop
docker compose version
```

### 1. Clone repositori

```bash
git clone https://github.com/ridwanafazn/zLedger.git
cd zLedger
```

### 2. Siapkan environment

```bash
cp .env.example .env
# Ubah .env bila perlu (nilai bawaan cukup untuk development)
```

### 3. Jalankan infrastruktur (PostgreSQL, Redis, Kafka, S3Mock, Prometheus, Grafana)

```bash
docker compose up -d
```

Periksa kesehatan container:

```bash
docker compose ps
```

| Service | URL / Port | Kredensial |
|---|---|---|
| PostgreSQL | `localhost:5432` | `finledger` / `finledger_dev_secret` |
| Redis | `localhost:6379` | — |
| Kafka | `localhost:9092` | — |
| S3Mock (object storage) | `http://localhost:9091` | — |
| Prometheus | http://localhost:9090 | — |
| Grafana | http://localhost:3000 | `admin` / `admin` |

> Bukti bayar dapat memakai filesystem lokal (`STORAGE_TYPE=local`, default) atau
> S3-compatible: `STORAGE_TYPE=s3 STORAGE_ENDPOINT=http://localhost:9091 STORAGE_ACCESS_KEY=foo STORAGE_SECRET_KEY=bar`.
> MinIO dapat dipakai dengan endpoint `http://localhost:9000` (API sama).

### 4. Build dan jalankan aplikasi

```bash
mvn clean install
mvn spring-boot:run
```

Aplikasi akan berjalan di `http://localhost:8080`.

### 5. Akses dokumentasi API (Swagger UI)

Buka di browser:

```
http://localhost:8080/swagger-ui.html
```

OpenAPI JSON tersedia di:

```
http://localhost:8080/v3/api-docs
```

### 6. Observability

```bash
# metrik mentah (format Prometheus)
curl http://localhost:8080/actuator/prometheus

# target scrape & query
open http://localhost:9090

# dashboard "FinLedger Engine — Overview" (auto-provisioned)
open http://localhost:3000
```

Dashboard memuat: request rate, latency p95/p99, error 5xx, TPS checkout,
batch settlement (created/paid/rejected), nilai payout, rekonsiliasi, unggahan
bukti bayar, JVM heap, dan koneksi HikariCP.

Alert rules tersedia di `observability/alert-rules.yml` (8 aturan) dan dapat
dilihat di `http://localhost:9090/alerts` — termasuk rekonsiliasi berselisih,
settlement ditolak, lonjakan penolakan bukti bayar, 5xx tinggi, dan pool DB jenuh.

---

## Autentikasi & Otorisasi

Semua endpoint (kecuali registrasi, login, refresh, logout, dan dokumentasi) memerlukan JWT.

```bash
# 0) Registrasi pengguna baru (role otomatis CUSTOMER)
curl -X POST http://localhost:8080/api/v1/auth/register \
  -H "Content-Type: application/json" \
  -d '{"username":"budi","password":"rahasia123","email":"budi@example.com"}'

# 1) Login
curl -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"admin123"}'

# 2) Gunakan token
curl http://localhost:8080/api/v1/ledger/accounts \
  -H "Authorization: Bearer <accessToken>"
```

> Sejak Fase H, user disimpan di tabel `app_users` (BCrypt). Tiga akun demo
> di-seed sekali saat startup bila belum ada, dan **tidak** menimpa user yang
> sudah tersimpan. Password seed dapat ditimpa lewat environment
> (`ADMIN_PASSWORD`, dst) dan `JWT_SECRET`.

| Role | Akun demo | Izin |
|------|-----------|------|
| `ADMIN` | `admin` / `admin123` | Semua endpoint, termasuk kelola user (`/api/v1/users/**`) |
| `MERCHANT` | `merchant` / `merchant123` | Checkout & redeem voucher |
| `CUSTOMER` | `customer` / `customer123` | Checkout & redeem voucher, baca data miliknya |

Mekanisme keamanan tambahan:

- Password di-hash **BCrypt**, tidak pernah dikembalikan API.
- Refresh token **opaque + rotasi sekali pakai** di Redis.
- Lupa password: admin membuat password sementara (`POST /users/{id}/password-reset`). Password itu tidak bisa
  dipakai masuk, hanya untuk membuat password baru lewat `POST /auth/change-password`.
- Menonaktifkan user (`PATCH /users/{id}/status`) mencabut **semua** refresh token
  dan menandai access token aktif sebagai dicabut (Redis), sehingga akses berhenti
  seketika — bukan menunggu JWT kedaluwarsa.
- Registrasi publik tidak dapat memilih role (cegah privilege escalation). Dompetnya dibuat dalam transaksi yang sama, dengan saldo awal demo dari `WELCOME_BALANCE_IDR` (500.000) dan `WELCOME_BALANCE_POINTS` (5.000); isi `0` untuk mematikannya. Akun demo `customer` dan `merchant` mendapat dompet yang sama saat aplikasi dinyalakan, bila belum punya.

> Di Swagger UI, klik **Authorize** dan tempel `accessToken` (tanpa kata `Bearer`) untuk mencoba endpoint terproteksi.
> Endpoint yang memakai kunci idempotency menampilkan kolom `X-Idempotency-Key`; isi teks unik per aksi.
> Error 401/403 juga berformat RFC 7807.

## Endpoint API (Ringkasan)

| Method | Endpoint | Deskripsi | Status |
|--------|----------|-----------|--------|
| `POST` | `/api/v1/ledger/checkout` | Pembayaran multi-tender (IDR + poin) | ✅ |
| `POST` | `/api/v1/ledger/redeem` | Potong poin langsung, tanpa cek voucher (ADMIN) | ✅ |
| `GET` | `/api/v1/ledger/accounts/{accountId}/mutations` | Riwayat mutasi akun | ✅ |
| `POST` | `/api/v1/ledger/accounts` | Buat akun ledger | ✅ |
| `GET` | `/api/v1/ledger/accounts/{accountId}` | Detail akun | ✅ |
| `GET` | `/api/v1/ledger/accounts/{accountId}/balance` | Inquiry saldo | ✅ |
| `PATCH` | `/api/v1/ledger/accounts/{accountId}/status` | Ubah status (ACTIVE/SUSPENDED/CLOSED) | ✅ |
| `GET` | `/api/v1/ledger/accounts` | Cari akun (filter + pagination) | ✅ |
| `GET` | `/api/v1/ledger/transactions` | Daftar transaksi (filter `referenceType`, `accountId`, `from`, `to`, dan `ownerId` untuk ADMIN) | ✅ |
| `GET` | `/api/v1/ledger/transactions/{transactionId}` | Detail transaksi + entri debit/credit | ✅ |
| `POST` | `/api/v1/ledger/transactions/{transactionId}/reverse` | Reversal via jurnal kompensasi (REFUND) | ✅ |
| `POST` | `/api/v1/auth/register` | Registrasi user baru (CUSTOMER) beserta dompet IDR dan poin | ✅ |
| `POST` | `/api/v1/auth/login` | Login → access + refresh token | ✅ |
| `POST` | `/api/v1/auth/refresh` | Rotasi refresh token | ✅ |
| `POST` | `/api/v1/auth/logout` | Cabut refresh token | ✅ |
| `POST` | `/api/v1/auth/change-password` | Ganti password (atau password sementara), sesi lama dicabut, sesi baru dikembalikan | ✅ |
| `GET` | `/api/v1/auth/me` | Profil user dari database | ✅ |
| `POST` | `/api/v1/users` | Buat user dengan role apa pun, beserta dompet kecuali ADMIN (ADMIN) | ✅ |
| `GET` | `/api/v1/users` | Cari user (role/status/teks + pagination, ADMIN) | ✅ |
| `GET` | `/api/v1/users/{userId}` | Detail user (ADMIN) | ✅ |
| `PATCH` | `/api/v1/users/{userId}/status` | Aktifkan/nonaktifkan user (ADMIN) | ✅ |
| `POST` | `/api/v1/users/{userId}/password-reset` | Buat password sementara, ditampilkan sekali (ADMIN) | ✅ |
| `POST` | `/api/v1/vouchers` | Buat voucher (ADMIN) | ✅ |
| `GET` | `/api/v1/vouchers` | Katalog voucher (filter + pagination) | ✅ |
| `GET` | `/api/v1/vouchers/{voucherId}` | Detail voucher | ✅ |
| `PATCH` | `/api/v1/vouchers/{voucherId}/status` | Aktifkan/nonaktifkan voucher (ADMIN) | ✅ |
| `POST` | `/api/v1/vouchers/{voucherId}/redeem` | Redeem voucher kuota terbatas | ✅ |
| `GET` | `/api/v1/settlements/preview` | Simulasi settlement merchant (gross/refund/fee/net, ADMIN) | ✅ |
| `POST` | `/api/v1/settlements` | Buat batch settlement PENDING (ADMIN) | ✅ |
| `GET` | `/api/v1/settlements` | Daftar batch settlement (filter merchant/status, ADMIN) | ✅ |
| `GET` | `/api/v1/settlements/{settlementId}` | Detail batch + rincian jurnal (ADMIN) | ✅ |
| `POST` | `/api/v1/settlements/{settlementId}/pay` | Payout via jurnal `SETTLEMENT` (ADMIN) | ✅ |
| `POST` | `/api/v1/settlements/{settlementId}/cancel` | Batalkan batch PENDING (ADMIN) | ✅ |
| `POST` | `/api/v1/reconciliation/runs` | Jalankan rekonsiliasi saldo vs ledger (ADMIN) | ✅ |
| `GET` | `/api/v1/reconciliation/runs` | Riwayat rekonsiliasi (ADMIN) | ✅ |
| `GET` | `/api/v1/reconciliation/runs/{runId}` | Detail run + temuan (ADMIN) | ✅ |
| `POST` | `/api/v1/payment-proofs` | Unggah bukti bayar (multipart, CUSTOMER/MERCHANT/ADMIN) | ✅ |
| `GET` | `/api/v1/payment-proofs?transactionId=` | Daftar bukti bayar per transaksi | ✅ |
| `GET` | `/api/v1/payment-proofs/{proofId}` | Metadata bukti + `presignedUrl` (bila S3) | ✅ |
| `GET` | `/api/v1/payment-proofs/{proofId}/content` | Streaming isi file bukti bayar | ✅ |
| `DELETE` | `/api/v1/payment-proofs/{proofId}` | Hapus bukti bayar + blob (ADMIN) | ✅ |
| `POST` | `/api/v1/payment-proofs/presign` | Presigned upload untuk file besar (URL PUT) | ✅ |
| `POST` | `/api/v1/payment-proofs/{proofId}/complete` | Verifikasi objek hasil presigned upload | ✅ |
| `POST` | `/api/v1/payment-proofs/retention/run` | Jalankan retensi manual (ADMIN) | ✅ |
| `GET` | `/api/v1/admin/outbox` | Daftar event outbox (ADMIN) | ✅ |
| `GET` | `/api/v1/admin/outbox/summary` | Jumlah event outbox per status (ADMIN) | ✅ |
| `GET` | `/api/v1/admin/idempotency?key=` | Isi cache untuk satu key (ADMIN) | ✅ |

**Kontrak lintas-endpoint:**
- `POST`/`PATCH` wajib `X-Idempotency-Key`. Retry identik mengembalikan respons sukses yang sama (cached). Payload berbeda, atau kiriman pertama masih diproses → `409`.
- Semua error berformat **RFC 7807** (`application/problem+json`) dengan `type`, `title`, `detail`, `instance`, `errorCode`.
- Setiap respons menyertakan `X-Request-ID` (dipakai juga di log).
- Metrik checkout tersedia di `/actuator/metrics/ledger.checkout`.
- CORS diaktifkan untuk `http://localhost:3000` dan `http://localhost:5173` (atur via `CORS_ALLOWED_ORIGINS`).
- Reversal tidak mengubah transaksi asal; dibuat jurnal `REFUND` dengan entri kompensasi (`debit ↔ credit`).
- Settlement: `net = gross − refund − fee`, periode `[start, end)`, payout = jurnal `SETTLEMENT` (DEBIT merchant sebesar net + fee, CREDIT akun clearing sebesar net, CREDIT akun pendapatan `system-fee` sebesar fee). Periode bertumpuk dan payout ganda → `409`. Periode baru bisa ditutup 60 detik setelah berakhir (`SETTLEMENT_CLOSE_DELAY`), supaya pembayaran yang masih diproses tidak terlewat. Batch yang dibayar sebelum Fase R tidak diubah: fee-nya masih ada di saldo merchant.

---

## Dokumentasi Desain

| Dokumen | Isi |
|---------|-----|
| [`docs/01_PRODUCT_VISION_TRD.md`](docs/01_PRODUCT_VISION_TRD.md) | Visi produk & technical requirements |
| [`docs/02_ARCHITECTURE_DB.md`](docs/02_ARCHITECTURE_DB.md) | Arsitektur modular monolith & desain database |
| [`docs/03_API_CONTRACTS.md`](docs/03_API_CONTRACTS.md) | Kontrak API, idempotency, RFC 7807 |
| [`docs/04_AGENT_TASKS.md`](docs/04_AGENT_TASKS.md) | Roadmap eksekusi & status sprint |
| [`docs/05_LOAD_TEST_PROOFS.md`](docs/05_LOAD_TEST_PROOFS.md) | Bukti konkurensi & performa |
| [`docs/ADR/`](docs/ADR/) | Architecture Decision Records |
| [`docs/BLOB_STORAGE_DECISION.md`](docs/BLOB_STORAGE_DECISION.md) | Keputusan blob storage & bukti bayar (Fase J) |
| [`PRD TRD.md`](PRD%20TRD.md) | Product & Technical Requirements (historis) |
| [`ERD.md`](ERD.md) | Entity Relationship Diagram |
| [`docs/portfolio/`](docs/portfolio/) | Teks dan gambar untuk halaman portofolio |
| [`BUILD_MANIFEST.md`](BUILD_MANIFEST.md) | Bukti progres & roadmap |

---

## Pengujian

```bash
# Unit test (Mockito, MockMvc) — tidak butuh Docker
mvn test

# Integration test dengan Testcontainers (PostgreSQL) — butuh Docker
# PostgreSQL dan Redis dinyalakan sendiri, tidak perlu docker compose
mvn verify
```

> Unit test dijalankan oleh Surefire; integration test (`*IntegrationTest`) oleh Failsafe
> pada fase `verify`, sehingga `mvn test` tetap hijau tanpa Docker.

### Load test & static analysis

```bash
# Harness konkurensi lokal (butuh aplikasi + docker compose aktif)
powershell -ExecutionPolicy Bypass -File loadtest/local-loadtest.ps1 -Parallel 50

# Skrip k6 (jika tersedia)
k6 run -e VUS=50 -e ITERATIONS=200 loadtest/k6/flash-sale.js

# Laporan SpotBugs (dihasilkan saat mvn verify)
mvn -DskipTests verify
# → target/spotbugsXml.xml

# OWASP Dependency-Check (advisory, unduh database NVD)
mvn -Psecurity-scan -DskipTests verify
```

Hasil pengukuran nyata (flash sale race, retry storm, outbox) ada di
[`docs/05_LOAD_TEST_PROOFS.md`](docs/05_LOAD_TEST_PROOFS.md).

Laporan test tersimpan di `target/surefire-reports/`.

---

## Docker (Production)

### Bangun image

```bash
docker build -t finledger-engine:1.0.0 .
```

### Jalankan

```bash
docker run -p 8080:8080 --env-file .env finledger-engine:1.0.0
```

### Docker Compose (infrastruktur saja)

```bash
docker compose up -d
```

---

## CI/CD

Setiap push dan pull request ke `main` / `develop` akan memicu pipeline GitHub Actions:

1. Build Maven (`mvn clean verify`)
2. Test dengan PostgreSQL, Redis, dan S3Mock dari Testcontainers
3. Unggah laporan test, SpotBugs, dan JaCoCo
4. Bangun image Docker (hanya push ke `main`)

Lihat `.github/workflows/ci.yml`

---

## Kontribusi

Proyek ini adalah portofolio pribadi. Feedback, saran desain, dan pull request diterima untuk meningkatkan kualitas kode dan dokumentasi.

1. Fork repositori
2. Buat branch fitur (`git checkout -b fitur/nama-fitur`)
3. Commit mengikuti conventional commits (`feat:`, `fix:`, `docs:`, ...)
4. Buka pull request

---

## Lisensi

Proyek ini dibuat untuk portofolio. Tidak ada klien komersial yang terlibat.

---

**Dibuat oleh:** Ridwan  
**Tanggal:** Oktober 2026