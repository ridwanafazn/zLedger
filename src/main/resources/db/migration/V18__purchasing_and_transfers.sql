-- F4.0-F4.2 Pembelian, batch, penerimaan, dan pengiriman (ADR-012).
-- Kunci event stok adalah lokasi:sku, sampai 101 karakter.
ALTER TABLE outbox_events ALTER COLUMN aggregate_id TYPE VARCHAR(128);
ALTER TABLE outbox_events ALTER COLUMN event_key TYPE VARCHAR(128);

CREATE TABLE suppliers (
    id             UUID         NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    code           VARCHAR(32)  NOT NULL,
    name           VARCHAR(128) NOT NULL,
    contact        VARCHAR(128),
    lead_time_days INTEGER      NOT NULL DEFAULT 3,
    status         VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    version        BIGINT       NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uk_suppliers_code UNIQUE (code),
    CONSTRAINT ck_suppliers_code CHECK (code ~ '^[a-z0-9-]{3,32}$'),
    CONSTRAINT ck_suppliers_lead_time CHECK (lead_time_days BETWEEN 0 AND 365),
    CONSTRAINT ck_suppliers_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
);

CREATE TABLE purchase_orders (
    id              UUID          NOT NULL PRIMARY KEY,
    po_number       VARCHAR(32)   NOT NULL,
    supplier_id     UUID          NOT NULL REFERENCES suppliers (id),
    dc_id           UUID          NOT NULL,        -- ref lunak: locations.id
    status          VARCHAR(24)   NOT NULL DEFAULT 'DRAFT',
    expected_on     DATE,
    note            VARCHAR(255),
    created_by      VARCHAR(64)   NOT NULL,
    idempotency_key VARCHAR(128)  NOT NULL,
    request_hash    VARCHAR(64)   NOT NULL,
    ordered_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT uk_purchase_orders_number UNIQUE (po_number),
    CONSTRAINT uk_purchase_orders_idempotency UNIQUE (created_by, idempotency_key),
    CONSTRAINT ck_purchase_orders_status CHECK (status IN
        ('DRAFT', 'ORDERED', 'PARTIALLY_RECEIVED', 'RECEIVED', 'CLOSED', 'CANCELLED')),
    CONSTRAINT ck_purchase_orders_ordered CHECK (status IN ('DRAFT', 'CANCELLED') OR ordered_at IS NOT NULL)
);
CREATE INDEX idx_purchase_orders_list ON purchase_orders (created_at DESC);
CREATE INDEX idx_purchase_orders_dc ON purchase_orders (dc_id, status);

CREATE TABLE purchase_order_items (
    po_id             UUID          NOT NULL REFERENCES purchase_orders (id),
    sku               VARCHAR(64)   NOT NULL,      -- ref lunak: products.sku
    product_name      VARCHAR(160)  NOT NULL,
    quantity          INTEGER       NOT NULL,
    unit_cost         NUMERIC(19,4) NOT NULL,      -- 0 hanya di draf dari usulan restock
    received_quantity INTEGER       NOT NULL DEFAULT 0,

    CONSTRAINT pk_purchase_order_items PRIMARY KEY (po_id, sku),
    CONSTRAINT ck_purchase_order_items_cost CHECK (unit_cost >= 0 AND unit_cost = trunc(unit_cost)),
    -- Barang yang datang tidak boleh melebihi yang dipesan.
    CONSTRAINT ck_purchase_order_items_qty CHECK (quantity > 0 AND received_quantity BETWEEN 0 AND quantity)
);
CREATE INDEX idx_purchase_order_items_sku ON purchase_order_items (sku);

-- Batch milik modul inventory. Satu kode batch per barang di seluruh perusahaan.
CREATE TABLE stock_lots (
    id         UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    sku        VARCHAR(64) NOT NULL,
    lot_code   VARCHAR(64) NOT NULL,
    expires_on DATE,
    status     VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT uk_stock_lots UNIQUE (sku, lot_code),
    CONSTRAINT ck_stock_lots_status CHECK (status IN ('ACTIVE', 'RECALLED'))
);
CREATE INDEX idx_stock_lots_expiry ON stock_lots (expires_on) WHERE expires_on IS NOT NULL;

-- Bagian dari stock_balances.on_hand yang batch-nya diketahui. Sisanya stok sebelum F4 atau temuan opname.
CREATE TABLE lot_balances (
    location_id UUID        NOT NULL,
    lot_id      UUID        NOT NULL REFERENCES stock_lots (id),
    sku         VARCHAR(64) NOT NULL,
    on_hand     INTEGER     NOT NULL DEFAULT 0,

    CONSTRAINT pk_lot_balances PRIMARY KEY (lot_id, location_id),
    CONSTRAINT ck_lot_balances CHECK (on_hand >= 0)
);
CREATE INDEX idx_lot_balances_place ON lot_balances (location_id, sku) WHERE on_hand > 0;

