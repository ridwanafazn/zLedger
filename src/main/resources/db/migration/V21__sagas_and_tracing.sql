-- F5 Saga pesanan, langkah yang aman diulang, dan jejak permintaan di event (ADR-013, ADR-014).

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

-- Milik modul inventory: pekerjaan yang tidak punya tanda selesai lain, supaya tidak dijalankan dua kali.
CREATE TABLE stock_operations (
    operation  VARCHAR(32)  NOT NULL,
    source_id  VARCHAR(64)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT pk_stock_operations PRIMARY KEY (operation, source_id)
);

-- W3C traceparent dari permintaan yang menulis event ini.
ALTER TABLE outbox_events ADD COLUMN trace_parent VARCHAR(64);
