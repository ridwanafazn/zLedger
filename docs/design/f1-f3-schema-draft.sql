-- DRAFT RANCANGAN F1-F3. Bukan migrasi: Flyway tidak membaca folder ini.
-- Saat fasenya dikerjakan, tiap bagian dipindah ke db/migration dengan nomor di judulnya.
-- Penjelasan: ../08_EXPANSION_DESIGN.md. Uji: verify-schema-draft.sh.
--
-- Tabel di luar ledger memakai VARCHAR + CHECK (bukan enum native) dan TIMESTAMPTZ.
-- Referensi antar modul tidak memakai FK dan ditandai "ref lunak".

-- ============================================================================
-- V12 (F1.3) Outbox: tujuan per event, urutan per aggregate
-- ============================================================================
ALTER TABLE outbox_events
    ADD COLUMN topic         VARCHAR(128),
    ADD COLUMN event_key     VARCHAR(64),
    ADD COLUMN event_version SMALLINT NOT NULL DEFAULT 1,
    ADD COLUMN seq           BIGINT GENERATED ALWAYS AS IDENTITY;

UPDATE outbox_events SET topic = 'loyalty-points-awarded', event_key = aggregate_id;

-- NOT NULL baru dipasang di migrasi berikutnya: kode lama belum mengisi kolom ini saat rollback.
CREATE INDEX idx_outbox_unpublished ON outbox_events (seq) WHERE status <> 'PUBLISHED';
CREATE INDEX idx_outbox_key_unpublished ON outbox_events (event_key, seq) WHERE status <> 'PUBLISHED';

-- ============================================================================
-- V13 (F1.4) Lokasi, role baru, dan ikatan role ke lokasi
-- ============================================================================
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

-- MERCHANT dipertahankan sampai V18 supaya versi aplikasi sebelumnya masih bisa dijalankan.
INSERT INTO app_user_roles (user_id, role)
SELECT user_id, 'FRANCHISE_OWNER' FROM app_user_roles WHERE role = 'MERCHANT';

INSERT INTO user_role_locations (user_id, role, location_id)
SELECT r.user_id, r.role, l.id
  FROM app_user_roles r CROSS JOIN locations l
 WHERE r.role = 'FRANCHISE_OWNER' AND l.code = 'toko-001';

ALTER TABLE app_users ADD COLUMN read_only BOOLEAN NOT NULL DEFAULT FALSE;

-- ============================================================================
-- V14 (F2.0) Katalog
-- ============================================================================
CREATE TABLE products (
    sku        VARCHAR(64)   NOT NULL PRIMARY KEY,
    name       VARCHAR(160)  NOT NULL,
    category   VARCHAR(32)   NOT NULL,
    unit       VARCHAR(32)   NOT NULL,
    price      NUMERIC(19,4) NOT NULL,
    image_url  VARCHAR(512),
    kind       VARCHAR(16)   NOT NULL DEFAULT 'SIMPLE',
    status     VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE',
    version    BIGINT        NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT ck_products_sku CHECK (sku ~ '^[a-z0-9-]{3,64}$'),
    CONSTRAINT ck_products_price CHECK (price > 0 AND price = trunc(price)),
    CONSTRAINT ck_products_kind CHECK (kind IN ('SIMPLE', 'BUNDLE')),
    CONSTRAINT ck_products_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
);
CREATE INDEX idx_products_browse ON products (category, name, sku) WHERE status = 'ACTIVE';

-- Paket satu tingkat: komponennya harus SIMPLE, diperiksa di service.
CREATE TABLE product_components (
    bundle_sku    VARCHAR(64) NOT NULL REFERENCES products (sku),
    component_sku VARCHAR(64) NOT NULL REFERENCES products (sku),
    quantity      INTEGER     NOT NULL,

    CONSTRAINT pk_product_components PRIMARY KEY (bundle_sku, component_sku),
    CONSTRAINT ck_product_components_qty CHECK (quantity > 0),
    CONSTRAINT ck_product_components_self CHECK (bundle_sku <> component_sku)
);

