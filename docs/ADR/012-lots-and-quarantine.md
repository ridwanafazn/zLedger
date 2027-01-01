# ADR-012: Batch, FEFO, dan Karantina

- **Status:** Diterima, diterapkan di F4.1–F4.5
- **Tanggal:** 2026-12-30
- **Konteks:** Barang kedaluwarsa dan batch yang ditarik tidak boleh terjual. Stok lama tidak punya kode batch, dan versi
  aplikasi sebelum F4 harus tetap bisa dijalankan di atas skema baru.

## Keputusan
1. `stock_balances` tetap sumber kebenaran. `lot_balances` hanya merinci bagian yang batch-nya diketahui; sisanya "tanpa batch".
2. Reservasi tetap per SKU. Batch dipilih saat barang keluar, yang paling dekat kedaluwarsa lebih dulu (FEFO).
3. Satu pergerakan bisa mengambil dari beberapa batch, jadi rinciannya di `stock_movement_lots`, bukan `stock_movements.lot_id`.
4. Barang yang ditarik atau kedaluwarsa **dikeluarkan dari `on_hand`** ke `quarantined_stock`. Petugas lalu menyatakan sudah mengambilnya dari rak.
5. Barang di jalan tidak dihitung di lokasi mana pun; jumlahnya ada di `stock_transfer_lots` sampai toko menerima.

## Alasan
- Mengunci batch saat memesan membuat penarikan membatalkan pesanan yang sebenarnya bisa diisi dari batch lain.
- Kolom "dikarantina" di saldo hanya berguna bila semua versi aplikasi membacanya. Dengan mengurangi `on_hand`, versi lama pun
  tidak bisa menjualnya.

## Konsekuensi
- Bila stok yang tersisa kurang dari yang sudah dipesan, pesanan itu tidak bisa diserahkan dan harus dikembalikan uangnya.
- Penarikan tidak bisa dibatalkan. Batch yang datang setelah ditarik langsung masuk karantina.
- Setelah rollback ke versi sebelum F4, penjualan tidak mengurangi batch. Setelah F4 dipasang lagi, rincian batch yang
  melebihi stok disesuaikan saat barang itu bergerak berikutnya. Sampai saat itu rekonsiliasi menunjukkannya sebagai selisih batch;
  total stok tetap benar.
- Batch yang dibawa pembeli hanya diketahui untuk penjualan sejak F4.
