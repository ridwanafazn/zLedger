# ADR-013: Tiga Service dari Satu Kode

- **Status:** Diterima (F5.2, F5.4)
- **Tanggal:** 2026-12-30
- **Konteks:** ADR-011 menjanjikan modul bisa dipisah menjadi service. VPS yang ada hanya 4 GB dan tidak cukup untuk beberapa
  JVM, Oracle, dan Elasticsearch sekaligus.

## Keputusan
- Satu jar, empat cara menjalankannya. Tanpa profil, semua modul berjalan dalam satu proses seperti sebelumnya. Profil `ledger`,
  `order`, atau `inventory` hanya menyalakan modul miliknya; port ke modul lain otomatis menjadi panggilan HTTP.
- Kode bisnis tidak tahu modul lain ada di proses yang sama atau tidak. Pemisahannya seluruhnya di paket `remote`.
- Setiap service punya database sendiri: ledger dan order di PostgreSQL, inventory di Oracle (ADR-015).
- Service saling memanggil lewat `/internal/**` dengan token service berumur 60 detik. Token pengguna, termasuk admin, ditolak.
- Setiap panggilan punya batas waktu 3 detik, circuit breaker, dan tenggat (`X-Deadline`) supaya permintaan yang sudah
  ditinggalkan pemanggilnya tidak ikut dikerjakan. `ServiceClient` tidak pernah mengulang sendiri; itu keputusan saga (ADR-014).
- Gateway (Spring Cloud Gateway) hanya merutekan, memberi batas waktu, dan memutus service yang gagal. Batas bawaan 25
  permintaan bersamaan per service dimatikan, karena service yang ramai ikut dianggap rusak. `/internal/**` tidak
  punya rute. Token tetap diperiksa di setiap service.
- Konfigurasi bersama berupa satu file yang dibaca semua service saat menyala (`spring.config.import`), bukan Config Server.

## Alasan
- VPS tetap memakai satu proses, sedangkan mode terpisah diuji dengan kode yang sama. Tidak ada dua versi yang bisa berbeda.
- Tiga repositori atau tiga jar menambah versi dan rilis yang harus dicocokkan, untuk satu pengembang.
- Config Server menambah satu proses yang harus hidup lebih dulu, tanpa ada kebutuhan mengubah konfigurasi saat berjalan.
- Service discovery tidak dipakai: alamat service sudah disediakan DNS Docker.

## Pindah dari satu proses ke tiga service
1. Hentikan aplikasi lama dan backup databasenya.
2. Nyalakan service `ledger` dengan database lama. Migrasinya sama.
3. Nyalakan `order` dan `inventory` dengan `app.import.url` menunjuk ke database lama. Database barunya diisi sekali, dalam satu
   transaksi, dan jumlah barisnya dicocokkan sebelum service melayani apa pun.

## Konsekuensi
- **Kembali ke satu proses hanya aman sebelum ada tulisan di mode terpisah.** Data order dan stok yang baru tidak ada di
  database lama. Belum ada penyalinan balik.
- Order dan inventory memakai daftar lokasi yang di-cache 30 detik, dan memakai salinan terakhir bila ledger mati. Penempatan petugas
  juga: pencabutan penempatan berlaku paling lambat 30 detik kemudian, atau setelah ledger hidup lagi.
- Kelola stok yang perlu nama barang menjawab `503` selama service order mati.
- Tenggat mengandalkan jam setiap mesin yang kira-kira sama.
- Layar inspeksi outbox admin hanya membaca outbox milik ledger. Dead-letter topic terbaca semuanya, karena Kafka-nya satu.
- Unit rilisnya tetap satu: ketiga service harus memakai versi image yang sama.
