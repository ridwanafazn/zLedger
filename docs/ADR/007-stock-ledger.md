# ADR-007: Stok sebagai Ledger dengan Saldo Terkunci

- **Status:** Diterima (F2.1); bagian reservasi berlaku mulai F3.1
- **Tanggal:** 2026-12-30
- **Konteks:** Stok diubah penjualan, penerimaan, transfer, opname, dan penarikan. Selisihnya harus bisa dilacak dan tidak boleh minus.

## Keputusan
- `stock_movements` hanya boleh ditambah, dijaga trigger. Kunci unik per baris dokumen sumber membuat pencatatan ulang ditolak.
- `stock_balances` menyimpan `on_hand` dan `reserved` per lokasi dan SKU, diubah dalam transaksi yang sama.
- Reservasi memakai satu `UPDATE ... WHERE on_hand - reserved >= :qty`. Nol baris berarti stok kurang.
- `CHECK (reserved >= 0 AND on_hand >= reserved)` menjadi penjaga terakhir.
- Reservasi bukan pergerakan, karena barangnya belum pindah.

## Alternatif yang ditolak
- **Menghitung stok dari pergerakan setiap kali:** makin lambat seiring riwayat dan tetap butuh kunci.
- **Reservasi di Redis:** cepat, tetapi stok dan pesanan bisa berbeda saat salah satunya gagal.
- **Optimistic lock dengan retry:** banyak retry saat rebutan, alasan yang sama dengan ADR-001.

## Konsekuensi
- Barang yang sangat laris di satu toko menjadi satu baris yang diperebutkan. Dampaknya diukur di F3.5.
- `lot_id` disiapkan sejak awal, tetapi F4.1 memakai `stock_movement_lots` karena satu pergerakan bisa memuat beberapa batch ([ADR-012](012-lots-and-quarantine.md)). Reservasi tetap per SKU; batch dipilih saat barang keluar.
