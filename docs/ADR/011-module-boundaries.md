# ADR-011: Modul Dulu, Service Kemudian

- **Status:** Diterima; `catalog`, `inventory`, dan `storefront` dijaga ArchUnit sejak F2
- **Tanggal:** 2026-12-30
- **Konteks:** Loker sasaran meminta sistem terdistribusi, Spring Cloud, dan Oracle. Domain pesanan dan stok belum pernah berjalan.

## Keputusan
- F1–F4 tetap satu aplikasi dengan modul `catalog`, `order`, `inventory`, `procurement`, `ledger`.
- F5 memisahkan `inventory + procurement`, lalu `order + catalog`. Ledger dan autentikasi tetap di service asal.
- Antar modul: hanya port, tanpa foreign key dan join.
- Ledger tetap di PostgreSQL karena memakai enum native dan fungsi khususnya. Oracle hanya untuk inventory dan procurement, di fase terakhir F5.
- Tabel baru memakai `VARCHAR + CHECK`, bukan enum native, agar mudah dipindah.

## Alasan
- Batas yang salah murah diperbaiki di dalam satu aplikasi dan mahal setelah menjadi service.
- Transaksi tunggal di F3 menjadi pembanding yang benar untuk saga di F5.

## Yang tetap harus diubah saat pindah ke Oracle
`FOR UPDATE SKIP LOCKED` tersedia, tetapi partial index, `BOOLEAN` di versi lama, tipe `UUID`, regex `~`, dan trigger perlu versi Oracle.

## Konsekuensi
- Tanpa foreign key antar modul, rujukan yang salah tidak ditolak database. Service memeriksanya saat menulis, dan rekonsiliasi memeriksanya berkala.
- Pemisahannya sendiri dijelaskan di [ADR-013](013-service-split.md) sampai [ADR-015](015-oracle-inventory.md).
- MongoDB, Kubernetes, dan Eureka tidak dipakai: belum ada masalah yang diselesaikannya.
