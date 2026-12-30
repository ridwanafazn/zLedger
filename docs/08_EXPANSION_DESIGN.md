# 08. Rancangan Ekspansi Kiosq (F1.0)

- **Status:** F1–F4 selesai di kode, belum dipasang di VPS. F5 dan F6 masih rancangan.
- **Tanggal:** 2026-12-30
- **Cakupan:** rinci untuk F1–F4, garis besar untuk F5–F6 (dirinci sebelum fasenya dimulai).
- **Lampiran:** [skema SQL](design/f1-f3-schema-draft.sql), [skrip uji](design/verify-schema-draft.sh), [ADR 006–012](ADR/). Lampiran dibuat sebelum F4; penghapusan `MERCHANT` di sana masih bernomor V18

## 1. Tujuan

Kiosq tetap aplikasi kios sembako: satu perusahaan, banyak toko (sebagian waralaba), beberapa DC. Yang ditambah
adalah katalog, stok, pesanan, dan supply chain, di atas ledger yang sudah ada.

| Kebutuhan supply chain mobil listrik | Fitur Kiosq yang memakai teknik sama | Fase |
|---|---|---|
| Lot baterai dan recall | Batch produk, pelacakan, penarikan | F4.1, F4.5 |
| Baterai per nomor seri | Tabung LPG dan galon bernomor seri | F4.6 |
| Pengisian lini produksi | Usulan restock toko | F4.3 |
| BOM | Paket sembako, satu tingkat saja | F2.0 |

Penjadwalan produksi dan BOM bertingkat **tidak** tercakup dan tidak boleh diklaim.

## 2. Temuan pada kode sekarang yang mengubah rancangan

| # | Temuan | Akibat | Ditangani |
|---|---|---|---|
| 1 | `CheckoutRequest` tidak memuat barang; total dikirim klien | Server tidak bisa memeriksa harga | F3.0 |
| 2 | `POST /ledger/checkout` membuat akun merchant untuk `merchantId` apa pun | Pelanggan bisa menciptakan akun toko palsu | F1.4 |
| 3 | Kunci `REVERSAL-<id>` dan `existsByReversalOfId` hanya mengizinkan satu refund per pembayaran | Refund per barang tidak mungkin | F3.4 |
| 4 | `findReversals` memakai `Collectors.toMap` tanpa penggabung | Daftar transaksi error begitu ada dua refund untuk satu pembayaran | F3.4 |
| 5 | `awardPoints` melewati seluruh poin bila sudah ada refund | Refund sebagian menghapus semua poin | F3.4 |
| 6 | `OutboxRelay` membaca semua payload sebagai `PointsAwardedEvent` | Event jenis lain tidak bisa dikirim | F1.3 |
| 7 | Relay mengambil event tanpa lock | Dua instance mengirim event yang sama | F1.3 |
| 8 | Consumer mengulang tanpa batas, tanpa DLT | Satu pesan rusak menahan partisi | F1.3 |
| 9 | Kunci idempotency di Redis tidak memuat pemilik | Dua pengguna dengan kunci sama saling menolak | F3.0 |
| 10 | Username dan `owner_id` dompet berbagi satu ruang nama | Username bisa sama dengan kode akun toko yang belum dibuat | F1.4 |

## 3. Arsitektur

### F1–F4: satu aplikasi, modul terpisah

```mermaid
flowchart LR
    U[Browser] --> FE[Next.js di Vercel]
    FE -->|proxy| C[Caddy di VPS]
    C --> APP
    subgraph APP[zledger-engine]
        CAT[catalog] ~~~ ORD[order]
        ORD -->|StockPort| INV[inventory]
        ORD -->|PaymentPort| LED[ledger]
        PRO[procurement F4] -->|StockPort| INV
    end
    APP --> PG[(PostgreSQL)]
    APP --> R[(Redis: cache, token)]
    APP -->|outbox| K[Kafka]
    K --> APP
```

Aturan modul, dijaga ArchUnit:

