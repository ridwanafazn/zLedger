# 05. Concurrency & Performance Proofs

*Bukti empiris bahwa FinLedger Engine menjaga integritas data di bawah beban konkurensi.
Angka di bawah adalah hasil eksekusi nyata di mesin lokal, bukan estimasi.*

## Lingkungan Pengujian

| Item | Nilai |
|---|---|
| Mesin | Windows 11, Docker Desktop 29 (WSL2 backend) |
| Aplikasi | Java 21 (Temurin), Spring Boot 3.4.0 |
| Database | PostgreSQL 16 (container `finledger-postgres`) |
| Redis | Redis 7 (container) |
| Kafka | Kafka 3.5 KRaft (container `cp-kafka` 7.5.0) |
| Alat uji | `curl --parallel` (harness `loadtest/local-loadtest.ps1`) |
| Tanggal | 10 November 2026 |

> **Catatan:** Skenario 1-8 diukur dengan harness PowerShell karena saat itu k6 belum tersedia.
> Pengukuran dengan k6 ada di Skenario 9.

## Skenario 1 — Flash Sale Race (saldo A_Poin terbatas)

**Setup:** satu akun dengan saldo 1.000 A_Poin, 50 request `POST /ledger/redeem`
masing-masing 100 poin dikirim **bersamaan** (bukan berurutan).

**Ekspektasi:** hanya 10 request boleh sukses (1.000 / 100), sisanya ditolak,
saldo tidak boleh negatif, tidak boleh ada error 500/deadlock.

**Hasil aktual:**

| Metrik | Hasil |
|---|---|
| `200 OK` | **10** |
| `400 Insufficient Balance` | **40** |
| `5xx` / deadlock | **0** |
| Saldo akhir | **0.0000** (tidak negatif) |
| Durasi total 50 request | 0.51 s |
| Latensi | avg 354 ms, p95 458 ms, max 465 ms |

**Kesimpulan:** pessimistic lock + urutan kunci deterministik mencegah oversell.
Sebelum perbaikan Sprint D, skenario ini menghasilkan 41 error 500
(`ObjectOptimisticLockingFailureException`) — kini nol.

## Skenario 2 — Retry Storm Idempotency

**Setup:** satu akun saldo 100.000 IDR, 50 request `POST /ledger/checkout`
identik (payload dan `X-Idempotency-Key` sama), total 10.000 IDR, dikirim bersamaan.

**Ekspektasi:** saldo hanya terpotong sekali, hanya satu jurnal terbentuk,
tidak ada error 5xx.

**Hasil aktual:**

| Metrik | Hasil |
|---|---|
| `200 OK` (termasuk dari cache) | **50** |
| `5xx` | **0** |
| Saldo akhir | **90.000** (terpotong sekali) |
| Jurnal untuk key tersebut | **1** |
| Durasi total 50 request | 0.26 s |
| Latensi | avg 150 ms, p95 177 ms, max 178 ms |

**Kesimpulan:** idempotency AOP (Redis) mengembalikan respons cache untuk retry
identik; unique constraint database menjadi lapisan kedua.

**Diulang 27 Desember 2026** pada kode terbaru: 50 request, 1 transaksi, saldo 90.000.
Kiriman yang tiba saat request pertama masih diproses dijawab `409` dan aman diulang; ini
yang biasanya terlihat di `/proof`, karena kelima request tiba hampir bersamaan.

## Skenario 3 — Validasi Double-Entry

Setiap transaksi diperiksa langsung di database:

```sql
SELECT t.id,
       SUM(CASE WHEN e.entry_type='DEBIT'  THEN e.amount ELSE 0 END) AS debit,
       SUM(CASE WHEN e.entry_type='CREDIT' THEN e.amount ELSE 0 END) AS credit
FROM journal_transactions t
JOIN ledger_entries e ON e.transaction_id = t.id
GROUP BY t.id;
```

Hasil: seluruh transaksi memiliki `debit = credit` (contoh: 100000.0000 = 100000.0000).
Endpoint `GET /ledger/transactions/{id}` mengembalikan `"balanced": true`.

## Skenario 4 — Reliabilitas Event (Transactional Outbox)

**Setup:** checkout yang menghasilkan event poin saat Kafka tersedia.

**Hasil:** event tercatat `PENDING` di tabel `outbox_events` dalam transaksi yang
sama dengan ledger, lalu relay mengubahnya menjadi `PUBLISHED`
(`attempts = 0`, `published_at` terisi) dalam ≤ 2 detik.

