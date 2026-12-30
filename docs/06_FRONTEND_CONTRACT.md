# 06. Frontend Integration Contract

Dokumen ini merangkum apa yang dibutuhkan aplikasi mobile/web untuk berjalan penuh
di atas FinLedger Engine, serta status kesiapannya.

## 1. Alur Autentikasi

```
POST /api/v1/auth/register   → 201 { id, username, email, fullName, roles, enabled }
POST /api/v1/auth/login      → { accessToken, refreshToken, expiresInSeconds, roles }
POST /api/v1/auth/refresh    → { accessToken, refreshToken }  (rotasi, sekali pakai)
POST /api/v1/auth/logout     → 204 (refresh token dicabut)
POST /api/v1/auth/change-password → sama dengan login (403 PASSWORD_CHANGE_REQUIRED saat login = arahkan ke sini)
GET  /api/v1/auth/me         → { id, username, email, fullName, roles, enabled }
```

Aturan untuk frontend:
- Simpan `accessToken` di memori/secure storage, `refreshToken` di secure storage.
- Panggil `/auth/refresh` saat access token mendekati kedaluwarsa (60 menit) atau saat menerima `401`.
- Setiap `POST`/`PATCH` mutasi data wajib mengirim `X-Idempotency-Key` (UUIDv4 baru per aksi user).
  Pengecualian: `auth/register`, `auth/login`, `auth/refresh`, `auth/logout`.
- Registrasi publik tidak bisa memilih role (selalu `CUSTOMER`). Dompet IDR dan A_POIN langsung dibuat dengan saldo awal demo.
- Selain `ADMIN`, user hanya bisa memakai dan melihat dompet dengan `ownerId` = username-nya;
  dompet lain dijawab `403`. Daftar akun dan transaksi otomatis dibatasi ke pemilik.
- Username yang sudah menjadi `ownerId` sebuah akun, atau berawalan `system`, ditolak saat registrasi (`409`).
- Bila admin menonaktifkan akun, access token & refresh token langsung tidak berlaku.
- Teruskan `X-Request-ID` dari response bila melapor bug (membantu tracing log).

## 2. Peta Kebutuhan Layar → Endpoint

| Layar | Endpoint |
|---|---|
| Registrasi | `POST /auth/register` |
| Login | `POST /auth/login` |
| Ganti password | `POST /auth/change-password` |
| Profil | `GET /auth/me` |
| Dashboard saldo | `GET /accounts/{id}/balance`, `GET /accounts?ownerId=` |
| Riwayat mutasi (infinite scroll) | `GET /accounts/{id}/mutations?page=&size=` |
| Daftar transaksi + filter tanggal/jenis | `GET /transactions?referenceType=&accountId=&ownerId=&from=&to=&page=&size=` |
| Detail transaksi | `GET /transactions/{id}` |
| Belanja | `POST /orders`, lalu `POST /orders/{id}/pay` |
| Redeem voucher | `POST /vouchers/{voucherId}/redeem` |
| Ajukan refund (admin) | `POST /transactions/{id}/reverse` |
| Manajemen akun (admin) | `POST /accounts`, `PATCH /accounts/{id}/status` |
| Manajemen user (admin) | `POST /users`, `GET /users`, `PATCH /users/{id}/status`, `POST /users/{id}/password-reset` |
| Settlement merchant (admin) | `GET /settlements/preview`, `POST /settlements`, `POST /settlements/{id}/pay` |
| Rekonsiliasi (admin) | `POST /reconciliation/runs`, `GET /reconciliation/runs/{id}` |
| Bukti bayar | `POST /payment-proofs` (multipart), `POST /payment-proofs/presign`, `GET /payment-proofs/{id}/content` |

## 3. Bentuk Response

**Pagination (seragam):**

```json
{
  "content": [],
  "page": { "number": 0, "size": 20, "totalElements": 0, "totalPages": 0,
            "first": true, "last": true, "numberOfElements": 0 },
  "sort": [{ "field": "createdAt", "direction": "DESC" }]
}
```

**Error (RFC 7807):**

```json
{
  "type": "https://api.finledger.com/errors/insufficient-balance",
  "title": "Insufficient Balance",
  "status": 400,
  "detail": "Balans A_POIN tidak mencukupi...",
  "instance": "/api/v1/ledger/checkout",
  "errorCode": "BALANCE_INSUFFICIENT",
  "errors": null
}
```

## 4. CORS

Origin yang diizinkan diatur dengan `CORS_ALLOWED_ORIGINS`
(default: `http://localhost:3000,http://localhost:5173`). Header yang diekspos:
`X-Request-ID`, `Location`.

## 5. Yang Belum Tersedia (Roadmap)

| Kebutuhan FE | Status |
|---|---|
| Registrasi user mandiri | ✅ (`POST /api/v1/auth/register`, role CUSTOMER) |
| Manajemen user oleh admin | ✅ (`/api/v1/users`, nonaktif = token dicabut) |
| Katalog voucher & redeem | ✅ (`/api/v1/vouchers`) |
| Laporan settlement merchant | ✅ (`/api/v1/settlements`, preview + batch + payout) |
| Rekonsiliasi saldo vs ledger (admin) | ✅ (`/api/v1/reconciliation/runs`, hasil tersimpan sebagai audit) |
| Upload bukti bayar | ✅ (`POST /api/v1/payment-proofs`, multipart + checksum SHA-256) |
| Upload bukti bayar besar | ✅ (`POST /api/v1/payment-proofs/presign` → PUT → `/{id}/complete`) |
| Unduh bukti bayar | ✅ (`GET /api/v1/payment-proofs/{id}/content`, atau `presignedUrl` bila S3) |
| Supplier dan pembelian | ✅ `/pusat/supplier`, `/pusat/po`, `/dc/penerimaan` |
| Pengiriman DC ke toko | ✅ `/dc/pengiriman`, `/toko/penerimaan` |
| Isi ulang otomatis | ✅ `/pusat/restock` |
| Opname | ✅ `/toko/opname`, `/dc/opname` |
| Lacak dan tarik batch | ✅ `/pusat/penarikan` |
| Tabung dan galon | ✅ `/toko/tabung` |
| Pemilik waralaba | ✅ `/waralaba` |
| Notifikasi/websocket status pembayaran | ❌ belum |

## 6. Checklist Integrasi FE

Tanda centang berarti API-nya siap dipakai, bukan berarti layarnya sudah ada di kiosk.

- [x] Login, refresh, logout, profil
- [x] Balance & pencarian akun
- [x] Pagination mutasi
- [x] Filter transaksi (jenis, akun, rentang tanggal)
- [x] Detail transaksi dengan verifikasi `balanced`
- [x] Pesanan, pembayaran & penukaran voucher (idempotent)
- [x] Reversal (admin)
- [x] CORS
- [x] Error contract konsisten + correlation ID
- [x] Registrasi & manajemen user penuh
- [x] Voucher catalog/quota
- [ ] Upload bukti bayar (API siap, belum ada layarnya)
- [x] Refresh token otomatis di kiosk
- [x] Layar registrasi (`/daftar`) dan settlement admin (`/settlement`)
- [x] Layar pengembalian (`/pengembalian`) dan pengguna (`/pengguna`) untuk admin