- Modul lain hanya boleh memanggil **port** (interface), tidak entity atau repository-nya.
- Tidak ada foreign key dan join antar modul. Kolom rujukannya ditandai "ref lunak" di skema.
- Hanya `inventory` yang mengubah stok, dan hanya `ledger` yang mengubah saldo.

### F5: tiga service

```mermaid
flowchart LR
    FE[Next.js] --> GW[Spring Cloud Gateway]
    GW --> O[order + catalog] & I[inventory + procurement] & L[ledger + auth]
    O --> PG1[(PostgreSQL)]
    I --> ORA[(Oracle)]
    L --> PG2[(PostgreSQL)]
    O & I & L <--> K[Kafka]
    K --> ES[(Elasticsearch)]
```

Sudah dibuat. Alasan urutan dan batasnya: [ADR-011](ADR/011-module-boundaries.md) dan [ADR-013](ADR/013-service-split.md).
Ledger dan order memakai satu server PostgreSQL dengan database terpisah. VPS tetap menjalankan mode satu proses.

## 4. Model data F1–F3

```mermaid
erDiagram
    app_users ||--o{ app_user_roles : punya
    app_user_roles ||--o{ user_role_locations : "berlaku di"
    locations ||--o{ user_role_locations : ""
    locations ||..o{ stock_balances : "ref lunak"
    products ||..o{ stock_balances : "ref lunak"
    products ||--o{ product_components : "isi paket"
    stock_balances ||--o{ stock_reservations : ""
    stock_balances ||..o{ stock_movements : "= jumlah"
    orders ||--|{ order_items : ""
    orders ||--|{ order_status_history : ""
    orders ||..|{ stock_reservations : "ref lunak"
    orders |o..o| journal_transactions : "ref lunak"
    orders ||--o{ order_refunds : ""
    order_refunds ||--|{ order_refund_items : ""
    orders |o..o| voucher_redemptions : "ref lunak"
```

| Migrasi | Fase | Isi |
|---|---|---|
| V12 | F1.3 | Outbox: `topic`, `event_key`, `event_version`, `seq` |
| V13 | F1.4 | `locations`, `user_role_locations`, role baru, `read_only` |
| V14 | F2.0 | `products`, `product_components` |
| V15 | F2.1 | `stock_balances`, `stock_movements` |
| V16 | F3.0–F3.2 | `orders`, `order_items`, `order_status_history`, `stock_reservations` |
| V17 | F3.4 | Potongan voucher, `order_refunds`, `order_refund_items` |
| V18 | F4.0–F4.2 | Supplier, pembelian, batch, penerimaan, pengiriman |
| V19 | F4.3–F4.5 | Aturan dan usulan isi ulang, opname, karantina, penarikan |
| V20 | F4.6–F4.7 | Tabung dan galon, perjanjian waralaba |
| Belum bernomor | setelah F1–F4 stabil di VPS | Hapus role `MERCHANT`. Ditunda: versi live sekarang masih memakainya, jadi rollback akan rusak |

`locations` maju dari F2.0 ke F1.4 karena role petugas tidak bisa diikat ke lokasi yang belum ada tabelnya.

Aturan umum: uang `NUMERIC(19,4)` dengan nilai Rupiah bulat; waktu tabel baru `TIMESTAMPTZ`; ID katalog sekarang
(`beras-pandan-5kg`, dan seterusnya) dipakai apa adanya sebagai SKU.

## 5. Role dan akses

Peran menentukan **tindakan**, `user_role_locations` menentukan **tempat**. Rinciannya di [ADR-010](ADR/010-roles-and-locations.md).

| Role | Cakupan | Halaman pertama |
|---|---|---|
| `CUSTOMER` | Datanya sendiri | `/` |
| `STORE_STAFF` | Toko yang ditugaskan | `/toko/pesanan` |
| `DC_STAFF` | DC yang ditugaskan | `/dc/penerimaan` |
| `PROCUREMENT` | Semua lokasi | `/pusat/restock` |
| `FRANCHISE_OWNER` | Toko miliknya, hanya baca | `/waralaba` |
| `ADMIN` | Semua | `/akun` |

## 6. Alur pesanan