Jika Kafka mati, event tetap `PENDING` dan dicoba ulang hingga
`app.outbox.max-attempts` (default 5) sebelum ditandai `FAILED`. Sejak Fase N, event
`FAILED` dijadwalkan ulang setiap 5 menit, sehingga tidak ada event yang hilang
meski transaksi bisnis sudah commit.

## Skenario 5 — Flash Sale Voucher (Anti-Overselling)

**Setup:** voucher berkuota 10, 50 akun A_Poin (masing-masing 1.000 poin),
50 request `POST /vouchers/{id}/redeem` (biaya 100 poin) dikirim **paralel**.

**Hasil aktual:**

| Metrik | Hasil |
|---|---|
| `200 OK` | **10** |
| `400` (kuota habis / voucher tidak bisa diredeem) | **40** |
| `5xx` | **0** |
| Sisa kuota | **0 / 10** (tidak negatif) |
| Riwayat redeem | 10 baris (unik per owner) |
| Durasi total 50 request | 0.90 s |

**Kesimpulan:** kunci `PESSIMISTIC_WRITE` pada baris voucher menyerialkan
pengecekan + pengurangan kuota, sehingga tidak terjadi overselling meski
50 request tiba bersamaan. Diulang 27 Desember 2026: 10 berhasil, 40 ditolak, sisa kuota 0. Skenario juga diuji otomatis di
`VoucherConcurrencyIntegrationTest` (kuota 5, 20 user paralel).

## Skenario 6 — Settlement Merchant & Rekonsiliasi (Fase I)

**Setup:** harness `loadtest/settlement-smoke.ps1` pada aplikasi lokal:
checkout 40.000 IDR ke merchant baru, preview settlement (fee 1%),
buat batch, replay idempotent, payout, lalu rekonsiliasi. Skrip menunggu 63 detik karena periode baru bisa
ditutup 60 detik setelah berakhir; untuk nilai lain, samakan `-CloseDelaySeconds` dengan `SETTLEMENT_CLOSE_DELAY`.
Diulang pada 27 Desember 2026: 17 dari 17 pemeriksaan lulus.

**Hasil aktual:**

| Langkah | Hasil |
|---|---|
| Preview: gross / fee / net | **40.000 / 400 / 39.600** |
| Create batch | `201` status `PENDING` |
| Replay `X-Idempotency-Key` sama | id batch identik (bukan duplikat) |
| Create batch periode bertumpuk (key lain) | `409 Conflict` |
| Payout | `200` status `PAID`, `payoutTransactionId` terisi |
| Payout ganda | `409 Conflict` |
| Saldo merchant setelah payout | **0**, tepat |
| Pendapatan fee (`system-fee`) | **400.0000**, di jurnal payout yang sama |
| Rekonsiliasi | `BALANCED`, `discrepancyCount = 0` |
| Rekonsiliasi setelah data smoke dibersihkan | `BALANCED`, `discrepancyCount = 0` |

**Kesimpulan:** payout settlement menghasilkan jurnal `SETTLEMENT` yang seimbang
(DEBIT merchant = CREDIT clearing + CREDIT pendapatan fee) dan tidak mengubah saldo total sistem.
Rekonsiliasi memvalidasi `balance = opening_balance + ΣCREDIT − ΣDEBIT` untuk
seluruh akun sehingga drift sekecil apa pun akan terdeteksi. Uji otomatis setara:
`SettlementIntegrationTest` (3 skenario) dan `ReconciliationServiceImplTest`.

## Limitasi

- Pengujian dijalankan pada satu mesin lokal (bukan cluster), sehingga angka
  throughput bukan benchmark produksi.
- Voucher sudah dimodelkan; skenario 5 menguji kuota nyata.
- Skenario 1.000 VU seperti rencana awal memerlukan k6 dan lingkungan terpisah
  (lihat `loadtest/k6/` untuk skrip yang siap dijalankan di CI/load generator).
- Settlement belum diuji dengan volume transaksi besar (rincian item dibaca
  dalam satu query per batch; perlu pagination bila periode sangat panjang).

## Skenario 7 — Bukti Bayar & Observability (Fase J + K)

**Setup:** harness `loadtest/proof-and-observability-smoke.ps1` pada stack lokal
(aplikasi + S3Mock + Prometheus + Grafana).

**Hasil aktual:**

