-- F3.0-F3.2 Pesanan dan reservasi stok (ADR-008).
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
