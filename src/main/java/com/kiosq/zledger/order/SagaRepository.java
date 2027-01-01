package com.kiosq.zledger.order;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * SQL saga pesanan. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class SagaRepository {

    private final JdbcClient jdbc;

    /** Pekerjaan pemulihan baru mengambilnya setelah permintaan yang memulainya pasti sudah berhenti menunggu. */
    void insert(Saga saga) {
        jdbc.sql("""
                INSERT INTO order_sagas (id, order_id, kind, payload, next_attempt_at)
                VALUES (?, ?, ?, ?, now() + interval '30 seconds')
                """).params(saga.id(), saga.orderId(), saga.kind().name(), saga.payload()).update();
    }

    Map<UUID, Saga.Kind> running(Collection<UUID> orderIds) {
        return jdbc.sql("SELECT order_id, kind FROM order_sagas WHERE status = 'RUNNING' AND order_id = ANY(?)")
                .param(orderIds.toArray(UUID[]::new))
                .query((rs, n) -> Map.entry(rs.getObject(1, UUID.class), Saga.Kind.valueOf(rs.getString(2))))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /** @return false bila sudah diselesaikan pihak lain */
    boolean finish(UUID id, Saga.Outcome outcome) {
        return jdbc.sql("UPDATE order_sagas SET status = ?, finished_at = now() WHERE id = ? AND status = 'RUNNING'")
                .params(outcome.name(), id).update() == 1;
    }

    void failed(UUID id, String error) {
        jdbc.sql("""
                UPDATE order_sagas SET last_error = ?, next_attempt_at = CASE WHEN attempts = 0
                       THEN now() + interval '10 seconds' ELSE next_attempt_at END
                 WHERE id = ? AND status = 'RUNNING'
                """).params(error.length() <= 500 ? error : error.substring(0, 500), id).update();
    }

    /** Mengambil yang sudah waktunya dicoba lagi. Jaraknya 30 detik, lalu berlipat dua sampai 16 menit. */
    List<Saga> claimDue(int limit) {
        return jdbc.sql("""
                UPDATE order_sagas SET attempts = attempts + 1,
                       next_attempt_at = now() + interval '30 seconds' * power(2, least(attempts, 5))
                 WHERE id IN (SELECT id FROM order_sagas WHERE status = 'RUNNING' AND next_attempt_at <= now()
                               ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING id, order_id, kind, payload, attempts
                """).param(limit).query(Saga.class).list();
    }
}
