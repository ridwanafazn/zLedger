package com.kiosq.zledger.infrastructure.kafka;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Menyalakan consumer setelah aplikasi hidup dan mencoba lagi selama Kafka belum ada.
 * <p>
 * Kafka bersifat opsional di {@code deploy/compose.yaml}. Bila nama host-nya tidak dikenal,
 * {@code KafkaConsumer} gagal dibuat; tanpa class ini kegagalan itu mematikan seluruh aplikasi.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KafkaListenerStarter {

    private final KafkaListenerEndpointRegistry registry;

    @Scheduled(fixedDelayString = "${app.kafka.listener-retry-ms:30000}")
    public void startStoppedListeners() {
        for (MessageListenerContainer container : registry.getListenerContainers()) {
            if (container.isRunning()) {
                continue;
            }
            try {
                container.start();
                log.info("Consumer Kafka {} dinyalakan", container.getListenerId());
            } catch (RuntimeException ex) {
                // Container menandai diri "running" sebelum consumer-nya jadi; matikan agar dicoba lagi.
                container.stop();
                Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                log.warn("Kafka belum tersedia, consumer {} dicoba lagi nanti: {}",
                        container.getListenerId(), cause.getMessage());
            }
        }
    }
}
