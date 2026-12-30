package com.kiosq.zledger.infrastructure.outbox;

import com.kiosq.zledger.infrastructure.tracing.TraceParent;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Menulis event ke tabel outbox <b>dalam transaksi bisnis yang sama</b>.
 * <p>
 * Propagasi {@code MANDATORY} memastikan {@code enqueue} tidak pernah dipanggil
 * di luar transaksi — jika dipanggil tanpa transaksi, akan melempar exception
 * sehingga atomicity ledger + outbox terjaga.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OutboxService {

    private final OutboxStore store;
    private final ObjectMapper objectMapper;
    private final TraceParent traceParent;

    /** Event versi 1. Versinya naik hanya bila pembaca lama tidak lagi bisa memahaminya (docs/events). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(String topic, String aggregateType, String aggregateId, String eventType, Object payload) {
        store.insert(topic, aggregateType, aggregateId, eventType, 1, serialize(payload), traceParent.current());
        log.debug("Event outbox didaftarkan: type={}, aggregateId={}", eventType, aggregateId);
    }

    private String serialize(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Gagal menyerialkan payload outbox", ex);
        }
    }
}
