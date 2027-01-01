# ADR-008: Pesanan Dua Langkah dan Urutan Kunci

- **Status:** Diterima, diterapkan di F3.2
- **Tanggal:** 2026-12-30
- **Konteks:** Stok harus tertahan selama pembeli membayar dan lepas bila tidak jadi. Pembayaran, stok, dan pesanan harus selalu cocok.

## Keputusan
1. `POST /orders` memesan stok 15 menit. `POST /orders/{id}/pay` mendebit dompet dan mengunci reservasi dalam satu transaksi.
2. Bayar, batal, dan kedaluwarsa mengunci baris pesanan lebih dulu, lalu memeriksa status. Yang mendapat kunci pertama menang.
3. Urutan kunci semua transaksi: **pesanan → voucher → stok (`location_id, sku`) → jurnal → akun (UUID menaik)**.
4. Stok fisik berkurang saat serah terima, bukan saat bayar.

## Alasan
- Satu langkah membuat reservasi yang kedaluwarsa tidak punya arti.
- Urutan kunci sekarang (akun menurut UUID, ADR-001) dipertahankan sebagai bagian terakhir.
- Dalam uji skema, pesanan dua barang tanpa urutan tetap mengalami deadlock; dengan urutan tetap tidak ada.

## Batasan yang diputuskan saat penerapan
- Paling banyak 5 pesanan belum dibayar per pembeli, supaya satu akun tidak bisa menahan stok seluruh toko.
- Pesanan hanya dari toko, bukan pusat distribusi, dan hanya oleh `CUSTOMER`: dompet dan pesanan punya pemilik yang sama.

## Konsekuensi
- Kiosk memanggil dua endpoint, tetapi pembeli tetap menekan satu tombol bayar.
- Pembayaran yang datang setelah `expires_at` ditolak walau job kedaluwarsa belum berjalan.
- Satu transaksi hanya mungkin selama semua modul satu database. Penggantinya di F5.3 adalah saga.
