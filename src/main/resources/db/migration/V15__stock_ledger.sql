-- F2.1 Ledger stok (ADR-007).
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

-- Stok awal toko pertama, supaya rak langsung terisi setelah migrasi.
INSERT INTO stock_movements
    (location_id, sku, movement_type, quantity_delta, balance_after, source_type, source_id, source_line, actor)
SELECT l.id, p.sku, 'INITIAL', 120, 120, 'OPENING', l.id::text, p.sku, 'migrasi-v15'
  FROM locations l CROSS JOIN products p
 WHERE l.code = 'toko-001' AND p.kind = 'SIMPLE';

INSERT INTO stock_balances (location_id, sku, on_hand)
SELECT location_id, sku, balance_after FROM stock_movements;
