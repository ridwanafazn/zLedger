package com.kiosq.zledger.domain.entities;

import com.kiosq.zledger.domain.enums.OutboxStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Event domain yang ditulis di dalam transaksi bisnis dan dipublikasikan
 * secara asinkron oleh {@code OutboxRelay}.
 * <p>
 * Pola ini mencegah kehilangan event ketika Kafka tidak tersedia saat transaksi
 * commit (dual-write problem).
 */
@Entity
@Table(name = "outbox_events")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @EqualsAndHashCode.Include
    @Column(name = "id", columnDefinition = "UUID", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "aggregate_type", nullable = false, length = 64)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false, length = 64)
    private String aggregateId;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    /** Topik tujuan. Kosong hanya pada event yang ditulis versi sebelum V12. */
    @Column(name = "topic", length = 128)
    private String topic;

    /** Kunci partisi Kafka. Event dengan kunci sama dikirim berurutan. */
    @Column(name = "event_key", length = 64)
    private String eventKey;

    @Column(name = "event_version", nullable = false)
    @Builder.Default
    private short eventVersion = 1;

    /** Urutan tulis, diisi database. */
    @Column(name = "seq", insertable = false, updatable = false)
    private Long seq;

    @Column(name = "payload", nullable = false, columnDefinition = "TEXT")
    private String payload;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "status", nullable = false)
    @Builder.Default
    private OutboxStatus status = OutboxStatus.PENDING;

    @Column(name = "attempts", nullable = false)
    @Builder.Default
    private int attempts = 0;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "published_at")
    private LocalDateTime publishedAt;
}
