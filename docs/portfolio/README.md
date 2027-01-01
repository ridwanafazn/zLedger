# Bahan portofolio zLedger

Studi kasus berbahasa Inggris untuk lamaran: [case-study.en.md](case-study.en.md). Isinya mencakup F1–F6.

Teks dan gambar untuk halaman proyek. Gambar aplikasi diambil pada 1 Januari 2027 dari situs yang tayang
(https://finledger-pos.vercel.app), dengan data demo. Gambar 13, 14, dan splash masih dari aplikasi lokal pada 27 Desember 2026,
karena situs publik belum punya pencairan dan pengembalian. Setiap angka bisa diulang dengan perintah di bagian akhir.

## Tagline

Kiosk belanja di atas mesin ledger double-entry. Bayar pakai rupiah dan poin sekaligus, lalu buka jurnalnya.

## Peran

Backend dan frontend, dikerjakan sendiri.

## Stack

Java 21, Spring Boot 4.2, PostgreSQL 16, Redis 7, Apache Kafka, Flyway, Testcontainers, Prometheus, Grafana,
Docker, Next.js 16, React 19, TypeScript, Tailwind CSS 4.

## Ringkasan

Orang belanja Rp138.500, membayar Rp136.000 dari saldo dan sisanya dengan 2.500 poin. Kalau koneksi putus
di tengah jalan, apakah ia tertagih dua kali? Kalau dua puluh orang berebut lima voucher, apakah kuotanya
jebol? zLedger saya buat untuk menjawab pertanyaan seperti itu dengan sistem yang bisa dicoba.

Backend-nya mencatat setiap pembayaran, hadiah poin, refund, dan pencairan ke toko sebagai jurnal dua sisi.
Di depannya ada Kiosq, kiosk belanja: isi keranjang, bayar, lalu lihat dari mana uang dan poin keluar dan ke mana
masuknya. Halaman bukti menjalankan uji tagihan ganda, rebutan voucher, dan rekonsiliasi langsung ke backend.

## Sorotan

- **Satu pembayaran, dua mata uang.** Rupiah dan poin didebit dari dompet masing-masing dan dikreditkan ke toko
  dalam satu transaksi database. Kalau salah satunya kurang, tidak ada yang terpotong.
- **Kirim ulang tidak menagih ulang.** Lima puluh permintaan kembar menghasilkan satu transaksi. Pembayaran yang
  sudah tercatat tetap dikenali dari jurnal walau data di Redis hilang.
- **Kuota voucher tidak jebol.** Lima puluh orang menukar voucher berkuota sepuluh secara bersamaan: sepuluh
  berhasil, empat puluh ditolak, sisa kuota nol. Baris voucher dikunci di PostgreSQL.
- **Poin masuk lewat Kafka.** Setiap Rp1.000 yang dibayar dengan rupiah memberi 1 poin. Event disimpan di outbox
  bersama jurnalnya, jadi tidak hilang saat Kafka mati. Refund menarik poinnya kembali.
- **Admin mengembalikan belanja dari layar.** Belanja asli tidak diubah: uang dan poinnya kembali lewat jurnal baru.
  Kalau jawaban server hilang, layar memeriksa dulu apakah pengembaliannya sudah terjadi.
- **Saldo bisa diperiksa ulang.** Rekonsiliasi menghitung kembali setiap saldo dari mutasinya dan menyimpan
  hasilnya. Salah catat dibetulkan dengan jurnal balik, bukan dengan mengubah entri lama.
- **Toko dibayar per periode.** Admin menghitung hasil penjualan, membuat batch, lalu membayarnya sekali. Periode
  tidak bisa bertumpuk, dan permintaan bayar yang dikirim ulang tidak membayar dua kali. Fee 1% tercatat sebagai pendapatan di jurnal yang sama.
- **471 test backend dan 145 test kiosk.** Test integrasi memakai PostgreSQL, Redis, dan S3Mock sungguhan di container.
  Kiosk diperiksa dengan axe di ponsel dan desktop tanpa temuan WCAG 2.2 AA.

## Gambar

| File | Keterangan | Gambar lama yang digantikan |
|---|---|---|
| `zledger-cover.webp` | Rak belanja dan struk Kiosq, dengan teknologi yang dipakai | `zledger` |
| `zledger-01-login.webp` | Halaman masuk dengan contoh jurnal dan tiga akun demo | `zledger-01-login` |
| `zledger-02-belanja.webp` | Rak belanja dengan saldo dan poin di header | `zledger-02-wallet-catalog` |
| `zledger-03-keranjang.webp` | Separuh poin dipakai, sisanya dari saldo | `zledger-03-multi-tender-cart` |
| `zledger-04-struk.webp` | Struk berisi jurnal asli, poin sudah masuk | `zledger-04-checkout-success` |
| `zledger-05-jurnal.webp` | Riwayat transaksi dan jurnal dua sisinya | `zledger-05-double-entry-audit` |
| `zledger-06-idempotency.webp` | Lima permintaan kembar, satu transaksi | `zledger-06-idempotency-proof` |
| `zledger-07-konkurensi.webp` | Dua puluh peminat, lima voucher | `zledger-07-concurrency-proof` |
| `zledger-08-rekonsiliasi.webp` | Setiap saldo cocok dengan jurnalnya | `zledger-08-reconciliation-proof` |
| `zledger-09-swagger.webp` | Dokumentasi API di Swagger UI | `zledger-09-swagger` |
| `zledger-10-cakupan-test.webp` | Laporan JaCoCo dari CI, 93% instruksi | `zledger-10-ci-coverage` |
| `zledger-11-arsitektur.webp` | Alur satu pembayaran dari kiosk sampai poin masuk | baru |
| `zledger-12-ponsel.webp` | Belanja, bayar, dan struk di ponsel | baru |
| `zledger-13-pencairan.webp` | Batch toko yang sudah dibayar setelah dipotong pengembalian, dengan jurnalnya | baru |
| `zledger-14-pengembalian.webp` | Belanja yang sudah dikembalikan, dengan jurnal baliknya | baru |
| `zledger-15-hasil-uji.webp` | Tujuh komponen dimatikan saat orang membayar, dan hasilnya | baru |
| `zledger-16-stok.webp` | Sisa stok per barang di satu toko | baru |
| `zledger-17-waralaba.webp` | Penjualan toko waralaba dan uang yang menunggu dicairkan | baru |
| `zledger-splash.webp` | Logo Kiosq terbentuk dari gagang dan keranjang saat aplikasi dibuka (gambar bergerak) | baru |

Foto produk: Open Food Facts, Open Beauty Facts (CC BY-SA), VinhNguyen.1257 lewat Wikimedia Commons
(CC BY-SA 4.0), dan satu foto domain publik. Rincian tautannya ada di README `finledger-pos`. Cantumkan
kredit ini di halaman portofolio. Logo teknologi dari Simple Icons; merek milik pemiliknya masing-masing.

## Penayangan

Dipakai di https://ridwanafazn.my.id/projects/kiosq, diperbarui 1 Januari 2027 lewat panel admin situs itu. Di Cloudinary, gambarnya
bernama `portfolio/zledger-v3-<nama>`, misalnya `zledger-v3-04-struk`; gambar 13, 14, dan splash masih memakai `zledger-v2-`. Gambar lama dibiarkan di sana untuk jaga-jaga.
Isi halamannya ada di database situs portofolio, jadi perubahan teks di sini tidak otomatis tampil.

## Cara mengulang angkanya

| Klaim | Cara |
|---|---|
| 471 test backend dan cakupannya | `mvn verify` (457), lalu buka `target/site/jacoco/index.html`; `mvn -f gateway/pom.xml verify` (14) |
| 145 test kiosk | `npm test` di `finledger-pos` |
| Tagihan ganda, voucher, rekonsiliasi | Halaman `/proof` dengan akun admin |
| 50 permintaan bersamaan | [`docs/05_LOAD_TEST_PROOFS.md`](../05_LOAD_TEST_PROOFS.md), skenario 2 dan 5 |
