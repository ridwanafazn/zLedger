-- F3.4 Voucher potongan dan refund per barang (ADR-009).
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

CREATE TABLE order_refund_items (
    refund_id     UUID    NOT NULL REFERENCES order_refunds (id),
    order_item_id UUID    NOT NULL REFERENCES order_items (id),
    quantity      INTEGER NOT NULL,
    restock       BOOLEAN NOT NULL DEFAULT FALSE,

    CONSTRAINT pk_order_refund_items PRIMARY KEY (refund_id, order_item_id),
    CONSTRAINT ck_order_refund_items_qty CHECK (quantity > 0)
);

-- Satu pesanan hanya punya satu pengajuan yang menunggu, supaya jumlah barangnya tidak dihitung dua kali.
CREATE UNIQUE INDEX uk_order_refunds_open ON order_refunds (order_id) WHERE status = 'REQUESTED';
