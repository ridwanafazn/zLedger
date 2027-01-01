-- F1.3 Outbox: tujuan per event dan urutan kirim per kunci.
ALTER TABLE outbox_events
    ADD COLUMN topic         VARCHAR(128),
    ADD COLUMN event_key     VARCHAR(64),
    ADD COLUMN event_version SMALLINT NOT NULL DEFAULT 1,
    ADD COLUMN seq           BIGINT GENERATED ALWAYS AS IDENTITY;

UPDATE outbox_events SET topic = 'loyalty-points-awarded', event_key = aggregate_id;

-- topic dan event_key belum NOT NULL: versi aplikasi sebelumnya belum mengisinya bila di-rollback.
CREATE INDEX idx_outbox_unpublished ON outbox_events (seq) WHERE status <> 'PUBLISHED';
CREATE INDEX idx_outbox_key_unpublished ON outbox_events (event_key, seq) WHERE status <> 'PUBLISHED';