```mermaid
stateDiagram-v2
    [*] --> PENDING_PAYMENT: buat pesanan, stok dipesan
    PENDING_PAYMENT --> PAID: bayar
    PENDING_PAYMENT --> EXPIRED: 15 menit
    PENDING_PAYMENT --> CANCELLED: dibatalkan pembeli
    PAID --> PREPARING: toko mulai menyiapkan
    PREPARING --> READY
    READY --> COMPLETED: ambil di toko
    READY --> OUT_FOR_DELIVERY: antar
    OUT_FOR_DELIVERY --> COMPLETED
    PAID --> REFUNDED: semua barang di-refund
    PREPARING --> REFUNDED
    READY --> REFUNDED
    COMPLETED --> REFUNDED
```

Refund sebagian tidak mengubah status. Refund tidak dilayani saat `OUT_FOR_DELIVERY`; tunggu barang diterima.

| Langkah | Isi satu transaksi database |
|---|---|
| **Buat pesanan** | Hitung harga dari katalog, pakai voucher, tambah `reserved`, simpan pesanan dan reservasi `ACTIVE` |
| **Bayar** | Kunci pesanan, pastikan masih `PENDING_PAYMENT` dan belum lewat waktu, reservasi jadi `COMMITTED`, posting jurnal `PAYMENT`, pesanan jadi `PAID`, tulis outbox |
| **Kedaluwarsa** | Kunci pesanan (`SKIP LOCKED`, 500 per putaran, tiap 15 detik), kurangi `reserved`, reservasi `RELEASED`, voucher dikembalikan |
| **Serah terima** | Kurangi `on_hand` dan `reserved`, catat pergerakan `SALE`, reservasi `FULFILLED` |

Stok fisik (`on_hand`) baru berkurang saat barang keluar rak. Dengan begitu hasil opname tidak salah hanya karena ada
pesanan lunas yang belum diambil. Stok yang bisa dijual selalu `on_hand - reserved`.

**Urutan kunci global:** pesanan → voucher → stok (urut `location_id, sku`) → jurnal → akun (UUID menaik).
Semua transaksi baru wajib mengikutinya. Alasannya di [ADR-008](ADR/008-two-step-order-payment.md).

## 7. Uang

Contoh belanja Rp100.000 dengan voucher Rp10.000, dibayar Rp70.000 dan 20.000 poin:

| Akun | Mata uang | Debit | Kredit |
|---|---|---|---|
| Dompet pembeli | IDR | 70.000 | |
| Subsidi `system-promo-<akun toko>` | IDR | 10.000 | |
| Toko | IDR | | 80.000 |
| Dompet pembeli | A_POIN | 20.000 | |
| Toko | A_POIN | | 20.000 |

- **Asumsi yang perlu dikonfirmasi:** diskon voucher ditanggung **kantor pusat**, jadi toko tetap menerima harga penuh dan
  pencairan waralaba tidak berkurang karena promo pusat.
- Akun subsidi dibuat per toko. Satu akun bersama akan dikunci setiap pesanan bervoucher di semua toko.
- Voucher wajib punya `min_spend > discount_amount`, sehingga total pesanan tidak pernah nol.
- Diskon dibagi ke baris pesanan secara proporsional, dibulatkan ke bawah; sisanya ke baris yang masih muat.

Refund per barang dihitung kumulatif agar pembulatan tidak menumpuk: [ADR-009](ADR/009-partial-refund.md).

## 8. API F1.4–F3

Prefix `/api/v1`. Error memakai format sekarang. Daftar memakai `PageResponse`, maksimal 100 per halaman.
"Lokasi" berarti server memeriksa `user_role_locations`; `ADMIN` selalu boleh.

