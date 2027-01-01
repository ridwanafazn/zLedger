# 07. Progress Log & Handover

> Dokumen ini adalah **sumber kebenaran status proyek** agar pekerjaan tidak hilang
> saat sesi/agent berganti. Perbarui setiap akhir fase.

## Cara Melanjutkan (untuk agent berikutnya)

1. Baca `docs/04_AGENT_TASKS.md` (roadmap) dan dokumen ini.
2. Jalankan infrastruktur: `docker compose up -d`.
3. Jalankan aplikasi: `mvn spring-boot:run` (port 8080).
4. Login: `POST /api/v1/auth/login` (`admin/admin123`).
5. Registrasi user baru: `POST /api/v1/auth/register`.
6. Jalankan test: `mvn test` (unit, tanpa Docker) / `mvn verify` (butuh Docker;
   PostgreSQL dan Redis dinyalakan sendiri oleh test).
7. Cek status fase di tabel bawah; lanjutkan dari fase berstatus 🚧.

## Status Fase

| Fase | Nama | Status | Commit |
|---|---|---|---|
| 1–7 | Core ledger, Kafka, controller, test | ✅ | `fb26b7a` |
| A | Account CRUD + idempotency + test | ✅ | `406d9bc`…`ab91bbc` |
| B | Locking deterministik + guard status | ✅ | `09cd62f` |
| C | RFC 7807, idempotency sejati, transaksi, observability | ✅ | `355a570`…`49e63c1` |
| D | JWT/RBAC, Outbox, load proof, CI/static analysis | ✅ | `b3f2592`…`302cda2` |
| E | Reversal, mutasi paginated, filter, CORS, refresh token | ✅ | `80c9cbe` |
| F | CI green + quality gate (JaCoCo, ArchUnit) | ✅ | `72a3251` + perbaikan `api.version` |
| G | Domain voucher & flash sale nyata | ✅ | commit Fase G |
| H | User DB + registrasi + revokasi token | ✅ | `231c7a8`…`311514b` |
| I | Settlement & reconciliation | ✅ | `5d1f03b` |
| J | Blob storage / bukti bayar | ✅ | commit Fase J+K |
| K | Observability (Prometheus/Grafana) | ✅ | commit Fase J+K |
| L | Deploy ke satu VPS (Docker Compose + Caddy) | ✅ | `7fb96bc`…`4527986` |
| M | Kepemilikan dompet + validasi poin | ✅ di branch `fix/wallet-ownership`, belum di-deploy | `3fbb380` |
| N | Earn points sungguhan (jurnal `REWARD`) | ✅ di branch `feat/earn-points`, belum di-deploy | commit Fase N |
| O | Rombak kiosk, tagihan ganda, refresh token, test dan CI kiosk | ✅ di branch `feat/quality`, belum di-deploy | `ccd13a1`, `7b88e7a` |
| P | Identitas visual kiosk (logo, ikon, foto produk) dan bahan portofolio | ✅ di branch `feat/quality`, belum di-deploy | commit Fase P |

## Keputusan Teknis Penting

