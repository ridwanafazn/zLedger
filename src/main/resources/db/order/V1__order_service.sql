-- Skema service order: katalog, pesanan, dan saganya (ADR-013). Isinya sama dengan tabel di db/migration sampai V21;
-- datanya disalin saat pertama menyala.

CREATE TABLE products (
    sku        VARCHAR(64)   NOT NULL PRIMARY KEY,
    name       VARCHAR(160)  NOT NULL,
    category   VARCHAR(32)   NOT NULL,
    unit       VARCHAR(32)   NOT NULL,
    price      NUMERIC(19,4) NOT NULL,
    image_url  VARCHAR(512),
    -- COVER memenuhi bingkai, TOP memenuhi dengan bagian atas tetap terlihat, CONTAIN tanpa dipotong.
    image_fit  VARCHAR(16)   NOT NULL DEFAULT 'COVER',
    kind       VARCHAR(16)   NOT NULL DEFAULT 'SIMPLE',
    status     VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE',
    version    BIGINT        NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT ck_products_sku CHECK (sku ~ '^[a-z0-9-]{3,64}$'),
    CONSTRAINT ck_products_price CHECK (price > 0 AND price = trunc(price)),
    CONSTRAINT ck_products_image_fit CHECK (image_fit IN ('COVER', 'TOP', 'CONTAIN')),
    CONSTRAINT ck_products_kind CHECK (kind IN ('SIMPLE', 'BUNDLE')),
    CONSTRAINT ck_products_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
);
CREATE INDEX idx_products_shelf ON products ((image_url IS NULL), name, sku) WHERE status = 'ACTIVE';
CREATE INDEX idx_products_category ON products (category, (image_url IS NULL), name, sku) WHERE status = 'ACTIVE';

-- Paket satu tingkat: komponennya harus SIMPLE, diperiksa di service.
CREATE TABLE product_components (
    bundle_sku    VARCHAR(64) NOT NULL REFERENCES products (sku),
    component_sku VARCHAR(64) NOT NULL REFERENCES products (sku),
    quantity      INTEGER     NOT NULL,

    CONSTRAINT pk_product_components PRIMARY KEY (bundle_sku, component_sku),
    CONSTRAINT ck_product_components_qty CHECK (quantity > 0),
    CONSTRAINT ck_product_components_self CHECK (bundle_sku <> component_sku)
);
CREATE INDEX idx_product_components_component ON product_components (component_sku);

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
    id          BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    order_id    UUID        NOT NULL REFERENCES orders (id),
    from_status VARCHAR(24),
    to_status   VARCHAR(24) NOT NULL,
    actor       VARCHAR(64) NOT NULL,
    note        VARCHAR(255),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_order_status_history_order ON order_status_history (order_id, id);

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
    decision_note         VARCHAR(255),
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
CREATE UNIQUE INDEX uk_order_refunds_open ON order_refunds (order_id) WHERE status = 'REQUESTED';

CREATE TABLE order_refund_items (
    refund_id     UUID    NOT NULL REFERENCES order_refunds (id),
    order_item_id UUID    NOT NULL REFERENCES order_items (id),
    quantity      INTEGER NOT NULL,
    restock       BOOLEAN NOT NULL DEFAULT FALSE,

    CONSTRAINT pk_order_refund_items PRIMARY KEY (refund_id, order_item_id),
    CONSTRAINT ck_order_refund_items_qty CHECK (quantity > 0)
);

-- Satu pekerjaan yang melewati beberapa service. Selama RUNNING, pesanannya tidak bisa diubah pekerjaan lain.
CREATE TABLE order_sagas (
    id              UUID         NOT NULL PRIMARY KEY,
    order_id        UUID         NOT NULL,          -- ref lunak: pesanan yang gagal dibuat dihapus, riwayatnya tidak
    kind            VARCHAR(16)  NOT NULL,
    status          VARCHAR(16)  NOT NULL DEFAULT 'RUNNING',
    payload         TEXT         NOT NULL,
    attempts        INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL,
    last_error      VARCHAR(500),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    finished_at     TIMESTAMPTZ,
    CONSTRAINT ck_order_sagas_kind CHECK (kind IN ('CREATE', 'PAY', 'RELEASE', 'FULFIL', 'REFUND')),
    CONSTRAINT ck_order_sagas_status CHECK (status IN ('RUNNING', 'COMPLETED', 'COMPENSATED')),
    CONSTRAINT ck_order_sagas_finished CHECK ((status = 'RUNNING') = (finished_at IS NULL))
);
CREATE UNIQUE INDEX uk_order_sagas_running ON order_sagas (order_id) WHERE status = 'RUNNING';
CREATE INDEX idx_order_sagas_due ON order_sagas (next_attempt_at) WHERE status = 'RUNNING';

CREATE TABLE outbox_events (
    id             UUID         NOT NULL PRIMARY KEY,
    seq            BIGINT GENERATED BY DEFAULT AS IDENTITY,
    topic          VARCHAR(128) NOT NULL,
    event_key      VARCHAR(128) NOT NULL,
    aggregate_type VARCHAR(64)  NOT NULL,
    aggregate_id   VARCHAR(128) NOT NULL,
    event_type     VARCHAR(64)  NOT NULL,
    event_version  INTEGER      NOT NULL DEFAULT 1,
    payload        TEXT         NOT NULL,
    trace_parent   VARCHAR(64),
    status         VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    attempts       INTEGER      NOT NULL DEFAULT 0,
    last_error     VARCHAR(500),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at   TIMESTAMPTZ,

    CONSTRAINT ck_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED'))
);
CREATE INDEX idx_outbox_unpublished ON outbox_events (seq) WHERE status <> 'PUBLISHED';
CREATE INDEX idx_outbox_key_unpublished ON outbox_events (event_key, seq) WHERE status <> 'PUBLISHED';