| Langkah | Hasil |
|---|---|
| Upload PNG valid | `201`, checksum SHA-256 64 hex, 70 byte |
| Unduh ulang & bandingkan hash | identik |
| Upload file yang sama lagi | `400` (duplikat checksum) |
| Upload `*.png` berisi teks | `400` (magic bytes tidak cocok) |
| User lain mengunduh bukti | `403` |
| Customer menghapus bukti | `403`; ADMIN → `204` |
| `/actuator/prometheus` | memuat `finledger_payment_proof_uploaded_total`, `http_server_requests_seconds_count` |
| Prometheus scrape | target `finledger-engine` **UP**, `sum(finledger_payment_proof_uploaded_total) = 2` |
| Grafana | datasource `Prometheus` + dashboard `FinLedger` ter-provision |
| **Storage S3 (instance terpisah, `STORAGE_TYPE=s3`)** | upload `201` ke bucket `finledger-proofs`, `presignedUrl` SigV4 terisi |
| GET presigned langsung ke S3 | `200`, byte identik dengan sumber |
| Unduh lewat API (server → S3) | `200`, hash identik |

**Kesimpulan:** byte file benar-benar berada di object storage (bukan database),
integritasnya dapat diverifikasi ulang kapan saja lewat checksum, dan seluruh
layanan terpantau metrik yang siap di-scrape Prometheus.

## Skenario 8 — Presigned Upload & Retensi (file besar)

**Setup:** instance kedua `STORAGE_TYPE=s3` (port 8082) + S3Mock; harness
`loadtest/presign-smoke.ps1` mengunggah file **3 MB** langsung ke storage.

**Hasil aktual:**

| Langkah | Hasil |
|---|---|
| `POST /payment-proofs/presign` | `200`, URL PUT bertanda tangan |
| `PUT` langsung ke S3 (klien → storage) | `200` |
| `POST /payment-proofs/{id}/complete` | `200` status `UPLOADED` |
| Checksum server vs hash lokal | **identik** (`2c7a7131…`) |
| Ukuran objek | 3.145.728 byte (sesuai) |
| Unduh lewat API | `200`, hash identik |
| `POST /payment-proofs/retention/run?olderThanDays=0` | menghapus 1 bukti + objeknya |
| Metadata setelah retensi | `404` |

Alert rules: 8 aturan dalam 3 grup dimuat Prometheus (`/api/v1/rules`), termasuk
`FinLedgerReconciliationDiscrepancy` dan `FinLedgerSettlementRejected`.

**Kesimpulan:** file besar tidak lagi melewati aplikasi, namun tetap diverifikasi
server (ukuran, tipe, checksum) sebelum dianggap sah; retensi menghapus metadata
dan objek secara konsisten.

## Skenario 9 — Angka acuan k6 (F1.5)

Diukur 30 Desember 2026 dengan k6 2.4.0 (container) terhadap image aplikasi di Docker Compose, Spring Boot 4.2.1, batas
memori aplikasi 1 GB. Semuanya berjalan di satu laptop, jadi angka ini hanya untuk membandingkan antar-rilis di mesin yang
sama, bukan perkiraan kemampuan VPS.

`baseline.js`, 20 pembeli bersamaan selama 30 detik, masing-masing dengan dompet sendiri:

| Permintaan | Median | p95 | p99 |
|---|---|---|---|
| Checkout | 151 ms | 447 ms | 593 ms |
| Daftar akun | 7 ms | 12 ms | 17 ms |
| Daftar transaksi | 17 ms | 25 ms | 32 ms |

8.640 permintaan, 0 gagal, 93 checkout per detik. Sesudahnya semua event terkirim, tiap checkout mendapat poinnya, dan
rekonsiliasi 0 selisih.

**Hambatan yang terlihat:** semua pembeli membayar ke toko yang sama, jadi setiap checkout mengantre untuk mengunci baris
akun toko itu. Itu sebabnya checkout jauh lebih lambat daripada pembacaan. Penjualan di banyak toko akan membaginya;
ini perlu diukur lagi setelah F2 menambah toko.

| Skenario lama lewat k6 | Hasil |
|---|---|
| `flash-sale.js`: 200 penukaran, saldo cukup untuk 10 | saldo akhir tepat 0, tidak ada 5xx, p95 196 ms |
| `idempotency.js`: 50 kiriman dengan satu kunci | saldo terpotong sekali (90.000), tidak ada 5xx |

## Skenario 10 — Katalog dan stok pada 500 toko (F2.4)

Data dari `deploy/seed-simulation.sh`, diisi dalam 35 detik termasuk backup: 501 toko, 5 DC, 5.011 produk, 529.415 saldo stok,
dan 705.884 pergerakan (database 431 MB). Lingkungan sama dengan Skenario 9.

