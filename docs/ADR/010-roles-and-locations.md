# ADR-010: Role Terikat Lokasi

- **Status:** Diterima (F1.4)
- **Tanggal:** 2026-12-30
- **Konteks:** Hak `MERCHANT` sekarang hampir sama dengan `CUSTOMER`. Petugas toko dan gudang harus dibatasi ke tempatnya.

## Keputusan
- Role: `CUSTOMER`, `STORE_STAFF`, `DC_STAFF`, `PROCUREMENT`, `FRANCHISE_OWNER`, `ADMIN`.
- Lokasi diikat ke **pengguna + role** (`user_role_locations`). Seseorang bisa memiliki toko A dan bekerja di toko B tanpa haknya tercampur.
- Lokasi **tidak** disimpan di JWT. Server membacanya per request dengan cache 60 detik yang dihapus saat penugasan berubah. Perubahan role mencabut token memakai mekanisme yang ada.
- Pemeriksaan lokasi berada di satu komponen, `LocationAccess`, seperti `WalletAccess`.
- Kecocokan role dan tipe lokasi (`DC_STAFF` hanya ke DC) diperiksa di service.

## Akun toko
- Toko pertama memakai `ledger_owner_id = 'merch-001'`, sehingga riwayat ledger tidak berubah.
- Toko baru memakai `store-<kode>`. Akun IDR dan A_POIN dibuat bersama tokonya, bukan saat checkout pertama.
- Username berawalan `store-` ditolak, seperti `system`.

## Migrasi `MERCHANT`
1. V13 menambah role baru dan memberi `FRANCHISE_OWNER` ke pemilik `MERCHANT`; `MERCHANT` tetap ada.
2. Aplikasi memakai role baru.
3. Migrasi berikutnya menghapus `MERCHANT` setelah F1–F4 stabil di VPS (nomor V18–V20 sudah dipakai F4).

`FRANCHISE_OWNER` tidak bisa berbelanja. Akun demo `merchant` yang masih perlu belanja diberi juga role `CUSTOMER`.