-- Satu pergerakan bisa mengambil dari beberapa batch, jadi rinciannya di sini dan bukan di stock_movements.lot_id.
CREATE TABLE stock_movement_lots (
    movement_id BIGINT  NOT NULL REFERENCES stock_movements (id),
    lot_id      UUID    NOT NULL REFERENCES stock_lots (id),
    quantity    INTEGER NOT NULL,

    CONSTRAINT pk_stock_movement_lots PRIMARY KEY (movement_id, lot_id),
    CONSTRAINT ck_stock_movement_lots CHECK (quantity <> 0)
);
CREATE INDEX idx_stock_movement_lots_lot ON stock_movement_lots (lot_id, movement_id);
CREATE TRIGGER trg_stock_movement_lots_append_only
    BEFORE UPDATE OR DELETE ON stock_movement_lots
    FOR EACH ROW EXECUTE FUNCTION reject_stock_movement_change();

-- Mencari batch yang dibawa pembeli untuk satu baris pesanan.
CREATE INDEX idx_stock_movements_order_line ON stock_movements (source_line)
    WHERE source_type IN ('ORDER', 'ORDER_REFUND');

CREATE TABLE goods_receipts (
    id              UUID         NOT NULL PRIMARY KEY,
    receipt_number  VARCHAR(32)  NOT NULL,
    po_id           UUID         NOT NULL REFERENCES purchase_orders (id),
    delivery_note   VARCHAR(64),
    received_by     VARCHAR(64)  NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uk_goods_receipts_number UNIQUE (receipt_number),
    CONSTRAINT uk_goods_receipts_idempotency UNIQUE (po_id, idempotency_key)
);

CREATE TABLE goods_receipt_items (
    receipt_id        UUID        NOT NULL REFERENCES goods_receipts (id),
    line_no           INTEGER     NOT NULL,
    sku               VARCHAR(64) NOT NULL,
    lot_id            UUID,                         -- ref lunak: stock_lots.id
    lot_code          VARCHAR(64),
    expires_on        DATE,
    accepted_quantity INTEGER     NOT NULL,
    rejected_quantity INTEGER     NOT NULL DEFAULT 0,
    reject_reason     VARCHAR(255),

    CONSTRAINT pk_goods_receipt_items PRIMARY KEY (receipt_id, line_no),
    CONSTRAINT ck_goods_receipt_items_qty CHECK (accepted_quantity >= 0 AND rejected_quantity >= 0
        AND accepted_quantity + rejected_quantity > 0),
    CONSTRAINT ck_goods_receipt_items_lot CHECK ((accepted_quantity > 0) = (lot_id IS NOT NULL)),
    CONSTRAINT ck_goods_receipt_items_reason CHECK (rejected_quantity = 0 OR reject_reason IS NOT NULL)
);

CREATE TABLE stock_transfers (
    id              UUID         NOT NULL PRIMARY KEY,
    transfer_number VARCHAR(32)  NOT NULL,
    from_id         UUID         NOT NULL,          -- ref lunak: locations.id (DC)
    to_id           UUID         NOT NULL,          -- ref lunak: locations.id (toko)
    status          VARCHAR(16)  NOT NULL DEFAULT 'REQUESTED',
    note            VARCHAR(255),
    created_by      VARCHAR(64)  NOT NULL,
    dispatched_by   VARCHAR(64),
    dispatched_at   TIMESTAMPTZ,
    received_by     VARCHAR(64),
    received_at     TIMESTAMPTZ,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uk_stock_transfers_number UNIQUE (transfer_number),
    CONSTRAINT uk_stock_transfers_idempotency UNIQUE (created_by, idempotency_key),
    CONSTRAINT ck_stock_transfers_places CHECK (from_id <> to_id),
    CONSTRAINT ck_stock_transfers_status CHECK (status IN ('REQUESTED', 'IN_TRANSIT', 'RECEIVED', 'CANCELLED'))
);
CREATE INDEX idx_stock_transfers_from ON stock_transfers (from_id, status, created_at);
CREATE INDEX idx_stock_transfers_to ON stock_transfers (to_id, status, created_at);

CREATE TABLE stock_transfer_items (
    transfer_id   UUID         NOT NULL REFERENCES stock_transfers (id),
    sku           VARCHAR(64)  NOT NULL,
    product_name  VARCHAR(160) NOT NULL,
    quantity      INTEGER      NOT NULL,
    sent_quantity INTEGER      NOT NULL DEFAULT 0,

    CONSTRAINT pk_stock_transfer_items PRIMARY KEY (transfer_id, sku),
    CONSTRAINT ck_stock_transfer_items_qty CHECK (quantity > 0 AND sent_quantity BETWEEN 0 AND quantity)
);
CREATE INDEX idx_stock_transfer_items_sku ON stock_transfer_items (sku);

-- Isi truk per batch. received_quantity kosong selama masih di jalan.
CREATE TABLE stock_transfer_lots (
    transfer_id       UUID        NOT NULL REFERENCES stock_transfers (id),
    line_no           INTEGER     NOT NULL,
    sku               VARCHAR(64) NOT NULL,
    lot_id            UUID,                         -- ref lunak: stock_lots.id; kosong = batch tidak diketahui
    quantity          INTEGER     NOT NULL,
    received_quantity INTEGER,

    CONSTRAINT pk_stock_transfer_lots PRIMARY KEY (transfer_id, line_no),
    CONSTRAINT ck_stock_transfer_lots_qty CHECK (quantity > 0 AND received_quantity BETWEEN 0 AND quantity)
);
CREATE INDEX idx_stock_transfer_lots_lot ON stock_transfer_lots (lot_id) WHERE lot_id IS NOT NULL;
