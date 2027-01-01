package com.kiosq.zledger.infrastructure.outbox;

import com.kiosq.zledger.domain.events.PointsAwardedEvent;
import com.kiosq.zledger.infrastructure.tracing.TraceParent;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Mengirim event {@code PENDING} dari outbox ke topik Kafka masing-masing.
 * <p>
 * Event satu kunci dikirim berurutan; event kunci lain dikirim bersamaan. Aman dijalankan
 * beberapa instance sekaligus karena baris yang sedang dikirim terkunci.
 * <p>
 * Setelah {@code max-attempts} kegagalan status menjadi {@code FAILED}, lalu dijadwalkan ulang
 * berkala. Pengiriman bersifat <b>at-least-once</b>; consumer harus idempoten.
 */
@Component
@Slf4j
public class OutboxRelay {

    /** Batas putaran per jadwal, supaya antrean panjang tidak menahan jadwal lain. */
    private static final int MAX_BATCHES = 20;
    private static final int BATCH_SIZE = 50;

    private final OutboxStore store;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate transaction;
    private final int maxAttempts;

    public OutboxRelay(OutboxStore store,
                       KafkaTemplate<String, String> kafkaTemplate,
                       PlatformTransactionManager transactionManager,
                       @Value("${app.outbox.max-attempts:5}") int maxAttempts) {
        this.store = store;
        this.kafkaTemplate = kafkaTemplate;
        this.transaction = new TransactionTemplate(transactionManager);
        this.maxAttempts = maxAttempts;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:2000}")
    public void publishPendingEvents() {
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            if (!Boolean.TRUE.equals(transaction.execute(status -> publishBatch()))) {
                return;
            }
        }
    }

    /** @return {@code true} bila semua terkirim dan mungkin masih ada event berikutnya */
    private boolean publishBatch() {
        List<OutboxStore.Message> events = store.claimPending(BATCH_SIZE);
        List<UUID> published = new ArrayList<>();
        Map<OutboxStore.Message, CompletableFuture<?>> sending = new LinkedHashMap<>();
        boolean healthy = true;
        for (OutboxStore.Message event : events) {
            try {
                sending.put(event, kafkaTemplate.send(message(event)));
            } catch (RuntimeException ex) {
                // Kemungkinan besar broker mati: sisanya menunggu putaran berikutnya.
                fail(event, ex);
                healthy = false;
                break;
            }
        }
        for (Map.Entry<OutboxStore.Message, CompletableFuture<?>> entry : sending.entrySet()) {
            OutboxStore.Message event = entry.getKey();
            try {
                entry.getValue().get(15, TimeUnit.SECONDS);
                published.add(event.id());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                fail(event, ex);
                healthy = false;
            } catch (Exception ex) {
                fail(event, ex);
                healthy = false;
            }
        }
        store.published(published);
        return healthy && !events.isEmpty();
    }

    @Scheduled(initialDelayString = "${app.outbox.requeue-interval-ms:300000}",
            fixedDelayString = "${app.outbox.requeue-interval-ms:300000}")
    @Transactional
    public void requeueFailedEvents() {
        int requeued = store.requeueFailed();
        if (requeued > 0) {
            log.info("{} event outbox yang gagal dijadwalkan ulang", requeued);
        }
    }

    private void fail(OutboxStore.Message event, Exception ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        String message = String.valueOf(cause.getMessage());
        int attempts = event.attempts() + 1;
        store.failed(event.id(), attempts, message.length() <= 500 ? message : message.substring(0, 500),
                attempts >= maxAttempts);
        log.warn("Gagal publikasi outbox {} (attempt {}): {}", event.id(), attempts, message);
    }

    /** Jenis dan versinya ikut di header, supaya pembaca bisa memilih tanpa membuka isinya. */
    private static ProducerRecord<String, String> message(OutboxStore.Message event) {
        // Versi sebelum V12 hanya mengenal satu topik dan tidak mengisi kolomnya.
        ProducerRecord<String, String> message = new ProducerRecord<>(
                event.topic() == null ? PointsAwardedEvent.TOPIC : event.topic(),
                event.key() == null ? event.aggregateId() : event.key(), event.payload());
        header(message, "event-type", event.type());
        header(message, "event-version", String.valueOf(event.version()));
        if (event.traceParent() != null) {
            header(message, TraceParent.HEADER, event.traceParent());
        }
        return message;
    }

    private static void header(ProducerRecord<String, String> message, String name, String value) {
        message.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