| Pemeriksaan | Hasil |
|---|---|
| Rekonsiliasi stok seluruh data | 0 selisih, sekitar 3 detik |
| Satu saldo diubah langsung di database | Ketahuan, lengkap dengan lokasi, SKU, dan kedua angkanya |
| 150 penjualan serentak atas 100 barang (integration test) | 100 berhasil, 50 ditolak, stok 0 |
| Dokumen yang sama dikirim 20 kali serentak (integration test) | Stok berubah sekali |
| Redis dimatikan | Katalog tetap `200`, tetapi butuh 2–4 detik per permintaan karena menunggu batas waktu Redis |

`catalog.js`, 30 pembeli bersamaan tanpa jeda selama 30 detik, target p95 200 ms:

| Permintaan | p95 percobaan pertama | p95 akhir |
|---|---|---|
| Rak toko | 447 ms | 124 ms |
| Pencarian | 312 ms | 162 ms |
| Detail produk | 74 ms | 98 ms |
| Ketersediaan per toko | 113 ms | 126 ms |
| Permintaan per detik | 236 | 399 |

12.117 permintaan, 0 gagal. Detail dan ketersediaan sedikit lebih lambat karena beban totalnya naik 1,7 kali. Dua penyebab
yang diperbaiki:

1. `sku = ANY(:array)` cepat di beberapa eksekusi pertama, lalu PostgreSQL beralih ke rencana umum yang mencocokkan 1.000 SKU
   satu per satu: 138 ms per kueri. Dengan `IN (SELECT unnest(:array))` rencana umumnya 4 ms.
2. Pencarian memindai katalog dua kali, untuk total dan untuk isinya. Sekarang satu kali dengan `count(*) OVER ()`.

Cache sengaja dibatasi pada halaman pertama tiap toko, daftar tanpa toko, dan detail produk (13 MB dari 128 MB). Redis yang sama
menyimpan kunci idempotency dan pencabutan token, dan menolak tulisan saat penuh.

## Skenario 11 — Pesanan (F3.5)

`loadtest/k6/orders.js` lewat HTTP ke image rilis, dengan data simulasi yang sama dengan Skenario 10. Akun pembeli didaftarkan
skrip itu sendiri.

| Pemeriksaan | Hasil |
|---|---|
| `MODE=race`: 1.000 akun, 200 bersamaan, 100 barang | 100 lunas, 900 ditolak karena stok, 0 kegagalan lain; stok 100, dipesan 100 |
| `MODE=steady`: 30 pembeli tanpa jeda di toko acak, 30 detik | 2.062 lunas (52 per detik), 754 dibatalkan karena saldo habis, 0 gagal |
| p95 buat pesanan / bayar (target 500 ms) | 187 ms / 207 ms |
| Setelah keduanya | Rekonsiliasi saldo dan stok 0 selisih; 2.162 dari 2.162 hadiah poin masuk |

Integration test tambahan: rebutan yang sama lewat HTTP, kunci yang dikirim ulang, bayar melawan kedaluwarsa, voucher melawan
pembatalan, dan pengembalian bertahap yang jumlahnya tepat sama dengan pembayaran.

## Skenario 12 — Supply chain (F4)

Image rilis lewat HTTP, data simulasi yang sama (500 toko, 5.000 SKU, 706 ribu pergerakan). Stack lokal lain ikut menyala saat
pengukuran, jadi angka waktunya tidak bisa dibandingkan langsung dengan Skenario 11.

| Pemeriksaan | Hasil |
|---|---|
| Penerimaan barang yang sama dikirim 20 kali bersamaan | Tercatat sekali, stok naik 160 bukan 3.200 |
| Kirim 80 dari dua batch | 60 dari yang paling dekat kedaluwarsa, lalu 20 dari berikutnya |
| Penarikan batch | 54 barang di rak langsung keluar dari stok; pesanan lunas yang menunggu tetap terisi dari batch lain |
| Usulan isi ulang lewat Kafka | Muncul dalam 3,1 detik; diterima 5 kali bersamaan, satu yang berhasil |
| 10 pelanggan berebut 1 tabung | 1 berhasil, 9 ditolak |
| `orders.js` `MODE=race` | 100 lunas, 900 ditolak karena stok, 0 kegagalan lain |
| `orders.js` `MODE=steady`, 30 pembeli | 1.875 lunas (46 per detik), 0 gagal; p95 buat pesanan 259 ms, bayar 289 ms |
| Setelah semuanya | Rekonsiliasi ledger dan stok, termasuk per batch, 0 selisih |

