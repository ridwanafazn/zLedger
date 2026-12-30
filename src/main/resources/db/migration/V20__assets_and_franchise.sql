-- F4.6 Tabung dan galon bernomor seri; F4.7 perjanjian waralaba.
CREATE TABLE serialized_assets (
    serial      VARCHAR(32) NOT NULL PRIMARY KEY,
    kind        VARCHAR(16) NOT NULL,
    status      VARCHAR(16) NOT NULL,
    location_id UUID,                               -- ref lunak: locations.id; kosong saat dipegang pelanggan
    holder      VARCHAR(64),
    version     BIGINT      NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ck_serialized_assets_serial CHECK (serial ~ '^[A-Z0-9-]{4,32}$'),
    CONSTRAINT ck_serialized_assets_kind CHECK (kind IN ('LPG_3KG', 'LPG_5KG', 'LPG_12KG', 'GALON_19L')),
    CONSTRAINT ck_serialized_assets_status CHECK (status IN ('FILLED', 'EMPTY', 'WITH_CUSTOMER', 'RETIRED')),
    -- Tabung selalu ada di tepat satu tempat: lokasi kita atau tangan pelanggan.
    CONSTRAINT ck_serialized_assets_place CHECK (
        CASE status WHEN 'WITH_CUSTOMER' THEN location_id IS NULL AND holder IS NOT NULL
                    ELSE location_id IS NOT NULL AND holder IS NULL END)
);
CREATE INDEX idx_serialized_assets_place ON serialized_assets (location_id, status, kind);

CREATE TABLE asset_events (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    serial           VARCHAR(32)  NOT NULL REFERENCES serialized_assets (serial),
    event_type       VARCHAR(16)  NOT NULL,
    from_location_id UUID,
    to_location_id   UUID,
    holder           VARCHAR(64),
    swap_id          UUID,                          -- pasangan tabung masuk dan keluar dalam satu penukaran
    note             VARCHAR(255),
    actor            VARCHAR(64)  NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_asset_events_type CHECK (event_type IN
        ('REGISTERED', 'HANDED_OUT', 'TAKEN_IN', 'MOVED', 'REFILLED', 'RETIRED'))
);
CREATE INDEX idx_asset_events_serial ON asset_events (serial, id DESC);

CREATE FUNCTION reject_asset_event_change() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'asset_events hanya boleh ditambah';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_asset_events_append_only
    BEFORE UPDATE OR DELETE ON asset_events
    FOR EACH ROW EXECUTE FUNCTION reject_asset_event_change();

CREATE TABLE asset_swaps (
    id              UUID         NOT NULL PRIMARY KEY,
    location_id     UUID         NOT NULL,
    customer        VARCHAR(64)  NOT NULL,
    serial_out      VARCHAR(32)  NOT NULL REFERENCES serialized_assets (serial),
    serial_in       VARCHAR(32)  REFERENCES serialized_assets (serial),
    actor           VARCHAR(64)  NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uk_asset_swaps_idempotency UNIQUE (location_id, idempotency_key),
    CONSTRAINT ck_asset_swaps_serials CHECK (serial_out <> serial_in)
);

CREATE TABLE franchise_agreements (
    id              UUID         NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    location_id     UUID         NOT NULL,          -- ref lunak: locations.id
    royalty_percent NUMERIC(7,4) NOT NULL,
    starts_on       DATE         NOT NULL,
    ends_on         DATE,                           -- eksklusif; kosong = masih berlaku
    note            VARCHAR(255),
    created_by      VARCHAR(64)  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_franchise_agreements_royalty CHECK (royalty_percent BETWEEN 0 AND 100),
    CONSTRAINT ck_franchise_agreements_dates CHECK (ends_on IS NULL OR ends_on > starts_on)
);
CREATE UNIQUE INDEX uk_franchise_agreements_open ON franchise_agreements (location_id) WHERE ends_on IS NULL;
CREATE INDEX idx_franchise_agreements_place ON franchise_agreements (location_id, starts_on DESC);
