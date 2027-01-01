# 03. Mobile-Optimized API Contracts

All endpoints are prefixed with `/api/v1`.

## 1. Core Endpoints
- `POST /ledger/accounts`: Create a new ledger wallet.
- `GET /ledger/accounts/{id}`: Account detail.
- `GET /ledger/accounts/{id}/balance`: Fetch current wallet balance.
- `PATCH /ledger/accounts/{id}/status`: Change account status (ACTIVE/SUSPENDED/CLOSED).
- `GET /ledger/accounts`: Search with filters + pagination.
- `POST /ledger/checkout`: Process a multi-tender transaction. `pointsEarned` in the response is credited
  asynchronously, a few seconds later.
- `POST /ledger/redeem`: Legacy points redemption (ADMIN, query params). It does not check the voucher or
  its quota; customers use `POST /vouchers/{id}/redeem` instead.
- `GET /ledger/transactions`: Paginated journal list (filters: `referenceType`, `accountId`, `from`, `to`,
  and `ownerId` for ADMIN). Each item has `ownerId` (whose wallet it is about: the customer, or
  the store for a payout), `payerId` (owner of the debited account) and `reversedById` (the refund journal,
  `null` while the transaction stands).
- `GET /ledger/transactions/{transactionId}`: Transaction detail with debit/credit entries, `ownerId` and `reversedById`.
- `POST /ledger/transactions/{transactionId}/reverse`: Reversal/refund via compensating journal (ADMIN).
  Refunding a payment also revokes its points (`pointsRevoked`).
- `GET /ledger/accounts/{accountId}/mutations`: Per-account audit history (paginated).
- `POST /vouchers`, `GET /vouchers`, `GET /vouchers/{id}`, `PATCH /vouchers/{id}/status`, `POST /vouchers/{id}/redeem`.
  A new voucher is a `DRAFT` until an admin sets it `ACTIVE`. The status stays `ACTIVE` after the period or the
  quota runs out; use `activeOnly=true` for the ones that can be redeemed now. Redeeming only takes the points.
  A voucher with a `discountAmount` can then be used on one order of at least `minSpend`; `GET /vouchers/mine` lists the caller's
  redemptions with `usable`. A voucher without a discount is shown at the till.
- `POST /auth/register`, `POST /auth/login`, `POST /auth/refresh`, `POST /auth/logout`, `POST /auth/change-password`, `GET /auth/me`.
- `PUT /users/{id}/roles` (ADMIN) `{ roles, locations }` mengganti seluruh role. `locations` memetakan role ke id lokasi:
  wajib untuk `STORE_STAFF` (toko), `DC_STAFF` (pusat distribusi) dan `FRANCHISE_OWNER` (toko waralaba); lokasi yang tidak
  cocok ditolak `400`. `MERCHANT` tidak bisa diberikan lagi. Token lama user itu dicabut.
- `GET /locations?type=&city=`: semua lokasi aktif. `GET /locations/search?q=&type=&status=&page=&size=` mencari di nama,
  kode, dan kota, per halaman; `GET /locations/{id}`. `merchantId` di jawabannya dipakai sebagai penerima saat checkout.
- `POST /locations`, `PATCH /locations/{id}` (PROCUREMENT, ADMIN). Akun penerima toko (`store-<kode>`) dibuat server. `PATCH`
  wajib membawa `version`; versi basi dijawab `409`. Toko `INACTIVE` tidak menerima pembayaran.
- `GET /products?category=&q=&status=&locationId=&page=&size=`: dengan `locationId` hanya barang yang dijual toko itu, dengan
  `availability` `AVAILABLE`, `LOW` (1–10), atau `OUT`. Paket tampil bila semua isinya dijual di sana dan mengikuti stok isinya.
  `status` selain `ACTIVE` khusus PROCUREMENT dan ADMIN.
- `GET /products/{sku}?locationId=` dan `GET /products/{sku}/availability?q=` (status per toko, bukan jumlah).
- `POST /products`, `PATCH /products/{sku}` (PROCUREMENT, ADMIN). Harga rupiah bulat. Isi paket tetap setelah dibuat; barang
  yang masih menjadi isi paket aktif tidak bisa dihentikan (`409`).
