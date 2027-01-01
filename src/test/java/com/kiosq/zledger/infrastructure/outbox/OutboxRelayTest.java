package com.kiosq.zledger.infrastructure.outbox;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit test untuk {@link OutboxRelay}. Pembagian kerja antar relay diuji di RewardIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

    private static final String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Mock
    private OutboxStore store;
    @Mock
    private KafkaTemplate<String, String> kafka;
    @Mock
    private PlatformTransactionManager transactionManager;

    private OutboxRelay relay;

    @BeforeEach
    void setUp() {
        relay = new OutboxRelay(store, kafka, transactionManager, 3);
    }

    @Test
    @DisplayName("Event terkirim ke topik dan kuncinya sendiri, dengan jenis, versi, dan jejak di header")
    void successfulPublish_shouldMarkPublished() {
        OutboxStore.Message event = event("order-events", "order-1", 0);
        when(store.claimPending(anyInt())).thenReturn(List.of(event), List.of());
        when(kafka.send(to("order-1"))).thenReturn(CompletableFuture.completedFuture(null));

        relay.publishPendingEvents();

        verify(store).published(List.of(event.id()));
        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.captor();
        verify(kafka).send(sent.capture());
        assertThat(sent.getValue().topic()).isEqualTo("order-events");
        assertThat(sent.getValue().value()).isEqualTo("{}");
        assertThat(header(sent.getValue(), "event-type")).isEqualTo("X");
        assertThat(header(sent.getValue(), "event-version")).isEqualTo("1");
        assertThat(header(sent.getValue(), "traceparent")).isEqualTo(TRACE);
    }

    @Test
    @DisplayName("Event dari versi sebelum V12 (tanpa topik dan kunci) tetap terkirim ke topik poin")
    void legacyEvent_shouldUsePointsTopic() {
        OutboxStore.Message event = event(null, null, 0);
        when(store.claimPending(anyInt())).thenReturn(List.of(event), List.of());
        when(kafka.send(argThat((ProducerRecord<String, String> message) -> message != null
                && message.topic().equals("loyalty-points-awarded") && message.key().equals("agg"))))
                .thenReturn(CompletableFuture.completedFuture(null));

        relay.publishPendingEvents();

        verify(store).published(List.of(event.id()));
    }

    @Test
    @DisplayName("Satu event gagal: attempts naik dan event lain di kelompok yang sama tetap terkirim")
    void failedPublish_shouldRecordAttempt() {
        OutboxStore.Message failing = event("t", "a", 0);
        OutboxStore.Message fine = event("t", "b", 0);
        when(store.claimPending(anyInt())).thenReturn(List.of(failing, fine));
        doReturn(CompletableFuture.failedFuture(new IllegalStateException("Kafka down"))).when(kafka).send(to("a"));
        doReturn(CompletableFuture.completedFuture(null)).when(kafka).send(to("b"));

        relay.publishPendingEvents();

        verify(store).failed(failing.id(), 1, "Kafka down", false);
        verify(store).published(List.of(fine.id()));
    }

    @Test
    @DisplayName("Broker mati: berhenti di event pertama, dan menyerah setelah batas percobaan")
    void deadBroker_shouldStopAndEventuallyFail() {
        OutboxStore.Message first = event("t", "a", 2);
        OutboxStore.Message second = event("t", "b", 0);
        when(store.claimPending(anyInt())).thenReturn(List.of(first, second));
        when(kafka.send(to("a"))).thenThrow(new IllegalStateException("tanpa metadata"));

        relay.publishPendingEvents();

        verify(store).failed(first.id(), 3, "tanpa metadata", true);
        verify(store).published(List.of());
        verify(kafka, never()).send(to("b"));
        verify(store).claimPending(anyInt());
    }

    @Test
    @DisplayName("Tidak ada event PENDING: Kafka tidak disentuh")
    void noPendingEvents_shouldDoNothing() {
        when(store.claimPending(anyInt())).thenReturn(List.of());

        relay.publishPendingEvents();

        verifyNoInteractions(kafka);
    }

    private static ProducerRecord<String, String> to(String key) {
        return argThat(message -> message != null && key.equals(message.key()));
    }

    private static String header(ProducerRecord<String, String> message, String name) {
        return new String(message.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }

    private static OutboxStore.Message event(String topic, String key, int attempts) {
        return new OutboxStore.Message(UUID.randomUUID(), 1, topic, key, "agg", "X", 1, "{}", TRACE, attempts);
    }
}