## Skenario 13 — Service terpisah (F5)

Stack `deploy/compose.split.yaml` lewat gateway: ledger dan order di PostgreSQL, inventory di Oracle, ditambah Kafka, Redis,
Elasticsearch, dan Jaeger dengan semua permintaan direkam. Semuanya di satu laptop bersama stack lokal lain.

| Gangguan | Hasil |
|---|---|
| Inventory dimatikan | Membuat pesanan dijawab 503 dalam 1 detik; detail produk tetap terbaca |
| Ledger dimatikan setelah pesanan dibuat | Bayar dijawab 503, pesanan tetap terbaca; berhasil dibayar setelah ledger kembali |
| Ledger dibekukan saat membayar | Dijawab "masih diproses" dalam 3,1 detik; selesai sendiri 12,8 detik kemudian, saldo terpotong sekali |
| Elasticsearch dimatikan | Pencarian dijawab PostgreSQL; permintaan pertama menunggu 5 detik |
| `MODE=race`: 1.000 akun, 100 barang | 100 lunas, 900 ditolak karena stok, 0 kegagalan lain |
| `MODE=steady`, 30 pembeli | 544 lunas (15 per detik), 0 gagal; p95 buat pesanan 378 ms, bayar 399 ms |
| Setelah semuanya | Rekonsiliasi ledger dan stok 0 selisih |

Percobaan beban pertama gagal seluruhnya: Spring Cloud membatasi 25 permintaan bersamaan per service secara bawaan, dan
kelebihannya membuka pemutus arus walau service-nya sehat. Batas itu dimatikan dan dijaga `GatewayTest`.

Mode satu proses dibanding F4, diukur bergantian di stack rilis yang sama (500 toko, 5.000 SKU):

| `orders.js` | F4 | F5 satu proses |
|---|---|---|
| `race` | 100 lunas, 900 ditolak | 100 lunas, 900 ditolak |
| `steady` | 2.025 lunas (55 per detik) | 1.829 lunas (35 per detik) |
| p95 buat pesanan / bayar | 216 ms / 250 ms | 229 ms / 281 ms |

Setiap versi hanya diukur sekali, dan uji lain berjalan di laptop yang sama, jadi selisihnya belum bisa disebut penurunan yang
pasti. F6.0 mengukurnya ulang. Rollback F5 ke F4 lalu kembali ke F5 pada data yang sama lolos dengan rekonsiliasi 0 selisih.

## Skenario 14 — F4, F5, dan setelan JVM (F6.0–F6.1)

`orders.js` dengan `MODE=steady RATE=20`: 20 pesanan per detik selama 40 detik, setelah pemanasan 40 detik. Aplikasi mendapat 2 inti
dan 1 GB, sedangkan database, Kafka, dan k6 memakai inti lain. Data 500 toko dan 5.000 SKU. Versi dan setelan diukur bergantian; angkanya
median, dalam kurung nilai terkecil dan terbesar.

| Satu proses | F4 (5 putaran) | F5 (5 putaran) |
|---|---|---|
| Bayar, median | 11 ms (10–12) | 20 ms (18–21) |
| Bayar, p95 | 15 ms (13–17) | 27 ms (26–44) |
| Buat pesanan, p95 | 13 ms (12–14) | 22 ms (20–37) |
| CPU per pesanan | 33 ms (27–34) | 39 ms (35–42) |
| Penulisan paksa ke disk, ±1.600 pesanan | 5.451 | 13.333 |

F5 lebih lambat karena setiap langkah saga disimpan dalam transaksinya sendiri (ADR-014), dan satu penulisan paksa memakan ±1,5 ms di
laptop ini. JFR tidak menunjukkan satu titik panas; jalur terbesar hanya 7% CPU.

| Setelan F5 (3 putaran) | Bayar p95 | Bayar p99 | CPU per pesanan | Memori |
|---|---|---|---|---|
| Sekarang: Serial GC, heap 256–640 MB | 28 ms (25–28) | 33 ms (32–34) | 38 ms (36–41) | 586 MB |
| G1 | 34 ms (28–40) | 48 ms (39–57) | 42 ms (35–49) | 666 MB |
| Heap tetap 640 MB, objek baru 240 MB | 28 ms (25–29) | 38 ms (31–47) | 39 ms (36–39) | 730 MB |
| Virtual thread | 31 ms (29–36) | 43 ms (39–64) | 44 ms (43–47) | 581 MB |

