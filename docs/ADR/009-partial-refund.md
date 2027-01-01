# ADR-009: Refund per Barang

- **Status:** Diterima, diterapkan di F3.4
- **Tanggal:** 2026-12-30
- **Konteks:** Kode sekarang hanya mengenal satu refund penuh per pembayaran: kunci `REVERSAL-<id>`, `existsByReversalOfId`, dan `findReversals`.

## Keputusan
- Setiap refund punya baris `order_refunds` dan jurnal `REFUND` sendiri dengan kunci `ORDER-REFUND-<refundId>`; `reversal_of_id` tetap menunjuk pembayaran.
- Semua nilai dihitung **kumulatif**, lalu dikurangi yang sudah dikembalikan:

| Nilai | Rumus kumulatif |
|---|---|
| Subsidi per baris | `floor(line_discount × qty_refund / qty)` |
| Hak pembeli `C` | `Σ(harga × qty_refund) − subsidi` |
| Poin kembali | `floor(paid_points × C / total)` |
| IDR kembali | `C − poin kembali` |
| Poin hadiah ditarik | `floor(paid_idr / 1000) − floor((paid_idr − IDR kembali) / 1000)` |

- Toko didebit sebesar nilai kotor barang: bagian pembeli ditambah subsidi yang kembali ke pusat.
- Sebelum serah terima, refund melepas reservasi. Sesudahnya, barang kembali ke stok (`RETURN`) hanya bila `restock = true`.

## Perubahan pada kode sekarang
- `reverseTransaction` menolak pembayaran yang terikat pesanan dan mengarahkan ke refund pesanan.
- `findReversals` mengelompokkan ke daftar. `reversedById` hanya diisi bila pengembalian penuh; ditambah `refundedAmount`.
- `awardPoints` menghitung dari IDR setelah refund, bukan melewati seluruh poin.
- Jurnal penarikan poin memakai kunci `ORDER-REVOKE-<refundId>`.
- Query settlement sudah menjumlahkan semua `REFUND` yang menunjuk `PAYMENT`, jadi tidak berubah. Tambahkan test dengan dua refund.

## Batasan yang diputuskan saat penerapan
- Poin hadiah yang ditarik dihitung dari jurnal yang benar-benar ada, jadi refund yang mendahului hadiahnya tetap tepat.
- Satu pengajuan terbuka per pesanan. Pengajuan datang dari pembeli; admin menyetujui atau menolak.
- Voucher tidak kembali setelah pesanan dibayar. Ia kembali hanya bila pesanan batal atau kedaluwarsa.

## Konsekuensi
- Refund setelah pencairan bisa membuat saldo toko kurang untuk batch berikutnya. Aturan settlement sekarang tetap berlaku: batalkan dan hitung ulang.