| Topik | Keputusan | Alasan |
|---|---|---|
| Idempotency | AOP Redis + fingerprint payload + cache respons; scope `Class.method` | Retry identik harus mengembalikan respons sukses, bukan 409 |
| Locking | `flush()` → detach → reload `PESSIMISTIC_WRITE` → salin state; urut UUID | Menghindari optimistic failure & deadlock |
| Enum PostgreSQL | `@JdbcTypeCode(SqlTypes.NAMED_ENUM)` | Kolom native enum menolak varchar |
| Kafka | Transactional Outbox + relay terjadwal | Tidak ada event hilang saat commit |
| Auth | JWT HS256 + refresh token opaque di Redis (rotasi) | Stateless + revokasi |
| User store | Tabel `app_users` + `app_user_roles`, BCrypt; seed konfigurasi hanya saat user belum ada | Registrasi nyata & audit; kredensial demo tetap jalan |
| Revokasi akses | Redis `finledger:auth:revoked:{username}` + `revokeAll` refresh token | Disable user berlaku seketika, tanpa menunggu JWT kedaluwarsa. Setelah ganti password hanya token yang terbit sebelumnya yang ditolak |
| Registrasi publik | Role dikunci `CUSTOMER`; MERCHANT/ADMIN hanya lewat admin | Mencegah privilege escalation |
| Error | RFC 7807 `application/problem+json` | Kontrak FE konsisten |
| Reversal | Jurnal `REFUND` kompensasi, bukan UPDATE/DELETE | Immutability audit trail |
| Settlement | Snapshot `PENDING` → payout jurnal `SETTLEMENT` (DEBIT merchant, CREDIT clearing + pendapatan fee) | Payout = perpindahan dana nyata, dapat diaudit sebagai jurnal biasa |
| Anti-overlap settlement | `pg_advisory_xact_lock(hashtext(merchant:currency))` + cek rentang `[start, end)` | Dua admin paralel tidak bisa membuat periode bertumpuk; batch CANCELLED membebaskan periode |
| Fee settlement | `(gross − refund) × fee%`, skala 4 `HALF_UP`, default 1% (`app.settlement.fee-percent`) | Pembulatan deterministik & dapat dikonfigurasi |
| Rekonsiliasi | `opening_balance` + `ΣCREDIT − ΣDEBIT`, hasil disimpan sebagai run + temuan | Saldo awal seed tidak lagi menghasilkan selisih palsu; audit trail permanen |
| Bukti bayar | Proxy upload multipart + validasi magic bytes + SHA-256, blob di object storage | File divalidasi sebelum disimpan; tidak ada objek yatim; port `BlobStorage` tetap siap untuk presigned upload |
| Presigned upload | Metadata `PENDING` + PUT bertanda tangan (S3), verifikasi ukuran/tipes/checksum saat complete | File besar tidak membebani aplikasi, tetapi tetap divalidasi server sebelum dipakai |
| Retensi bukti bayar | Job harian: hapus `UPLOADED` > N hari + `PENDING` kedaluwarsa, termasuk objek storage | Tidak ada byte yatim; kepatuhan retensi dapat diatur via konfigurasi |
| Alerting | 8 aturan Prometheus (availability, 5xx, latency, rekonsiliasi, settlement, bukti bayar, Hikari) | Masalah finansial/kapasitas terdeteksi otomatis, bukan dari dashboard manual |
| Object storage | Port `BlobStorage`; default `local`, `s3` untuk MinIO/S3 (S3Mock di compose karena image MinIO tidak tersedia di env ini) | Kode produksi sama dengan demo; tanpa Docker tetap bisa diuji |
| Metrik | Micrometer Prometheus + metrik bisnis berprefix `finledger.*` | Satu sumber kebenaran untuk alert & dashboard, tanpa agent tambahan |
| Test | Surefire unit, Failsafe integration | `mvn test` tetap jalan tanpa Docker |

## Lingkungan Lokal

- Java 21 (Temurin), Maven 3.10, Docker Desktop 29.
- PostgreSQL 16, Redis 7, Kafka 3.5 (KRaft, `cp-kafka` 7.5.0), S3Mock, Prometheus, Grafana via `docker-compose.yml`.
- Testcontainers kini berjalan lokal **dan** di CI dengan system property
  `api.version=1.43` (Docker modern menolak API < 1.40).
- k6 dijalankan lewat container `grafana/k6:2.4.0` (cara di `docs/05`, Skenario 9). Harness PowerShell di
  `loadtest/` tetap dipakai untuk bukti konkurensi lama.

## Known Issues / Utang Teknis

1. Saldo A_POIN bisa negatif bila pembayaran di-refund setelah poinnya terpakai (disengaja);
   poin berikutnya menutupnya lebih dulu.
2. `POST /ledger/redeem` (legacy, kini khusus ADMIN) tidak mengecek voucher maupun kuota, dan idempotency-nya
   hanya efektif bila klien mengirim header.
3. SpotBugs report-only (belum fail build).
4. Reset password hanya lewat admin (belum ada email). Password sementara tidak punya masa berlaku, dan belum ada
   batas percobaan untuk login maupun ganti password.
5. JWT tidak membawa `jti`; revokasi berbasis username dan waktu terbit, jadi satu perangkat tidak bisa dicabut sendiri (cukup untuk skala portofolio).
6. Batch yang dibayar sebelum Fase R tidak punya jurnal fee; fee-nya masih di saldo merchant.
   Refund setelah periode ditutup membuat payout batch itu ditolak; batalkan lalu hitung ulang sampai setelah
   refund, dan batch baru bisa langsung dibayar. Payout baru perlu menunggu penjualan berikutnya bila refund lebih
   besar dari penjualan yang belum dibayar, atau bila batch sesudahnya sudah terlanjur dibayar.
7. Settlement membaca seluruh item jurnal satu periode dalam satu query (belum paginated);
   untuk merchant volume besar sebaiknya ditambah preview berbasis agregasi SQL.
8. Payout belum memakai jurnal reversal untuk "batalkan payout" (hanya reversal manual admin
   lewat `POST /ledger/transactions/{id}/reverse`).
