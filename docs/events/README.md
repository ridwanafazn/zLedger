# Kontrak event

Satu berkas contoh per topik Kafka. `EventContractTest` membaca setiap contoh ke class pengirimnya lalu menulisnya kembali;
hasilnya harus sama persis, jadi perubahan bentuk event tidak bisa lolos tanpa mengubah berkas di sini.

| Topik | Kunci | Dikirim oleh | Dibaca oleh |
|-------|-------|--------------|-------------|
| `loyalty-points-awarded` | id transaksi | ledger | ledger (kredit poin) |
| `stock-events` | `locationId:sku` | inventory | inventory (usulan restock) |
| `order-events` | id pesanan | order | belum ada |
| `catalog-events` | SKU | order | order (indeks pencarian) |

Setiap pesan membawa header `event-type`, `event-version`, dan `traceparent`.

## Aturan perubahan

- Menambah field: versi tetap. Pembaca wajib mengabaikan field yang tidak dikenalnya.
- Mengganti nama, menghapus, atau mengubah arti dan tipe field: versi baru, dengan berkas baru (`*.v2.json`). Pengirim baru
  menyala setelah semua pembaca memahami versi itu.
- Pesan bisa datang lebih dari sekali dan setelah service pengirimnya berganti versi. Pembaca harus idempoten.