-- ============================================================================
-- V15 (F2.1) Ledger stok
-- ============================================================================
CREATE TABLE stock_balances (
    location_id UUID        NOT NULL,              -- ref lunak: locations.id
    sku         VARCHAR(64) NOT NULL,              -- ref lunak: products.sku (SIMPLE)
    on_hand     INTEGER     NOT NULL DEFAULT 0,
    reserved    INTEGER     NOT NULL DEFAULT 0,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT pk_stock_balances PRIMARY KEY (location_id, sku),
    CONSTRAINT ck_stock_balances CHECK (reserved >= 0 AND on_hand >= reserved)
);
CREATE INDEX idx_stock_balances_sku ON stock_balances (sku, location_id);

CREATE TABLE stock_movements (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    location_id    UUID        NOT NULL,
    sku            VARCHAR(64) NOT NULL,
    lot_id         UUID,                           -- diisi mulai F4.1
    movement_type  VARCHAR(16) NOT NULL,
    quantity_delta INTEGER     NOT NULL,
    balance_after  INTEGER     NOT NULL,
    source_type    VARCHAR(32) NOT NULL,
    source_id      VARCHAR(64) NOT NULL,
    source_line    VARCHAR(64) NOT NULL,
    actor          VARCHAR(64) NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- Satu baris dokumen sumber hanya bisa menggerakkan stok sekali.
    CONSTRAINT uk_stock_movements_source
        UNIQUE (source_type, source_id, source_line, location_id, sku),
    CONSTRAINT ck_stock_movements_delta CHECK (quantity_delta <> 0),
    CONSTRAINT ck_stock_movements_balance CHECK (balance_after >= 0),
    CONSTRAINT ck_stock_movements_type CHECK (movement_type IN
        ('INITIAL', 'SALE', 'RETURN', 'RECEIPT', 'TRANSFER_OUT', 'TRANSFER_IN', 'ADJUSTMENT', 'RECALL'))
);
CREATE INDEX idx_stock_movements_history ON stock_movements (location_id, sku, id DESC);

CREATE FUNCTION reject_stock_movement_change() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'stock_movements hanya boleh ditambah';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_stock_movements_append_only
    BEFORE UPDATE OR DELETE ON stock_movements
    FOR EACH ROW EXECUTE FUNCTION reject_stock_movement_change();

-- ============================================================================
-- V16 (F3.0-F3.2) Pesanan dan reservasi
-- ============================================================================
CREATE TABLE orders (
    id                     UUID          NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    order_number           VARCHAR(32)   NOT NULL,
    owner_id               VARCHAR(64)   NOT NULL,
    location_id            UUID          NOT NULL, -- ref lunak: locations.id
    fulfillment            VARCHAR(16)   NOT NULL,
    delivery_address       VARCHAR(255),
    status                 VARCHAR(24)   NOT NULL DEFAULT 'PENDING_PAYMENT',
    subtotal               NUMERIC(19,4) NOT NULL,
    discount               NUMERIC(19,4) NOT NULL DEFAULT 0,
    total                  NUMERIC(19,4) NOT NULL,
    paid_idr               NUMERIC(19,4) NOT NULL DEFAULT 0,
    paid_points            NUMERIC(19,4) NOT NULL DEFAULT 0,
    payment_transaction_id UUID,                   -- ref lunak: journal_transactions.id
    idempotency_key        VARCHAR(128)  NOT NULL,
    request_hash           VARCHAR(64)   NOT NULL,
    expires_at             TIMESTAMPTZ   NOT NULL,
    version                BIGINT        NOT NULL DEFAULT 0,
    created_at             TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT uk_orders_number UNIQUE (order_number),
    CONSTRAINT uk_orders_idempotency UNIQUE (owner_id, idempotency_key),
    CONSTRAINT uk_orders_payment UNIQUE (payment_transaction_id),
    CONSTRAINT ck_orders_fulfillment CHECK (fulfillment IN ('PICKUP', 'DELIVERY')),
    CONSTRAINT ck_orders_address CHECK (fulfillment = 'PICKUP' OR delivery_address IS NOT NULL),
    CONSTRAINT ck_orders_status CHECK (status IN ('PENDING_PAYMENT', 'PAID', 'PREPARING', 'READY',
        'OUT_FOR_DELIVERY', 'COMPLETED', 'EXPIRED', 'CANCELLED', 'REFUNDED')),
    CONSTRAINT ck_orders_amounts CHECK (discount >= 0 AND total > 0 AND total = subtotal - discount),
    -- Lunas berarti punya jurnal dan jumlah tender sama dengan total; belum lunas berarti nol.
    CONSTRAINT ck_orders_paid CHECK (
        paid_idr >= 0 AND paid_points >= 0
        AND CASE WHEN status IN ('PENDING_PAYMENT', 'EXPIRED', 'CANCELLED')
                 THEN payment_transaction_id IS NULL AND paid_idr + paid_points = 0
                 ELSE payment_transaction_id IS NOT NULL AND paid_idr + paid_points = total END)
);
CREATE INDEX idx_orders_owner ON orders (owner_id, created_at DESC);
CREATE INDEX idx_orders_store_queue ON orders (location_id, status, created_at);
CREATE INDEX idx_orders_expiry ON orders (expires_at) WHERE status = 'PENDING_PAYMENT';