- `GET /stock?locationId=&q=&low=`, `GET /stock/movements?locationId=&sku=`: petugas dan pemilik waralaba hanya untuk lokasi
  penugasannya (lokasi lain `404`); PROCUREMENT dan ADMIN semua lokasi.
- `POST /stock/opening` (PROCUREMENT, ADMIN) `{ locationId, items: [{ sku, quantity }] }`: stok awal, sekali per barang per
  lokasi. Isian yang sama aman dikirim ulang; jumlah berbeda `409`.
- `POST /stock/reconciliation` (ADMIN): mencocokkan stok dengan jumlah pergerakannya. Tidak mengubah data; `409` bila masih berjalan.
- `POST /orders` (CUSTOMER) `{ locationId, fulfillment: PICKUP|DELIVERY, deliveryAddress?, voucherRedemptionId?, expectedTotal,
  items: [{ sku, quantity }] }`: server menghitung harga, stok ditahan 15 menit. `409` `PRICE_CHANGED` bila `expectedTotal`
  berbeda, `409` `STOCK_INSUFFICIENT` dengan sisanya. Hanya toko aktif, paling banyak 5 pesanan belum dibayar per pembeli.
- `POST /orders/{id}/pay` `{ idr, points }`: jumlahnya harus tepat sama dengan total. Dikirim ulang, jawabannya sama dan
  tidak menagih lagi. Lewat batas waktu: `409` `ORDER_EXPIRED`. `POST /orders/{id}/cancel` hanya sebelum dibayar.
- `GET /orders?status=`, `GET /orders/{id}`: pembeli hanya melihat miliknya (`404` untuk yang lain), ADMIN semuanya.
- `GET /store-orders?locationId=&status=`, `POST /store-orders/{id}/status` (STORE_STAFF toko itu, ADMIN): maju satu langkah
  setiap kali. Stok fisik berkurang saat barang diserahkan, bukan saat dibayar.
- `POST /orders/{id}/refunds` (pembeli) `{ reason, items: [{ sku, quantity }] }`, satu pengajuan terbuka per pesanan.
  `GET /refunds?status=`, `POST /refunds/{id}/approve` `{ note?, restock: [sku] }`, `POST /refunds/{id}/reject` (ADMIN).
- Supplier (PROCUREMENT, ADMIN): `GET|POST /suppliers`, `PUT /suppliers/{id}`.
- Pembelian: `GET|POST /purchase-orders`, `GET|PUT /purchase-orders/{id}`, `POST /purchase-orders/{id}/place|cancel|close`
  (PROCUREMENT, ADMIN). DC_STAFF hanya melihat pesanan ke DC-nya, **tanpa harga beli**. `POST /purchase-orders/{id}/receipts`
  (DC_STAFF, ADMIN) `{ deliveryNote, lines: [{ sku, lotCode, expiresOn, accepted, rejected, rejectReason }] }` boleh bertahap,
  tidak boleh melebihi yang dipesan.
- Pengiriman DC ke toko: `GET|POST /stock-transfers`, `GET /stock-transfers/{id}`, `POST .../cancel` (PROCUREMENT, ADMIN),
  `POST .../dispatch` `{ items: [{ sku, quantity }] }` (DC_STAFF asal, ADMIN) memilih batch yang paling dekat kedaluwarsa, dan
  `POST .../receive` `{ loads: [{ lineNo, received }] }` (STORE_STAFF tujuan, ADMIN). Yang kurang tercatat sebagai selisih.
- Isi ulang (PROCUREMENT, ADMIN): `GET|PUT|DELETE /replenishment/rules`, `GET /replenishment/suggestions`,
  `POST /replenishment/suggestions/{id}/accept|dismiss`. Usulan dibuat dari `stock-events`; menerimanya membuat pengiriman
  atau draf pembelian, tepat satu kali.
- Batch: `GET /stock/lots`, `GET /stock/quarantine` (peran yang sama dengan `/stock`), `POST /stock/quarantine/removed`
  (STORE_STAFF, DC_STAFF, ADMIN; `409` bila jumlahnya sudah berubah), `GET /lots?q=`, `GET /lots/{id}/trace`, `GET|POST /recalls`
  (PROCUREMENT, ADMIN). Penarikan tidak bisa dibatalkan.