| Endpoint | Role | Batas data | Fase | Halaman |
|---|---|---|---|---|
| `PUT /users/{id}/roles` | ADMIN | – | F1.4 | `/pengguna` |
| `GET /admin/metrics` | ADMIN | – | F1.4 | `/proof` |
| `GET /locations?type=&city=` | Semua yang masuk | Data umum | F1.4 | `/pilih-toko`, `/pengguna` |
| `POST /locations`, `PATCH /locations/{id}` | PROCUREMENT | – | F2.0 | `/pusat/lokasi` |
| `POST /products`, `PATCH /products/{sku}` | PROCUREMENT | – | F2.0 | `/pusat/produk` |
| `GET /products?category=&q=&locationId=` | Semua yang masuk | Produk aktif | F2.2 | `/`, `/pusat/produk` |
| `GET /products/{sku}` | Semua yang masuk | Produk aktif | F2.2 | `/produk/[sku]` |
| `GET /products/{sku}/availability` | Semua yang masuk | Status per toko, bukan angka persis | F2.2 | `/produk/[sku]`, `/pilih-toko` |
| `GET /stock?locationId=` | STORE_STAFF, DC_STAFF, PROCUREMENT, FRANCHISE_OWNER | Lokasi (PROCUREMENT semua) | F2.1 | `/toko/stok` |
| `GET /stock/movements?locationId=&sku=` | Sama | Lokasi (PROCUREMENT semua) | F2.1 | `/toko/stok` |
| `POST /stock/opening` | PROCUREMENT | – | F2.1 (tambahan, supaya toko baru bisa diisi sebelum F4.1) | `/toko/stok` |
| `POST /stock/reconciliation` | ADMIN | – | F2.1 | `/proof` |
| `POST /orders` | CUSTOMER | Pemilik dari token | F3.0 | `/` |
| `GET /orders`, `GET /orders/{id}` | CUSTOMER | Pemilik dari token | F3.3 | `/pesanan`, `/pesanan/[id]` |
| `POST /orders/{id}/pay` | CUSTOMER | Pemilik | F3.2 | `/` , `/pesanan/[id]` |
| `POST /orders/{id}/cancel` | CUSTOMER | Pemilik, belum bayar | F3.2 | `/pesanan/[id]` |
| `GET /store-orders?locationId=&status=` | STORE_STAFF | Lokasi | F3.3 | `/toko/pesanan` |
| `POST /store-orders/{id}/status` | STORE_STAFF | Lokasi | F3.3 | `/toko/pesanan` |
| `POST /orders/{id}/refunds` | CUSTOMER | Pemilik | F3.4 | `/pesanan/[id]` |
| `GET /refunds?status=` | ADMIN | – | F3.4 | `/pengembalian` |
| `POST /refunds/{id}/approve`, `/reject` | ADMIN | – | F3.4 | `/pengembalian` |

Data milik lokasi atau pemilik lain dijawab `404`, supaya keberadaannya tidak bocor. Endpoint `/vouchers` tetap,
ditambah `discountAmount` dan `minSpend` (F3.4, `/voucher`).

```json
POST /orders                      X-Idempotency-Key: 6f1c...
{ "locationId": "…", "fulfillment": "PICKUP", "voucherRedemptionId": null,
  "expectedTotal": 110500,
  "items": [ { "sku": "beras-pandan-5kg", "quantity": 1 }, { "sku": "minyak-goreng-2l", "quantity": 1 } ] }

201 { "id": "…", "orderNumber": "KSQ-…", "status": "PENDING_PAYMENT", "total": 110500, "expiresAt": "…" }
409 PRICE_CHANGED | STOCK_INSUFFICIENT (dengan SKU dan sisa) | IDEMPOTENCY_REJECTED

POST /orders/{id}/pay
{ "idr": 100500, "points": 10000 }
409 ORDER_EXPIRED | 400 BALANCE_INSUFFICIENT
```

`expectedTotal` hanya pembanding: bila berbeda dari hitungan server, pesanan ditolak agar pembeli melihat harga baru dulu.

**Idempotency v2 dijaga PostgreSQL, bukan Redis.** `POST /orders` memakai `UNIQUE (owner_id, idempotency_key)` dan
`request_hash`; `pay` memakai status pesanan dan kunci jurnal `ORDER-PAY-<id>`. Jadi pembayaran tetap aman saat Redis mati.
Awalan `ORDER-` ditambahkan ke `ReservedIdempotencyKeys`.

