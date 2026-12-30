# ADR-014: Saga Pesanan

- **Status:** Diterima (F5.3), menggantikan transaksi tunggal di ADR-008
- **Tanggal:** 2026-12-30
- **Konteks:** Pesanan, stok, dan uang tidak lagi satu database. Panggilan antar service punya hasil ketiga selain berhasil dan
  gagal: tidak diketahui.

## Keputusan
- Saga dikendalikan service order. Setiap pekerjaan dicatat di `order_sagas` sebelum panggilan pertama.
- Setiap langkah idempoten di pihak yang dipanggil: jurnal berkunci `ORDER-PAY-<id>`, reservasi per pesanan, dan
  `stock_operations` untuk pergerakan stok.
- Tiga hasil, tiga perlakuan:

| Hasil langkah | Perlakuan |
|---|---|
| Berhasil | Lanjut |
| Ditolak (saldo atau stok kurang) | Batalkan langkah sebelumnya saat itu juga, sampaikan alasannya ke pembeli |
| Tidak diketahui (batas waktu, jawaban hilang) | Saga tetap `RUNNING`; dilanjutkan di latar sampai jelas |

- Selama saga berjalan, pesanan tidak bisa diubah pihak lain, dan API menjawab `processing: true`.
- Mode satu proses memakai saga yang sama.

| Pekerjaan | Langkah | Bila ditolak |
|---|---|---|
| Pesan | klaim voucher, tahan stok, simpan pesanan | lepas voucher dan stok, hapus pesanan |
| Bayar | kunci reservasi, debit di ledger, tandai lunas | buka kunci reservasi |
| Batal, kedaluwarsa | tandai batal, lepas voucher dan stok | diulang sampai berhasil |
| Serahkan | keluarkan stok, ubah status | tidak ada yang perlu dikembalikan |
| Pengembalian | kembalikan uang, lalu stok, tandai selesai | tidak ada yang perlu dikembalikan |

## Alasan
- Menebak hasil yang tidak diketahui berarti uang terpotong tanpa pesanan, atau barang keluar tanpa uang.
- Orkestrasi lebih mudah dilacak daripada saling bereaksi lewat event: satu baris menunjukkan pekerjaan apa yang tertahan dan sebabnya.
- Dua jalur (transaksi untuk satu proses, saga untuk terpisah) berarti salah satunya jarang teruji.

## Konsekuensi
- Pembayaran memakai tiga transaksi pendek, bukan satu. Pembeli bisa melihat "sedang diproses" beberapa detik saat ada gangguan.
- Jeda percobaan ulang (mulai 10 detik) harus lebih panjang dari batas waktu panggilan ditambah batas transaksi penerimanya
  (3 + 5 detik). Tanpa itu, pelepasan stok bisa mendahului penahanan yang masih berjalan.
- Saga yang tidak kunjung selesai terlihat dari metrik `finledger.saga.*` dan dari `last_error` di tabelnya.
- Rollback ke F4 hanya aman bila tidak ada saga `RUNNING`, karena F4 tidak mengenalnya (lihat `deploy/README.md`).