CREATE TABLE order_items (
    id                UUID          NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id          UUID          NOT NULL REFERENCES orders (id),
    line_no           INTEGER       NOT NULL,
    sku               VARCHAR(64)   NOT NULL,      -- ref lunak: products.sku
    product_name      VARCHAR(160)  NOT NULL,      -- salinan saat pesan
    unit_price        NUMERIC(19,4) NOT NULL,      -- salinan saat pesan
    quantity          INTEGER       NOT NULL,
    line_discount     NUMERIC(19,4) NOT NULL DEFAULT 0,
    refunded_quantity INTEGER       NOT NULL DEFAULT 0,

    CONSTRAINT uk_order_items_line UNIQUE (order_id, line_no),
    CONSTRAINT uk_order_items_sku UNIQUE (order_id, sku),
    CONSTRAINT ck_order_items_qty CHECK (quantity > 0 AND refunded_quantity BETWEEN 0 AND quantity),
    CONSTRAINT ck_order_items_amount
        CHECK (unit_price > 0 AND line_discount >= 0 AND line_discount <= unit_price * quantity)
);

CREATE TABLE order_status_history (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id    UUID        NOT NULL REFERENCES orders (id),
    from_status VARCHAR(24),
    to_status   VARCHAR(24) NOT NULL,
    actor       VARCHAR(64) NOT NULL,
    note        VARCHAR(255),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_order_status_history_order ON order_status_history (order_id, id);

-- Milik modul inventory. Paket dipecah menjadi satu baris per komponen.
CREATE TABLE stock_reservations (
    id                UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id          UUID        NOT NULL,        -- ref lunak: orders.id
    order_item_id     UUID        NOT NULL,        -- ref lunak: order_items.id
    location_id       UUID        NOT NULL,
    sku               VARCHAR(64) NOT NULL,
    quantity          INTEGER     NOT NULL,
    released_quantity INTEGER     NOT NULL DEFAULT 0,
    status            VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT uk_stock_reservations UNIQUE (order_item_id, sku),
    CONSTRAINT fk_stock_reservations_balance
        FOREIGN KEY (location_id, sku) REFERENCES stock_balances (location_id, sku),
    CONSTRAINT ck_stock_reservations_qty
        CHECK (quantity > 0 AND released_quantity BETWEEN 0 AND quantity),
    CONSTRAINT ck_stock_reservations_status
        CHECK (status IN ('ACTIVE', 'COMMITTED', 'FULFILLED', 'RELEASED')),
    CONSTRAINT ck_stock_reservations_released
        CHECK (status <> 'RELEASED' OR released_quantity = quantity)
);
CREATE INDEX idx_stock_reservations_order ON stock_reservations (order_id);
CREATE INDEX idx_stock_reservations_open ON stock_reservations (location_id, sku)
    WHERE status IN ('ACTIVE', 'COMMITTED');

-- ============================================================================
-- V17 (F3.4) Voucher potongan dan refund per barang
-- ============================================================================
ALTER TABLE vouchers
    ADD COLUMN discount_amount NUMERIC(19,4) NOT NULL DEFAULT 0,
    ADD COLUMN min_spend       NUMERIC(19,4) NOT NULL DEFAULT 0,
    -- Voucher lama bernilai 0 dan tetap tidak bisa dipakai sebagai potongan.
    ADD CONSTRAINT ck_vouchers_discount
        CHECK (discount_amount = 0 OR (discount_amount > 0 AND min_spend > discount_amount));

ALTER TABLE voucher_redemptions
    ADD COLUMN used_order_id UUID;                 -- ref lunak: orders.id
CREATE UNIQUE INDEX uk_voucher_redemptions_order
    ON voucher_redemptions (used_order_id) WHERE used_order_id IS NOT NULL;

CREATE TABLE order_refunds (
    id                    UUID          NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id              UUID          NOT NULL REFERENCES orders (id),
    status                VARCHAR(16)   NOT NULL DEFAULT 'REQUESTED',
    reason                VARCHAR(255)  NOT NULL,
    refund_idr            NUMERIC(19,4) NOT NULL DEFAULT 0,
    refund_points         NUMERIC(19,4) NOT NULL DEFAULT 0,
    refund_subsidy        NUMERIC(19,4) NOT NULL DEFAULT 0,
    points_revoked        NUMERIC(19,4) NOT NULL DEFAULT 0,
    refund_transaction_id UUID,                    -- ref lunak: journal_transactions.id
    requested_by          VARCHAR(64)   NOT NULL,
    decided_by            VARCHAR(64),
    idempotency_key       VARCHAR(128)  NOT NULL,
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    decided_at            TIMESTAMPTZ,

    CONSTRAINT uk_order_refunds_idempotency UNIQUE (order_id, idempotency_key),
    CONSTRAINT uk_order_refunds_transaction UNIQUE (refund_transaction_id),
    CONSTRAINT ck_order_refunds_status CHECK (status IN ('REQUESTED', 'COMPLETED', 'REJECTED')),
    CONSTRAINT ck_order_refunds_amounts CHECK (refund_idr >= 0 AND refund_points >= 0
        AND refund_subsidy >= 0 AND points_revoked >= 0),
    CONSTRAINT ck_order_refunds_completed
        CHECK ((status = 'COMPLETED') = (refund_transaction_id IS NOT NULL))
);
CREATE INDEX idx_order_refunds_order ON order_refunds (order_id);
CREATE INDEX idx_order_refunds_queue ON order_refunds (created_at) WHERE status = 'REQUESTED';

CREATE TABLE order_refund_items (
    refund_id     UUID    NOT NULL REFERENCES order_refunds (id),
    order_item_id UUID    NOT NULL REFERENCES order_items (id),
    quantity      INTEGER NOT NULL,
    restock       BOOLEAN NOT NULL DEFAULT FALSE,

    CONSTRAINT pk_order_refund_items PRIMARY KEY (refund_id, order_item_id),
    CONSTRAINT ck_order_refund_items_qty CHECK (quantity > 0)
);

-- ============================================================================
-- V18 (akhir F3) Hapus role MERCHANT, setelah rilis sebelumnya stabil
-- ============================================================================
DELETE FROM app_user_roles WHERE role = 'MERCHANT';
ALTER TABLE app_user_roles DROP CONSTRAINT ck_app_user_roles_role;
ALTER TABLE app_user_roles ADD CONSTRAINT ck_app_user_roles_role CHECK (role IN
    ('ADMIN', 'CUSTOMER', 'STORE_STAFF', 'DC_STAFF', 'PROCUREMENT', 'FRANCHISE_OWNER'));
