-- V11__add_must_change_password.sql
-- Password sementara dari admin hanya bisa dipakai untuk membuat password baru.

ALTER TABLE app_users
    ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN app_users.must_change_password IS 'TRUE setelah reset oleh admin, sampai pemilik akun membuat password sendiri';
