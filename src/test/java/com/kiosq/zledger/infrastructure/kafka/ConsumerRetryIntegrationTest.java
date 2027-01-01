package com.kiosq.zledger.infrastructure.kafka;

import com.kiosq.zledger.domain.events.PointsAwardedEvent;
import com.kiosq.zledger.infrastructure.metrics.FinLedgerMetrics;
import com.kiosq.zledger.service.LedgerService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Gangguan yang tidak kunjung pulih: 1 kiriman + 5 ulangan, lalu .dlt, dan antrean tetap berjalan.
 */
@SpringJUnitConfig
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@TestPropertySource(properties = "app.kafka.retry-initial-ms=10")
class ConsumerRetryIntegrationTest {

    @Configuration
    @EnableKafka
    @EnableScheduling
    @Import({KafkaConfig.class, KafkaListenerStarter.class, LoyaltyPointsConsumer.class,
            DeadLetterService.class, FinLedgerMetrics.class})
    static class Config {
        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    @MockitoBean
    private LedgerService ledgerService;
    @Autowired
    private KafkaTemplate<String, String> kafka;
    @Autowired
    private DeadLetterService deadLetters;
    @Autowired
    private MeterRegistry registry;

    @Test
    @DisplayName("Enam percobaan gagal: masuk .dlt, pesan berikutnya diproses, lalu kirim ulang berhasil")
    void retriesThenDeadLettersThenReplays() {
        UUID broken = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        when(ledgerService.awardPoints(broken)).thenThrow(new IllegalStateException("database mati"));
        when(ledgerService.awardPoints(next)).thenReturn(true);

        send(broken);
        send(next);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> verify(ledgerService).awardPoints(next));
        verify(ledgerService, times(6)).awardPoints(broken);
        assertThat(deadLetters.list().getFirst().waiting()).isEqualTo(1);
        assertThat(registry.counter("finledger.kafka.dead_lettered", "topic", PointsAwardedEvent.TOPIC).count())
                .isEqualTo(1);

        org.mockito.Mockito.doReturn(true).when(ledgerService).awardPoints(broken);
        var result = deadLetters.replay(PointsAwardedEvent.TOPIC);

        assertThat(result.replayed()).isEqualTo(1);
        assertThat(result.waiting()).isZero();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                verify(ledgerService, times(7)).awardPoints(broken));
    }

    private void send(UUID transactionId) {
        kafka.send(PointsAwardedEvent.TOPIC, transactionId.toString(),
                "{\"transactionId\":\"" + transactionId + "\"}").join();
    }
}