Setelan sekarang dipertahankan. Jeda GC hanya ±0,1 detik dari 40 detik, jadi tidak banyak yang bisa dihemat dari sana. Hasil ini berlaku untuk
beban ringan di server kecil; server dengan memori lebih besar perlu diukur lagi.

Pengukuran ini menemukan dua pesanan yang gagal karena nomor acaknya kembar pada ±35.000 pesanan sehari. Bagian acaknya kini delapan
karakter, bukan enam.

## Skenario 15 — Komponen mati saat transaksi berjalan (F6.2)

`loadtest/chaos.py` pada `deploy/compose.yaml`, susunan yang dipakai di VPS. Dua puluh pembeli memesan dan membayar tanpa henti, dan
mengulang yang gagal dengan kunci yang sama. Setiap gangguan ditutup dengan mencocokkan setiap akun di database: satu kunci satu pesanan,
saldo berkurang tepat sebanyak pesanan yang lunas, poin masuk semua, tidak ada saga tersisa, dan rekonsiliasi 0 selisih.

| Gangguan | Selama gangguan | Kembali melayani | Cocok |
|---|---|---|---|
| Aplikasi dimatikan paksa | Tidak terhubung | 15,5 detik setelah dinyalakan | 671 pesanan |
| PostgreSQL mati 15 detik | `503` dalam 5 detik | 6 sampai 10 detik setelah menyala | 722 pesanan |
| PostgreSQL beku 20 detik | Menunggu, sebagian `503` | Seketika | 788 pesanan |
| Redis mati 20 detik | Tetap melayani, ±2 detik per permintaan | Seketika | 861 pesanan |
| Redis beku 20 detik | Tetap melayani, ±2 detik per permintaan | Seketika | 873 pesanan |
| Redis kehilangan semua isinya | Tidak terasa oleh pembeli | Seketika | 827 pesanan |
| Kafka mati 30 detik | Tidak terasa; poin menyusul | Poin lengkap 26 detik setelah beban berhenti | 1.931 pesanan |

Yang diperbaiki karena uji ini:

- Database mati dulu ditunggu 20 detik lalu dijawab `500`, dan login menjawab password salah. Sekarang `503` dalam 5 detik.
- Refresh token hangus bila ditukar saat database mati, sehingga penggunanya harus masuk ulang. Sekarang dikembalikan.

Yang tetap berlaku:

- Selama Redis mati, token yang sudah dicabut diterima lagi sampai kedaluwarsa, paling lama 60 menit. Ini pilihan yang disengaja
  supaya kios tetap melayani. Bila isi Redis hilang, pencabutan yang masih berlaku ikut hilang dan semua orang harus masuk ulang.
- Database yang beku, bukan mati, tidak punya batas waktu. Kueri yang sedang berjalan menunggu sampai database kembali.
- Disk penuh dan kehilangan server tidak diuji di sini; untuk yang kedua ada backup dan uji restore.

## Cara Menjalankan Ulang

```bash
deploy/seed-simulation.sh        # sekali saja; baca peringatannya dulu
docker run --rm -v "$PWD/loadtest/k6:/s:ro" -e BASE_URL=http://host.docker.internal:8080 grafana/k6:2.4.0 run /s/catalog.js
# mematikan container: hanya untuk stack uji
OWNER_ADMIN_PASSWORD=... python loadtest/chaos.py --project zlt --url http://127.0.0.1:18080
# mendaftarkan akun baru: jangan dijalankan ke server publik
docker run --rm -v "$PWD/loadtest/k6:/s:ro" -e BASE_URL=http://host.docker.internal:8080 -e MODE=race -e OWNER_ADMIN_PASSWORD grafana/k6:2.4.0 run /s/orders.js
```

```bash
# admin yang bisa menulis; di komputer lokal akun admin biasa cukup
docker run --rm -v "$PWD/loadtest/k6:/s:ro" -e BASE_URL=http://host.docker.internal:8080 \
  -e ADMIN_USER=owner-admin -e ADMIN_PASSWORD=... grafana/k6:2.4.0 run /s/baseline.js
```

```powershell
# aplikasi + docker compose harus aktif
powershell -ExecutionPolicy Bypass -File loadtest/local-loadtest.ps1 -Parallel 50
powershell -ExecutionPolicy Bypass -File loadtest/voucher-loadtest.ps1 -Users 50 -Quota 10
powershell -ExecutionPolicy Bypass -File loadtest/settlement-smoke.ps1
```