- Opname: `GET|POST /stock-counts`, `GET /stock-counts/{id}`, `POST .../items|submit|cancel` (STORE_STAFF, DC_STAFF, ADMIN),
  `POST .../approve|reject` (PROCUREMENT, ADMIN). Penghitung tidak bisa menyetujui hitungannya sendiri, dan tidak melihat
  angka sistem sebelum dikirim.
- Tabung dan galon: `GET|POST /assets`, `GET /assets/summary`, `GET /assets/{serial}`, `POST /assets/swaps|returns`
  (STORE_STAFF), `/refills|moves` (STORE_STAFF, DC_STAFF), `/retirements` (PROCUREMENT); ADMIN semuanya.
- Waralaba: `GET /franchise/stores/{id}`, `GET /franchise/stores/{id}/settlements` (pemilik toko itu, ADMIN),
  `POST /franchise/agreements` (ADMIN) `{ locationId, royaltyPercent, startsOn, note }`. Persentase settlement toko yang punya
  perjanjian mengikuti perjanjian itu; satu settlement tidak boleh melewati dua perjanjian.
- Pesanan memuat `processing`. `true` berarti perubahan terakhirnya belum pasti, misalnya ledger belum menjawab pembayaran.
  Jangan tawarkan bayar atau batal; baca ulang pesanannya, atau kirim `pay` yang sama lagi. Tidak akan ditagih dua kali.
- `503` `SERVICE_UNAVAILABLE`: sebagian layanan mati. Pada `POST /orders` pesanannya tidak dibuat; kirim ulang dengan kunci yang sama.
- `POST /admin/search/rebuild` (ADMIN) → `{ products }`. Hanya ada bila Elasticsearch dipasang.
- `POST /ledger/checkout` (v1, tanpa daftar barang) tetap ada untuk uji di `/proof` dan **tidak mengurangi stok**.
  `POST /ledger/transactions/{id}/reverse` menolak pembayaran pesanan; pakai pengembalian pesanan.
- `POST /users`, `GET /users`, `GET /users/{id}`, `PATCH /users/{id}/status`,
  `POST /users/{id}/password-reset` (ADMIN).
  Registrasi publik selalu membuat role CUSTOMER beserta dompet IDR dan A_POIN; role lain hanya lewat endpoint admin.
  User buatan admin mendapat dompet hanya bila rolenya bisa berbelanja. Username yang sudah memiliki dompet atau berawalan
  `system` ditolak `409`, baik saat registrasi maupun lewat endpoint admin.
  Menonaktifkan user mencabut refresh token dan access token aktifnya. Token lama tetap mati setelah akun diaktifkan lagi.
- `POST /users/{id}/password-reset` → `{ username, temporaryPassword }`. Password itu dibuat server, hanya dikirim
  sekali, dan semua sesi user dicabut. Tidak idempoten: setiap panggilan membuat password sementara baru, karena
  menyimpan jawabannya berarti menyimpan password. Akun sendiri ditolak `400`.
- 10 password salah dalam 5 menit untuk username dan IP yang sama → `429` `TOO_MANY_ATTEMPTS` dengan `Retry-After`.
- Akun read-only (admin demo di server publik) menerima `403` `READ_ONLY_ACCOUNT` untuk semua perubahan, kecuali
  rekonsiliasi dan uji konkurensi. Login dan `/auth/me` memuat `readOnly`.
- Checkout menolak `merchantId` yang bukan akun toko aktif dengan `400`.
- Login dengan password sementara yang benar → `403` `PASSWORD_CHANGE_REQUIRED` tanpa token.
- `POST /auth/change-password` `{ username, currentPassword, newPassword }` → sesi baru, bentuknya sama dengan login.
  Publik karena memeriksa password sekarang sendiri: salah atau akun nonaktif `401`, password baru sama dengan yang
  lama `400`. Semua sesi lama dicabut.
- Settlement (ADMIN): `GET /settlements/preview`, `POST /settlements`,
  `GET /settlements`, `GET /settlements/{id}`, `POST /settlements/{id}/pay`,
  `POST /settlements/{id}/cancel`. `periodEnd` harus sudah lewat minimal 60 detik, selain itu `400`.
  Refund setelah `periodEnd` membuat `pay` menjawab `400` `BALANCE_INSUFFICIENT`: batalkan batch itu, lalu buat
  batch baru yang periodenya mencakup refund tersebut.
