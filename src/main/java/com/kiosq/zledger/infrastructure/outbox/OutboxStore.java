package com.kiosq.zledger.infrastructure.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * SQL tabel outbox. Setiap service punya tabelnya sendiri, di PostgreSQL atau Oracle (ADR-015).
 */
@Repository
@RequiredArgsConstructor
class OutboxStore {

    /**
     * @param topic       kosong hanya pada event yang ditulis versi sebelum V12; begitu juga {@code key}
     * @param traceParent jejak W3C permintaan yang menulisnya, bila ada
     */
    record Message(UUID id, long seq, String topic, String key, String aggregateId, String type, int version,
                   String payload, String traceParent, int attempts) {
    }

    private final JdbcClient jdbc;

    void insert(String topic, String aggregateType, String key, String type, int version, String payload,
                String traceParent) {
        jdbc.sql("""
                INSERT INTO outbox_events (id, topic, event_key, aggregate_type, aggregate_id, event_type, event_version,
                                           payload, trace_parent, status, attempts, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 0, CURRENT_TIMESTAMP)
                """).params(UUID.randomUUID(), topic, key, aggregateType, key, type, version, payload, traceParent)
                .update();
    }

    /**
     * Mengunci event yang siap dikirim. {@code SKIP LOCKED} mencegah dua instance mengirim event yang sama, dan hanya
     * event tertua per kunci yang diambil supaya event berikutnya tidak pernah mendahuluinya.
     */
    List<Message> claimPending(int limit) {
        // Dua langkah: Oracle menolak pembatasan baris bersama FOR UPDATE. Statusnya diperiksa lagi saat mengunci.
        List<UUID> ids = jdbc.sql("""
                SELECT e.id FROM outbox_events e
                 WHERE e.status = 'PENDING'
                   AND NOT EXISTS (SELECT 1 FROM outbox_events o
                                    WHERE o.event_key = e.event_key
                                      AND o.status <> 'PUBLISHED'
                                      AND o.seq < e.seq)
                 ORDER BY e.seq FETCH FIRST :limit ROWS ONLY
                """).param("limit", limit).query((rs, n) -> rs.getObject(1, UUID.class)).list();
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT id, seq, topic, event_key AS key_text, aggregate_id, event_type, event_version, payload,
                       trace_parent, attempts
                  FROM outbox_events WHERE id IN (:ids) AND status = 'PENDING' FOR UPDATE SKIP LOCKED
                """).param("ids", ids).query((rs, n) -> new Message(rs.getObject("id", UUID.class), rs.getLong("seq"),
                rs.getString("topic"), rs.getString("key_text"), rs.getString("aggregate_id"),
                rs.getString("event_type"), rs.getInt("event_version"), rs.getString("payload"),
                rs.getString("trace_parent"), rs.getInt("attempts"))).list().stream()
                .sorted(Comparator.comparingLong(Message::seq)).toList();
    }

    void published(List<UUID> ids) {
        if (!ids.isEmpty()) {
            jdbc.sql("""
                    UPDATE outbox_events SET status = 'PUBLISHED', published_at = CURRENT_TIMESTAMP, last_error = NULL
                     WHERE id IN (:ids)
                    """).param("ids", ids).update();
        }
    }

    /** @param giveUp menunggu {@link #requeueFailed} */
    void failed(UUID id, int attempts, String error, boolean giveUp) {
        jdbc.sql("UPDATE outbox_events SET attempts = ?, last_error = ?"
                        + (giveUp ? ", status = 'FAILED'" : "") + " WHERE id = ?")
                .params(attempts, error, id).update();
    }

    int requeueFailed() {
        return jdbc.sql("UPDATE outbox_events SET status = 'PENDING', attempts = 0 WHERE status = 'FAILED'").update();
    }
}