**Checkout v1** (`POST /ledger/checkout`) tetap berjalan tanpa stok selama transisi, dan sejak F1.4 hanya menerima akun toko
terdaftar. Endpoint ini dihapus setelah kiosk dan uji di `/proof` memakai v2 **dan** 30 hari tanpa panggilan.

## 9. Event

| Topik | Kunci | Dibuat saat | Fase |
|---|---|---|---|
| `loyalty-points-awarded` | `transactionId` | Pembayaran | Sudah ada |
| `order-events` | `orderId` | Dibayar, selesai, di-refund | F3.2 |
| `stock-events` | `locationId:sku` | Pergerakan stok | F4.3 |
| `catalog-events` | `sku` | Produk dibuat atau diubah | F5.5 |
| `<topik>.dlt` | Sama | Gagal setelah 5 percobaan | F1.3 |

- Bentuk setiap event ada di [`docs/events`](events/README.md) dan dijaga test.
- Pengiriman *at-least-once*; semua consumer harus idempotent.
- Relay mengambil event dengan `FOR UPDATE SKIP LOCKED`, dan hanya bila tidak ada event lebih lama yang belum terkirim untuk
  kunci yang sama. `SKIP LOCKED` saja tidak menjaga urutan.
- Pesan di DLT bisa dikirim ulang lewat endpoint admin, dan jumlahnya tampil di `/proof`.

## 10. Performance, keamanan, efisiensi

| Data | Penyimpanan | Masa simpan | Dihapus saat |
|---|---|---|---|
| Detail produk, daftar umum, halaman pertama tiap toko | Redis | 10 menit | Produk berubah, setelah commit |
| Lokasi penugasan pengguna | Redis | 60 detik | Penugasan berubah |
| Stok | **Tidak di-cache** | – | – |

- Redis mati: katalog dibaca dari PostgreSQL. Reservasi selalu membaca PostgreSQL.
- Pencarian F2 memakai PostgreSQL; Elasticsearch masuk di F5.5.
- `/actuator/prometheus` pindah ke port manajemen yang tidak dibuka Caddy. Tab System di `/proof` memakai `GET /admin/metrics`.
- Admin demo diberi `read_only`: semua metode selain `GET` ditolak, kecuali autentikasi. Uji di `/proof` yang menulis data
  dipindah ke sesi pembeli demo. Admin asli memakai password dari environment.
- Batas login gagal: 10 kali per 5 menit per pasangan username dan IP, dijawab `429`. Semua pengguna web datang lewat proxy
  Vercel, jadi batas per IP saja akan memblokir semua orang; mengunci akun juga ditolak karena akun demo bisa dikunci siapa pun.

Target usulan, dikunci setelah pengukuran F1.5: p95 katalog <200 ms, p95 checkout <500 ms, selisih ledger dan stok 0.

## 11. Rilis tanpa merusak yang berjalan

Frontend dan backend berada di repo berbeda, jadi setiap perubahan mengikuti urutan ini:

1. Backend menambah kolom dan endpoint baru; yang lama tetap ada.
2. Frontend pindah ke endpoint baru.
3. Yang lama dihapus pada rilis berikutnya.

Setiap rilis dengan migrasi didahului backup yang sudah pernah diuji restore (F1.1). Rollback berarti menjalankan image
sebelumnya; karena itu migrasi tidak boleh menghapus sesuatu yang masih dipakai image tersebut.

## 12. F4 dan garis besar F5–F6

F4 sudah dibuat. Keputusan batch dan karantinanya di [ADR-012](ADR/012-lots-and-quarantine.md); utang ke supplier tidak dicakup.

