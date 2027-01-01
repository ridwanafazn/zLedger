package com.kiosq.zledger.infrastructure.kafka;

import com.kiosq.zledger.domain.events.PointsAwardedEvent;
import com.kiosq.zledger.domain.events.ProductChangedEvent;
import com.kiosq.zledger.domain.events.StockMovedEvent;
import com.kiosq.zledger.dto.DeadLetterResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Menghitung dan mengirim ulang pesan di topik {@code .dlt}.
 * <p>
 * Posisi baca disimpan sebagai offset consumer group {@code <group>-dlt}, jadi pesan yang sudah
 * dikirim ulang tidak terhitung lagi. Bila dua admin menekan bersamaan pesan bisa terkirim dua
 * kali; itu aman karena semua consumer idempoten.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DeadLetterService {

    /** Topik yang punya consumer di aplikasi ini. */
    static final List<String> TOPICS = List.of(PointsAwardedEvent.TOPIC, StockMovedEvent.TOPIC,
            ProductChangedEvent.TOPIC);

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final ConsumerFactory<String, String> consumerFactory;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Value("${spring.kafka.consumer.group-id:finledger-engine}")
    private String groupId;

    public static String deadLetterTopic(String topic) {
        return topic + ".dlt";
    }

    public List<DeadLetterResponse> list() {
        return withConsumer(consumer -> TOPICS.stream()
                .map(topic -> new DeadLetterResponse(topic, waiting(consumer, topic), 0))
                .toList());
    }

    public DeadLetterResponse replay(String topic) {
        if (!TOPICS.contains(topic)) {
            throw new IllegalArgumentException("Topik tidak dikenal: " + topic + ". Pilihan: " + TOPICS);
        }
        return withConsumer(consumer -> {
            int replayed = drain(consumer, topic);
            log.info("{} pesan dari {} dikirim ulang", replayed, deadLetterTopic(topic));
            return new DeadLetterResponse(topic, waiting(consumer, topic), replayed);
        });
    }

    private int drain(Consumer<String, String> consumer, String topic) {
        Set<TopicPartition> partitions = partitions(consumer, topic);
        // Berhenti di posisi akhir saat ini: pesan yang gagal lagi masuk ke belakang antrean.
        Map<TopicPartition, Long> ends = consumer.endOffsets(partitions, TIMEOUT);
        Map<TopicPartition, Long> starts = positions(consumer, partitions);
        Set<TopicPartition> unread = partitions.stream()
                .filter(partition -> starts.get(partition) < ends.get(partition))
                .collect(Collectors.toCollection(HashSet::new));
        consumer.assign(Set.copyOf(unread));
        unread.forEach(partition -> consumer.seek(partition, starts.get(partition)));

        int replayed = 0;
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!unread.isEmpty() && System.nanoTime() < deadline) {
            for (ConsumerRecord<String, String> message : consumer.poll(Duration.ofSeconds(1))) {
                TopicPartition partition = new TopicPartition(message.topic(), message.partition());
                if (message.offset() >= ends.get(partition)) {
                    continue;
                }
                send(topic, message);
                consumer.commitSync(Map.of(partition, new OffsetAndMetadata(message.offset() + 1)), TIMEOUT);
                replayed++;
            }
            unread.removeIf(partition -> consumer.position(partition, TIMEOUT) >= ends.get(partition));
        }
        return replayed;
    }

    private void send(String topic, ConsumerRecord<String, String> message) {
        try {
            kafkaTemplate.send(topic, message.key(), message.value()).get(15, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new KafkaException(ex);
        } catch (ExecutionException | TimeoutException ex) {
            throw new KafkaException(ex);
        }
    }

    private long waiting(Consumer<String, String> consumer, String topic) {
        Set<TopicPartition> partitions = partitions(consumer, topic);
        Map<TopicPartition, Long> positions = positions(consumer, partitions);
        return consumer.endOffsets(partitions, TIMEOUT).entrySet().stream()
                .mapToLong(end -> end.getValue() - positions.get(end.getKey()))
                .sum();
    }

    /** Topik .dlt baru ada setelah pesan pertama gagal. */
    private Set<TopicPartition> partitions(Consumer<String, String> consumer, String topic) {
        String deadLetters = deadLetterTopic(topic);
        return consumer.listTopics(TIMEOUT).getOrDefault(deadLetters, List.of()).stream()
                .map(info -> new TopicPartition(deadLetters, info.partition()))
                .collect(Collectors.toSet());
    }

    private Map<TopicPartition, Long> positions(Consumer<String, String> consumer, Set<TopicPartition> partitions) {
        Map<TopicPartition, Long> beginnings = consumer.beginningOffsets(partitions, TIMEOUT);
        Map<TopicPartition, OffsetAndMetadata> committed = consumer.committed(partitions, TIMEOUT);
        return partitions.stream().collect(Collectors.toMap(Function.identity(), partition -> {
            OffsetAndMetadata offset = committed.get(partition);
            long beginning = beginnings.get(partition);
            // Pesan yang melewati masa simpan Kafka sudah terhapus.
            return offset == null ? beginning : Math.max(offset.offset(), beginning);
        }));
    }

    private <T> T withConsumer(Function<Consumer<String, String>, T> work) {
        try (Consumer<String, String> consumer = consumerFactory.createConsumer(groupId + "-dlt", null)) {
            return work.apply(consumer);
        } catch (KafkaException ex) {
            log.warn("Kafka tidak bisa dihubungi: {}", ex.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Kafka sedang tidak tersedia", ex);
        }
    }
}