- Rekonsiliasi (ADMIN): `POST /reconciliation/runs`, `GET /reconciliation/runs`,
  `GET /reconciliation/runs/{id}`.
- Bukti bayar: `POST /payment-proofs` (multipart, CUSTOMER/MERCHANT/ADMIN),
  `POST /payment-proofs/presign` (URL PUT untuk file besar),
  `POST /payment-proofs/{id}/complete` (verifikasi objek),
  `GET /payment-proofs?transactionId=`, `GET /payment-proofs/{id}`,
  `GET /payment-proofs/{id}/content` (streaming), `DELETE /payment-proofs/{id}` (ADMIN),
  `POST /payment-proofs/retention/run` (ADMIN).
- Inspeksi (ADMIN, read-only): `GET /admin/outbox`, `GET /admin/outbox/summary`, `GET /admin/idempotency?key=`,
  `GET /admin/metrics`, `GET /admin/dead-letters` (`503` bila Kafka mati).
- Operasi (ADMIN): `POST /admin/dead-letters/replay?topic=` mengirim ulang pesan yang gagal ke topik asalnya;
  `POST /admin/proofs/voucher-race` menjalankan 20 penukaran bersamaan untuk voucher berkuota 5, `409` bila sedang berjalan.
- Observability: `/actuator/health` dan `/actuator/prometheus` di port 8081 (`MANAGEMENT_PORT`), bukan port API.
- CORS: origin frontend diatur via `app.cors.allowed-origins`.

Ownership: users without the `ADMIN` role can only use or read wallets whose `ownerId` equals
their username (`403` otherwise). Account and transaction lists are limited to the same owner.

## 1b. Aturan Idempotency per Endpoint

`X-Idempotency-Key` wajib pada permintaan yang memindahkan nilai atau membuat dompet: checkout, penukaran poin dan voucher,
refund, buat dan bayar settlement, buat dan ubah status akun, serta `POST /users`. Sejak F4 juga wajib untuk membuat
pembelian, menerima barang dari supplier, membuat pengiriman, dan menukar tabung: key yang sama dengan isi berbeda dijawab `409`.
Perubahan F4 lainnya dijaga status dokumennya.

Mutasi lain tidak memakainya karena aman diulang dengan cara lain. Yang ditambahkan di F2:

| Endpoint | Penjaga saat dikirim ulang |
|---|---|
| `POST /products`, `POST /locations` | SKU dan kode unik; kiriman kedua dijawab `409` |
| `PATCH /products/{sku}`, `PATCH /locations/{id}` | `version`; versi basi dijawab `409` |
| `POST /stock/opening` | Kunci unik per dokumen, lokasi, dan SKU; isian yang sama tidak mengubah stok lagi |
| `POST /stock/reconciliation` | Hanya membaca |

## 2. The Idempotency Promise
Mobile devs MUST include the `X-Idempotency-Key` header on the requests listed in section 1b.
If a network timeout occurs, the mobile app can safely resend the exact same request with the same key. The backend will intercept it via Redis AOP and return the cached success response without double-charging the user's account.

- Selama permintaan pertama masih berjalan, permintaan dengan key yang sama dijawab `409` `IDEMPOTENCY_REJECTED`. Kirim ulang sebentar lagi dengan key yang sama.
- `POST /ledger/checkout` tetap aman bila Redis kehilangan datanya: jurnal diperiksa lebih dulu, dan pembayaran yang sudah tercatat dijawab dengan `transactionId` aslinya serta saldo terkini.
- Tanpa respons tersimpan, penukaran voucher, pembuatan akun, refund, dan settlement tidak menggandakan data karena dijaga status, kunci baris, atau kunci unik di database. Jawabannya error `4xx`, bukan respons aslinya.
- `PATCH /ledger/accounts/{id}/status` tidak menyimpan key di database. Tanpa Redis, permintaan yang sama dinilai ulang terhadap status akun saat itu.

## 3. Standardized Error Handling (RFC 7807)
Never parse random error strings again. Every error returns a consistent JSON:
```json
{
  "type": "https://api.finledger.com/errors/insufficient-balance",
  "title": "Insufficient Balance",
  "status": 400,
  "detail": "Account A-Poin balance is 500, but transaction requires 1000.",
  "instance": "/api/v1/ledger/checkout",
  "errorCode": "BALANCE_INSUFFICIENT"
}