9. Upload multipart mem-buffer file di memori (maksimum 5 MB). File yang lebih besar
   harus memakai jalur presigned (`presign` → PUT → `complete`), yang hanya tersedia
   saat `app.storage.type=s3`.
10. (selesai di F1.4) Metrik pindah ke port 8081 yang tidak dibuka ke internet.
11. Alert masih tampil di Prometheus (`/alerts`); belum ada Alertmanager/Slack routing.
12. Retensi berjalan harian pada satu instance; bila aplikasi di-scale-out, job perlu
    distributed lock (mis. ShedLock) agar tidak berjalan ganda.
13. (selesai di F1.4) Checkout hanya menerima akun toko yang terdaftar.
14. Admin demo kini read-only, tetapi masih bisa membaca data pengguna dan transaksi, termasuk milik orang yang mendaftar sendiri.
15. Batas percobaan masuk memakai IP yang terlihat backend. Lewat Vercel itu IP Vercel, jadi praktis per username.

## Riwayat Perubahan

| Tanggal | Perubahan |
|---|---|
| 2026-11-10 | Fase A–E selesai; 93 test hijau; push `80c9cbe` |
| 2026-11-10 | Fase F: fix CI (`api.version=1.43`), JaCoCo 50% (aktual 80.9%), ArchUnit 4 rule, artefak laporan |
| 2026-11-10 | Fase G: domain voucher (kuota atomik, unique redeem per user), 114 unit + 6 integration hijau, bukti 50 paralel kuota 10 |
| 2026-11-10 | OWASP Dependency-Check dipindah ke `security-scan.yml` (mingguan/manual + cache + NVD_API_KEY) agar CI push tetap cepat |
| 2026-11-10 | Fase H: user DB (V6 `app_users`/`app_user_roles`), registrasi publik, CRUD user admin, revokasi token seketika, 135 unit + 8 integration hijau, coverage 86.5% |
| 2026-11-10 | Fix config: `springdoc:`/`management:` yang termakan komentar di `application.yml`; hapus `spring.profiles.active` ilegal dari `application-prod.yml` (profil prod sudah diuji start & health UP) |
| 2026-11-10 | Hardening: `logout` dapat dipanggil tanpa access token (cukup refresh token); 135 unit + 9 integration hijau |
| 2026-11-10 | Fase I: settlement merchant (V8 `merchant_settlements`/`settlement_items`) + rekonsiliasi audit (V7 `opening_balance`, `reference_type.SETTLEMENT`), endpoint ADMIN, 165 unit + 12 integration hijau, smoke HTTP 15/15 lulus |
| 2026-11-10 | Fase J: bukti bayar (V9 `payment_proofs`), port `BlobStorage` (local/S3), validasi magic bytes + SHA-256, streaming unduh, presigned URL; smoke 21/21 lulus (termasuk jalur S3 nyata ke S3Mock) |
| 2026-11-10 | Fase K: Micrometer Prometheus (`/actuator/prometheus`), 12 panel Grafana auto-provisioned, metrik bisnis settlement/rekonsiliasi/bukti bayar, Prometheus target UP |
| 2026-11-10 | Backlog J/K tuntas: V10 (`status`/`upload_method`/`expires_at`), presigned upload (presign → PUT → complete, verifikasi checksum server), retensi harian + endpoint manual, 8 alert rules Prometheus; smoke presign 14/14 (file 3 MB langsung ke S3) |
| 2026-11-10 | Fix config: `application-dev.yml` menimpa `management.endpoints.web.exposure.include` tanpa `prometheus` (CI `SPRING_PROFILES_ACTIVE=dev` mengembalikan 500 pada `/actuator/prometheus`); ditangkap CI run `42772889107` |

