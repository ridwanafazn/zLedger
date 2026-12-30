package com.kiosq.zledger.infrastructure.outbox;

import com.kiosq.zledger.domain.entities.OutboxEvent;
import com.kiosq.zledger.domain.enums.OutboxStatus;
import com.kiosq.zledger.repository.OutboxEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit test untuk {@link OutboxRelay}. Pembagian kerja antar relay diuji di RewardIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

    @Mock
    private OutboxEventRepository repository;
    @Mock
    private KafkaTemplate<String, String> kafka;
    @Mock
    private PlatformTransactionManager transactionManager;

    private OutboxRelay relay;

    @BeforeEach
    void setUp() {
        relay = new OutboxRelay(repository, kafka, transactionManager, 3);
    }

    @Test
    @DisplayName("Event terkirim ke topik dan kuncinya sendiri, lalu ditandai PUBLISHED")
    void successfulPublish_shouldMarkPublished() {
        OutboxEvent event = event("order-events", "order-1", 0);
        when(repository.claimPending()).thenReturn(List.of(event), List.of());
        when(kafka.send("order-events", "order-1", "{}")).thenReturn(CompletableFuture.completedFuture(null));

        relay.publishPendingEvents();

        assertThat(event.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(event.getPublishedAt()).isNotNull();
        assertThat(event.getLastError()).isNull();
    }

    @Test
    @DisplayName("Event dari versi sebelum V12 (tanpa topik dan kunci) tetap terkirim ke topik poin")
    void legacyEvent_shouldUsePointsTopic() {
        OutboxEvent event = event(null, null, 0);
        when(repository.claimPending()).thenReturn(List.of(event), List.of());
        when(kafka.send("loyalty-points-awarded", "agg", "{}")).thenReturn(CompletableFuture.completedFuture(null));

        relay.publishPendingEvents();

        assertThat(event.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
    }

    @Test
    @DisplayName("Satu event gagal: attempts naik dan event lain di kelompok yang sama tetap terkirim")
    void failedPublish_shouldRecordAttempt() {
        OutboxEvent failing = event("t", "a", 0);
        OutboxEvent fine = event("t", "b", 0);
        when(repository.claimPending()).thenReturn(List.of(failing, fine));
        when(kafka.send("t", "a", "{}")).thenReturn(
                CompletableFuture.failedFuture(new IllegalStateException("Kafka down")));
        when(kafka.send("t", "b", "{}")).thenReturn(CompletableFuture.completedFuture(null));

        relay.publishPendingEvents();

        assertThat(failing.getAttempts()).isEqualTo(1);
        assertThat(failing.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(failing.getLastError()).contains("Kafka down");
        assertThat(fine.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
    }

    @Test
    @DisplayName("Broker mati: berhenti di event pertama, dan FAILED setelah batas percobaan")
    void deadBroker_shouldStopAndEventuallyFail() {
        OutboxEvent first = event("t", "a", 2);
        OutboxEvent second = event("t", "b", 0);
        when(repository.claimPending()).thenReturn(List.of(first, second));
        when(kafka.send("t", "a", "{}")).thenThrow(new IllegalStateException("tanpa metadata"));

        relay.publishPendingEvents();

        assertThat(first.getAttempts()).isEqualTo(3);
        assertThat(first.getStatus()).isEqualTo(OutboxStatus.FAILED);
        assertThat(second.getAttempts()).isZero();
        verify(kafka, never()).send("t", "b", "{}");
        verify(repository).claimPending();
    }

    @Test
    @DisplayName("Tidak ada event PENDING: Kafka tidak disentuh")
    void noPendingEvents_shouldDoNothing() {
        when(repository.claimPending()).thenReturn(List.of());

        relay.publishPendingEvents();

        verifyNoInteractions(kafka);
        verify(repository).saveAll(any());
    }

    private static OutboxEvent event(String topic, String key, int attempts) {
        OutboxEvent event = OutboxEvent.builder()
                .topic(topic).eventKey(key)
                .aggregateType("ORDER").aggregateId("agg").eventType("X")
                .payload("{}").attempts(attempts)
                .build();
        event.setId(UUID.randomUUID());
        return event;
    }
}