| Fase | Tabel | Titik sambung |
|---|---|---|
| F4.0 | `suppliers`, `purchase_orders`, `purchase_order_items` | `locations` tipe DC |
| F4.1 | `goods_receipts`, `stock_lots`, `lot_balances`, `stock_movement_lots` | Tipe `RECEIPT` |
| F4.2 | `stock_transfers`, `stock_transfer_items`, `stock_transfer_lots` | `TRANSFER_OUT`, `TRANSFER_IN` |
| F4.3 | `reorder_rules`, `replenishment_suggestions` | `stock-events` |
| F4.4 | `stock_counts`, `stock_count_items` | `ADJUSTMENT` |
| F4.5 | `recalls`, `quarantined_stock` | `RECALL`, `EXPIRED` |
| F4.6 | `serialized_assets`, `asset_events`, `asset_swaps` | `locations` |
| F4.7 | `franchise_agreements` | `locations.ledger_owner_id`, settlement sekarang |

F5 sudah dibuat: tiga service dan gateway ([ADR-013](ADR/013-service-split.md)), saga pengganti transaksi tunggal
([ADR-014](ADR/014-order-saga.md)), Oracle untuk inventory ([ADR-015](ADR/015-oracle-inventory.md)), dan pencarian
([ADR-016](ADR/016-product-search.md)). Menjalankannya: `deploy/compose.split.yaml`.

## 13. Syarat selesai per fase

| Fase | Bukti |
|---|---|
| F1.1 | Restore ke database kosong berhasil dan rekonsiliasinya seimbang; sisa RAM VPS tercatat |
| F1.2 | Semua test lulus di Spring Boot 4.2.1; payload Redis dan outbox lama masih terbaca |
| F1.3 | Dua relay tidak mengirim ganda; pesan rusak masuk DLT dan pesan sesudahnya tetap diproses |
| F1.4 | Uji akses role × lokasi untuk tiap endpoint; petugas toko A mendapat `404` untuk data toko B |
| F1.5 | Deploy dan rollback lewat pipeline; hasil k6 awal tersimpan |
| F2 | Rekonsiliasi stok 0 selisih pada data 500 toko, 5 DC, 5.000 SKU |
| F3 | 1.000 pembeli untuk 100 barang menghasilkan tepat 100 pesanan lewat API; satu kunci tidak menagih dua kali |
| F4 | Penerimaan kembar tercatat sekali, batch terdekat keluar dulu, batch yang ditarik tidak bisa terjual, rekonsiliasi stok 0 selisih, dan rollback ke F3 aman |
| F5 | 200 pembeli berebut 50 barang lintas service menghasilkan tepat 50 lunas; jawaban yang hilang di tiap langkah berakhir dengan satu tagihan dan stok yang benar; uji yang sama lulus di Oracle |

## 14. Hasil uji rancangan skema

`design/verify-schema-draft.sh` membuat cluster PostgreSQL 16 sementara, menjalankan V1–V11, mengisi data lama, lalu
menerapkan draft. Hasil pada 2026-12-30 (PostgreSQL 16.6, laptop pengembang):

| Uji | Hasil |
|---|---|
| V12–V18 di atas skema dan data lama | Berhasil; `merchant` menjadi pemilik waralaba `toko-001` |
| 1.000 percobaan, 50 koneksi, 100 stok | 100 berhasil, 900 ditolak, tidak ada pesanan tersisa dari yang ditolak |
| Bayar melawan kedaluwarsa, 100 pesanan | Satu pemenang tiap pesanan (48 lunas, 52 kedaluwarsa) |
| 1.500 pesanan dua barang, 30 koneksi, urutan kunci tetap | 0 deadlock; pembanding kecil tanpa urutan mengalami 45 |
| 8 relay outbox, 600 event | Semua terkirim sekali, urutan per kunci terjaga |
| Refund satu per satu, 2.000 pesanan acak | Jumlahnya selalu tepat sama dengan pembayaran |
| Rekonsiliasi stok | 0 selisih |

Uji ini membuktikan aturan di tingkat **database**, memakai fungsi SQL tiruan. Ini bukan bukti performa aplikasi, dan kode Java
serta API-nya tetap harus diuji di fase masing-masing.

## 15. Belum dipastikan

- Sisa RAM VPS, isi database live, dan akses untuk backup (F1.1).
- Penanggung diskon voucher (bagian 7).
- Ongkos kirim belum ada; pengantaran gratis sampai diputuskan lain.