| 2026-12-08 | Fase L: stack Docker Compose + Caddy untuk satu VPS |
| 2026-12-27 | Fase M: non-admin hanya bisa memakai dompet miliknya, poin ≤ 0 ditolak, username pemilik dompet tidak bisa didaftarkan; dokumen diselaraskan dengan kode |
| 2026-12-27 | Fase N: earn points 1 per Rp1.000 IDR (outbox → Kafka → jurnal `REWARD`), penarikan poin saat refund, event `FAILED` dikirim ulang, checkout hanya pelanggan → merchant, `/ledger/redeem` khusus ADMIN |
| 2026-12-27 | Rombak frontend "Label Rak" selesai. Aplikasi kini selalu berjalan dalam UTC: sebelumnya waktu mengikuti zona mesin, sehingga uji voucher di `/proof` gagal bila backend jalan di luar Docker. Baris lama dari mesin WIB akan tampil 7 jam lebih maju |
| 2026-12-27 | Tagihan ganda ditutup: checkout dengan key yang sudah tercatat di jurnal menjawab transaksi aslinya walau Redis kosong, dan kunci proses di Redis hanya 120 detik supaya server yang mati tidak menahan percobaan ulang 24 jam. Refresh token diambil dan dihapus sekaligus. Endpoint admin punya test; semua integration test menyalakan Redis sendiri |
| 2026-12-27 | Fase P: kiosk memakai logo, ikon, dan foto produk asli; bahan portofolio di `docs/portfolio/`; dokumen diselaraskan ulang dan uji konkurensi diulang |
| 2026-12-27 | Fase Q: registrasi membuat dompet beserta saldo awal demo dalam satu transaksi; settlement menolak periode yang belum lewat 60 detik (pembayaran yang tersimpan setelah batch dibuat dulu bisa terlewat selamanya); kiosk punya logo baru, splash, layar `/daftar` dan `/settlement`. Akun demo `customer` dan `merchant` mendapat dompet saat start, dan `settlement-smoke.ps1` disesuaikan (16/16 lulus) |
| 2026-12-27 | Fase R: fee settlement dicatat sebagai pendapatan (`system-fee`) dalam jurnal payout yang sama, sehingga saldo merchant habis setelah dibayar; smoke 17/17 lulus |
| 2026-12-27 | Fase S: kiosk punya layar `/pengembalian` dan `/pengguna`; daftar transaksi memuat `payerId` dan `reversedById` serta filter `ownerId` untuk admin; user buatan admin mendapat dompet dan tidak bisa mengambil alih dompet yang sudah ada; payout yang tertahan karena refund bisa diselesaikan dengan hitung ulang (ada test-nya) |
| 2026-12-27 | Fase T: reset password oleh admin dan ganti password oleh pemilik akun (V11 `must_change_password`), dengan layarnya di kiosk; revokasi memakai waktu terbit token, sehingga token lama tidak hidup lagi saat akun diaktifkan kembali |
| 2026-12-27 | Fase U: layar voucher untuk admin (`/voucher`) dan tiga voucher contoh dari `seed-demo.sh`; ringkasan dan detail transaksi memuat `ownerId`, sehingga Riwayat admin menyebut pemilik dompetnya; ubah status voucher mengunci barisnya supaya tidak bentrok dengan penukaran yang sedang berjalan |
| 2026-12-30 | **F1 (fondasi), belum dipasang di VPS.** F1.1: backup, uji restore, dan restore. F1.2: Spring Boot 4.2.1, package `com.kiosq.zledger`. F1.3: outbox berurutan per kunci untuk banyak relay, dead-letter topic dengan kirim ulang, aplikasi tetap hidup tanpa Kafka. F1.4: lokasi (V13), enam role, admin demo read-only, batas percobaan masuk, metrik di port 8081. F1.5: image di GHCR, `release.sh` dengan rollback otomatis, angka acuan k6. F1.2 dan F1.3 harus dirilis bersama: dengan F1.2 saja, empat test poin lewat Kafka gagal |
| 2026-12-30 | **F2 (katalog, toko, stok), belum dipasang di VPS.** F2.0: produk dan paket (V14), kelola produk dan lokasi. F2.1: ledger stok (V15) dengan pergerakan permanen, stok awal, dan rekonsiliasi. F2.2: kiosk belanja dari API per toko, `/produk/[sku]`, `/pilih-toko`, `/toko/stok`, `/pusat/produk`, `/pusat/lokasi`. F2.3: cache katalog bergenerasi. F2.4: data simulasi 500 toko dan 5.000 SKU, p95 katalog di bawah 200 ms. Pembelian belum mengurangi stok; itu F3 |
| 2026-12-30 | **F3 (pesanan), belum dipasang di VPS.** F3.0–F3.2: pesanan dengan harga dari server, stok ditahan 15 menit lalu lepas sendiri, stok dan ledger dalam satu transaksi (V16). F3.3: `/pesanan`, `/pesanan/[id]`, `/toko/pesanan`. F3.4: voucher memotong belanja dan pengembalian per barang (V17). F3.5: 1.000 pembeli berebut 100 barang, tepat 100 lunas. V18 (hapus role `MERCHANT`) ditunda supaya rollback ke versi live tetap mungkin. Uji rilis menemukan `backup.sh` sesekali menolak dump yang utuh (`grep -q` dengan `pipefail`); sudah diperbaiki |
| 2026-12-30 | **F4 (supply chain), belum dipasang di VPS.** F4.0–F4.2: supplier, pembelian, penerimaan per batch, pengiriman DC ke toko dengan batch terdekat kedaluwarsa lebih dulu (V18). F4.3–F4.5: usulan isi ulang dari event stok, opname dengan persetujuan, lacak dan tarik batch (V19). F4.6–F4.7: tabung dan galon bernomor seri, royalti per toko (V20). Dua belas halaman baru. Uji 1.000 pembeli menemukan pembayaran pertama yang bersamaan ke toko baru saling menggagalkan saat dompet toko dibuat; sudah diperbaiki. Penghapusan role `MERCHANT` tetap ditunda dan akan memakai nomor migrasi baru |
| 2026-12-30 | **F5 (tiga service), belum dipasang di VPS.** F5.0: kontrak event berversi. F5.1: jejak OpenTelemetry. F5.2–F5.3: service ledger, order, dan inventory dari satu jar, dengan saga yang menyelesaikan atau membatalkan pesanan setelah gangguan (V21). F5.4: gateway. F5.5: pencarian Elasticsearch dari Kafka. F5.6: inventory di Oracle. VPS tetap memakai satu proses tanpa komponen baru. Uji di stack nyata menemukan dua hal: gateway hanya melewatkan 25 permintaan bersamaan per service lalu menganggap service rusak, dan pencarian menunggu tanpa batas saat Elasticsearch membeku; keduanya sudah diperbaiki dan dijaga test |
| 2026-12-30 | **F6.0–F6.1 (load test pembanding dan JVM), di laptop.** F5 membayar dalam 20 ms, F4 11 ms, karena langkah saga ditulis ke disk satu per satu. Tiga setelan JVM lain tidak lebih baik, jadi tidak ada yang diubah. Nomor dokumen kini delapan karakter acak: dengan enam, dua pesanan mendapat nomor kembar |
| 2026-12-30 | **F6.2 (simulasi gangguan), di laptop.** Tujuh gangguan saat transaksi berjalan: aplikasi, PostgreSQL, Redis, dan Kafka dimatikan atau dibekukan. Tidak ada tagihan ganda atau stok selisih. Diperbaiki: database mati kini dijawab `503` dalam 5 detik, login tidak lagi menyebut password salah, dan refresh token tidak hangus |
| 2027-01-01 | **F6.3 (bukti dan dokumen), di laptop.** Tab "Hasil uji" di `/proof`, [runbook](09_RUNBOOK.md) yang perintahnya dicoba di stack lokal, studi kasus berbahasa Inggris, dan alert untuk pesanan yang tertahan. F6 selesai |
| 2027-01-01 | **F1–F6 terpasang di VPS dan Vercel.** Backend `450f948`, skema V11 ke V21, situs putus 2 menit. Backup dan uji restore lulus sebelum dan sesudah rilis, selisih 0 (menutup F1.1 dan F1.5). RAM tersedia sesudah rilis 2,2 GB. Backup harian jam 02.00 WIB lewat cron; salinan di luar VPS belum otomatis. Metrik internal tidak lagi terbuka untuk umum. Gambar portofolio diambil ulang dari situs yang tayang |

