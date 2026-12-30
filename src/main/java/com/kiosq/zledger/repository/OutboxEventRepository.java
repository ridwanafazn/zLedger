package com.kiosq.zledger.repository;

import com.kiosq.zledger.domain.entities.OutboxEvent;
import com.kiosq.zledger.domain.enums.OutboxStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

/**
 * Repository untuk {@link OutboxEvent}.
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Mengunci event yang siap dikirim. {@code SKIP LOCKED} membagi kerja antar instance, dan hanya
     * event tertua per kunci yang diambil supaya event berikutnya tidak pernah mendahuluinya.
     */
    @Query(value = """
            SELECT * FROM outbox_events e
             WHERE e.status = 'PENDING'
               AND NOT EXISTS (SELECT 1 FROM outbox_events o
                                WHERE o.event_key = e.event_key
                                  AND o.status <> 'PUBLISHED'
                                  AND o.seq < e.seq)
             ORDER BY e.seq
             LIMIT 50
               FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> claimPending();

    Page<OutboxEvent> findByStatus(OutboxStatus status, Pageable pageable);

    long countByStatus(OutboxStatus status);

    @Modifying
    @Query("update OutboxEvent e set e.status = :to, e.attempts = 0 where e.status = :from")
    int requeue(@Param("from") OutboxStatus from, @Param("to") OutboxStatus to);
}
