-- F1.4 Lokasi, role baru, dan ikatan role ke lokasi (ADR-010).
CREATE TABLE locations (
    id              UUID         NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    code            VARCHAR(32)  NOT NULL,
    type            VARCHAR(16)  NOT NULL,
    name            VARCHAR(128) NOT NULL,
    city            VARCHAR(64)  NOT NULL,
    address         VARCHAR(255),
    ownership       VARCHAR(16)  NOT NULL DEFAULT 'OWNED',
    ledger_owner_id VARCHAR(64),
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    version         BIGINT       NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uk_locations_code UNIQUE (code),
    CONSTRAINT uk_locations_ledger_owner UNIQUE (ledger_owner_id),
    CONSTRAINT ck_locations_code CHECK (code ~ '^[a-z0-9-]{3,32}$'),
    CONSTRAINT ck_locations_type CHECK (type IN ('STORE', 'DC')),
    CONSTRAINT ck_locations_ownership CHECK (ownership IN ('OWNED', 'FRANCHISE')),
    CONSTRAINT ck_locations_status CHECK (status IN ('ACTIVE', 'INACTIVE')),
    -- Hanya toko yang menerima uang; DC tidak punya akun ledger dan tidak diwaralabakan.
    CONSTRAINT ck_locations_ledger CHECK ((type = 'STORE') = (ledger_owner_id IS NOT NULL)),
    CONSTRAINT ck_locations_franchise CHECK (type = 'STORE' OR ownership = 'OWNED')
);

-- Akun merchant yang sudah ada menjadi toko pertama; riwayat ledger-nya tidak berubah.
INSERT INTO locations (code, type, name, city, ownership, ledger_owner_id)
VALUES ('toko-001', 'STORE', 'Kiosq Pusat', 'Subang', 'FRANCHISE', 'merch-001');

ALTER TABLE app_user_roles DROP CONSTRAINT ck_app_user_roles_role;
ALTER TABLE app_user_roles ADD CONSTRAINT ck_app_user_roles_role CHECK (role IN
    ('ADMIN', 'MERCHANT', 'CUSTOMER', 'STORE_STAFF', 'DC_STAFF', 'PROCUREMENT', 'FRANCHISE_OWNER'));

CREATE TABLE user_role_locations (
    user_id     UUID        NOT NULL,
    role        VARCHAR(32) NOT NULL,
    location_id UUID        NOT NULL,

    CONSTRAINT pk_user_role_locations PRIMARY KEY (user_id, role, location_id),
    CONSTRAINT fk_user_role_locations_role
        FOREIGN KEY (user_id, role) REFERENCES app_user_roles (user_id, role) ON DELETE CASCADE,
    CONSTRAINT fk_user_role_locations_location
        FOREIGN KEY (location_id) REFERENCES locations (id),
    CONSTRAINT ck_user_role_locations_role
        CHECK (role IN ('STORE_STAFF', 'DC_STAFF', 'FRANCHISE_OWNER'))
);
CREATE INDEX idx_user_role_locations_location ON user_role_locations (location_id);

-- MERCHANT dipertahankan sampai V18. Versi aplikasi sebelumnya tetap bisa berjalan, tetapi gagal membaca pengguna
-- yang punya role baru; langkah setelah rollback ada di deploy/README.md.
INSERT INTO app_user_roles (user_id, role)
SELECT user_id, 'FRANCHISE_OWNER' FROM app_user_roles WHERE role = 'MERCHANT';

INSERT INTO user_role_locations (user_id, role, location_id)
SELECT r.user_id, r.role, l.id
  FROM app_user_roles r CROSS JOIN locations l
 WHERE r.role = 'FRANCHISE_OWNER' AND l.code = 'toko-001';

ALTER TABLE app_users ADD COLUMN read_only BOOLEAN NOT NULL DEFAULT FALSE;

-- Akun demo merchant tetap bisa belanja: FRANCHISE_OWNER sendiri tidak punya hak itu.
INSERT INTO app_user_roles (user_id, role)
SELECT id, 'CUSTOMER' FROM app_users WHERE username = 'merchant'
ON CONFLICT DO NOTHING;
