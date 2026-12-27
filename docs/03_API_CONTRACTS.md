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
  quota runs out; use `activeOnly=true` for the ones that can be redeemed now. Redeeming only takes the points:
  a voucher cannot be used as a tender or discount at checkout.
- `POST /auth/register`, `POST /auth/login`, `POST /auth/refresh`, `POST /auth/logout`, `POST /auth/change-password`, `GET /auth/me`.
- `POST /users`, `GET /users`, `GET /users/{id}`, `PATCH /users/{id}/status`,
  `POST /users/{id}/password-reset` (ADMIN).
  Registrasi publik selalu membuat role CUSTOMER beserta dompet IDR dan A_POIN; role lain hanya lewat endpoint admin.
  User buatan admin juga mendapat dompet, kecuali role ADMIN. Username yang sudah memiliki dompet atau berawalan
  `system` ditolak `409`, baik saat registrasi maupun lewat endpoint admin.
  Menonaktifkan user mencabut refresh token dan access token aktifnya. Token lama tetap mati setelah akun diaktifkan lagi.
- `POST /users/{id}/password-reset` → `{ username, temporaryPassword }`. Password itu dibuat server, hanya dikirim
  sekali, dan semua sesi user dicabut. Tidak idempoten: setiap panggilan membuat password sementara baru, karena
  menyimpan jawabannya berarti menyimpan password. Akun sendiri ditolak `400`.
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
- Inspeksi (ADMIN, read-only): `GET /admin/outbox`, `GET /admin/outbox/summary`, `GET /admin/idempotency?key=`.
- Observability: `GET /actuator/health`, `/actuator/metrics`, `/actuator/prometheus`.
- CORS: origin frontend diatur via `app.cors.allowed-origins`.

Ownership: users without the `ADMIN` role can only use or read wallets whose `ownerId` equals
their username (`403` otherwise). Account and transaction lists are limited to the same owner.

## 1b. Aturan Idempotency per Endpoint

`X-Idempotency-Key` wajib pada semua mutasi data, **kecuali** endpoint auth
(`register`, `login`, `refresh`, `logout`) karena endpoint tersebut sudah
idempoten secara alami (registrasi duplikat → `409`, rotasi token sekali pakai).

## 2. The Idempotency Promise
Mobile devs MUST include the `X-Idempotency-Key` header on all `POST` and `PATCH` requests. 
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