## Catatan CI

- **Status: hijau** (run `42791317740`, 4m07s) untuk commit backlog J/K `fd1073b`.
- Run hijau sebelumnya: `42773495899` (Fase J+K `e26fc9c`), `42766358423` (Fase I), `42763365595` (dokumentasi Fase H), `42763170381` (logout).
- Run **gagal** `42772889107` menemukan bug konfigurasi nyata: `application-dev.yml`
  menimpa `management.endpoints.web.exposure.include` tanpa `prometheus`
  (`SPRING_PROFILES_ACTIVE=dev` dipakai CI), sehingga `/actuator/prometheus` → 500.
  Diperbaiki di `e26fc9c` dan dijaga oleh regression test.
- `ci.yml` (setiap push): unit + integration + SpotBugs + JaCoCo. Target < 5 menit.
- Uji lokal terakhir (F5): **228 unit + 224 integration**, ditambah 14 test gateway. F2: **222 unit + 113 integration**. F1: 218 + 76. Sebelum F1: 217 + 38, cakupan instruksi 85%, baris 87%, cabang 66%.
  Integration test presigned upload memakai container `adobe/s3mock:3.5.2`, sehingga
  jalur S3 nyata ikut diuji di CI.
- `security-scan.yml` (mingguan/manual/perubahan `pom.xml`): OWASP Dependency-Check.
  - Tanpa secret `NVD_API_KEY`, scan **dilewati** (dependency-check mengunduh
    421.868 record NVD dan bisa 30–60 menit).
  - Tambahkan secret `NVD_API_KEY` di repo untuk mengaktifkan.
  - Database NVD dan plugin di-cache lewat `actions/cache`.
