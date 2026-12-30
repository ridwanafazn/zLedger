-- F4.3-F4.5 Restock, opname, karantina, dan penarikan (ADR-012).
CREATE TABLE reorder_rules (
    location_id     UUID        NOT NULL,           -- ref lunak: locations.id
    sku             VARCHAR(64) NOT NULL,           -- ref lunak: products.sku
    min_quantity    INTEGER     NOT NULL,
    target_quantity INTEGER     NOT NULL,
    -- Toko diisi dari DC, DC diisi dari supplier.
    source_dc_id    UUID,
    supplier_id     UUID REFERENCES suppliers (id),
    updated_by      VARCHAR(64) NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT pk_reorder_rules PRIMARY KEY (location_id, sku),
    CONSTRAINT ck_reorder_rules_qty CHECK (min_quantity >= 0 AND target_quantity > min_quantity),
    CONSTRAINT ck_reorder_rules_source CHECK ((source_dc_id IS NULL) <> (supplier_id IS NULL))
);

CREATE TABLE replenishment_suggestions (
    id             UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    location_id    UUID        NOT NULL,
    sku            VARCHAR(64) NOT NULL,
    quantity       INTEGER     NOT NULL,
    available      INTEGER     NOT NULL,
    incoming       INTEGER     NOT NULL,
    status         VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    -- Dokumen hasil usulan: TRANSFER atau PURCHASE_ORDER.
    result_type    VARCHAR(16),
    result_id      UUID,
    decided_by     VARCHAR(64),
    decided_at     TIMESTAMPTZ,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ck_replenishment_qty CHECK (quantity > 0),
    CONSTRAINT ck_replenishment_status CHECK (status IN ('OPEN', 'ACCEPTED', 'DISMISSED', 'OBSOLETE')),
    CONSTRAINT ck_replenishment_result CHECK ((status = 'ACCEPTED') = (result_id IS NOT NULL))
);
-- Event yang datang dua kali memperbarui usulan yang sama, bukan menambah.
CREATE UNIQUE INDEX uk_replenishment_open ON replenishment_suggestions (location_id, sku) WHERE status = 'OPEN';
CREATE INDEX idx_replenishment_list ON replenishment_suggestions (status, created_at DESC);

CREATE TABLE stock_counts (
    id           UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    count_number VARCHAR(32) NOT NULL,
    location_id  UUID        NOT NULL,
    status       VARCHAR(16) NOT NULL DEFAULT 'COUNTING',
    created_by   VARCHAR(64) NOT NULL,
    submitted_by VARCHAR(64),
    submitted_at TIMESTAMPTZ,
    decided_by   VARCHAR(64),
    decided_at   TIMESTAMPTZ,
    note         VARCHAR(255),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT uk_stock_counts_number UNIQUE (count_number),
    CONSTRAINT ck_stock_counts_status CHECK (status IN ('COUNTING', 'SUBMITTED', 'APPROVED', 'REJECTED', 'CANCELLED')),
    -- Yang menghitung tidak boleh menyetujui hitungannya sendiri.
    CONSTRAINT ck_stock_counts_two_people CHECK (status <> 'APPROVED' OR decided_by <> submitted_by)
);
CREATE UNIQUE INDEX uk_stock_counts_open ON stock_counts (location_id) WHERE status IN ('COUNTING', 'SUBMITTED');
CREATE INDEX idx_stock_counts_list ON stock_counts (status, created_at DESC);

CREATE TABLE stock_count_items (
    count_id         UUID        NOT NULL REFERENCES stock_counts (id),
    sku              VARCHAR(64) NOT NULL,
    -- Stok tercatat pada saat barang itu dihitung. Selisihnya tetap benar walau ada penjualan sesudahnya.
    system_quantity  INTEGER     NOT NULL,
    counted_quantity INTEGER     NOT NULL,
    counted_by       VARCHAR(64) NOT NULL,
    counted_at       TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT pk_stock_count_items PRIMARY KEY (count_id, sku),
    CONSTRAINT ck_stock_count_items_qty CHECK (system_quantity >= 0 AND counted_quantity >= 0)
);

-- Barang yang dikeluarkan dari stok karena ditarik atau kedaluwarsa. Tidak ada di on_hand, jadi versi aplikasi
-- sebelum F4 pun tidak bisa menjualnya.
CREATE TABLE quarantined_stock (
    location_id  UUID        NOT NULL,
    lot_id       UUID        NOT NULL REFERENCES stock_lots (id),
    sku          VARCHAR(64) NOT NULL,
    quantity     INTEGER     NOT NULL,
    reason       VARCHAR(16) NOT NULL,
    -- Petugas menyatakan barangnya sudah benar-benar diambil dari rak. Dikosongkan lagi bila jumlahnya bertambah.
    removed_by   VARCHAR(64),
    removed_at   TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT pk_quarantined_stock PRIMARY KEY (lot_id, location_id),
    CONSTRAINT ck_quarantined_stock_qty CHECK (quantity > 0),
    CONSTRAINT ck_quarantined_stock_reason CHECK (reason IN ('RECALL', 'EXPIRED'))
);
CREATE INDEX idx_quarantined_stock_place ON quarantined_stock (location_id) WHERE removed_at IS NULL;

ALTER TABLE stock_movements DROP CONSTRAINT ck_stock_movements_type;
ALTER TABLE stock_movements ADD CONSTRAINT ck_stock_movements_type CHECK (movement_type IN
    ('INITIAL', 'SALE', 'RETURN', 'RECEIPT', 'TRANSFER_OUT', 'TRANSFER_IN', 'ADJUSTMENT', 'RECALL', 'EXPIRED')) NOT VALID;
ALTER TABLE stock_movements VALIDATE CONSTRAINT ck_stock_movements_type;

CREATE TABLE recalls (
    id            UUID         NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    recall_number VARCHAR(32)  NOT NULL,
    lot_id        UUID         NOT NULL REFERENCES stock_lots (id),
    reason        VARCHAR(255) NOT NULL,
    created_by    VARCHAR(64)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uk_recalls_number UNIQUE (recall_number),
    CONSTRAINT uk_recalls_lot UNIQUE (lot_id)
);
