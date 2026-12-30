package com.kiosq.zledger.infrastructure.kafka;

import com.kiosq.zledger.infrastructure.metrics.FinLedgerMetrics;
import jakarta.persistence.EntityNotFoundException;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.orm.jpa.JpaObjectRetrievalFailureException;
import tools.jackson.core.JacksonException;

import java.util.HashMap;
import java.util.Map;

/**
 * Kafka membawa JSON sebagai teks biasa. Bentuk pesan tidak bergantung pada nama class Java,
 * jadi class boleh berpindah package tanpa membuat pesan lama tidak terbaca.
 */
@Configuration
public class KafkaConfig {

    static final int MAX_RETRIES = 5;

    @Value("${spring.kafka.bootstrap-servers:localhost:9092}")
    private String bootstrapServers;

    @Value("${spring.kafka.consumer.group-id:finledger-engine}")
    private String groupId;

    @Value("${app.kafka.retry-initial-ms:1000}")
    private long retryInitialMs;

    @Bean
    public ProducerFactory<String, String> producerFactory() {
        Map<String, Object> config = new HashMap<>();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        // Broker mati: gagal cepat, karena relay menunggu sambil memegang koneksi database.
        config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5000);
        config.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
        config.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10000);
        return new DefaultKafkaProducerFactory<>(config);
    }

    @Bean
    public KafkaTemplate<String, String> kafkaTemplate(ProducerFactory<String, String> producerFactory) {
        return new KafkaTemplate<>(producerFactory);
    }

    @Bean
    public ConsumerFactory<String, String> consumerFactory() {
        Map<String, Object> config = new HashMap<>();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        config.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        return new DefaultKafkaConsumerFactory<>(config);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory, DefaultErrorHandler kafkaErrorHandler) {
        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        // Meneruskan jejak dari header traceparent yang dikirim OutboxRelay.
        factory.getContainerProperties().setObservationEnabled(true);
        factory.setCommonErrorHandler(kafkaErrorHandler);
        // Dinyalakan KafkaListenerStarter: Kafka yang mati tidak boleh menggagalkan startup aplikasi.
        factory.setAutoStartup(false);
        return factory;
    }

    /**
     * Gangguan sementara dicoba ulang 5 kali (total sekitar 30 detik). Setelah itu, atau langsung
     * untuk event yang tidak mungkin berhasil, pesan dipindah ke topik {@code .dlt} supaya pesan
     * berikutnya tetap diproses. Admin bisa mengirimnya ulang lewat {@link DeadLetterService}.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate,
                                                 FinLedgerMetrics metrics) {
        DeadLetterPublishingRecoverer publisher = new DeadLetterPublishingRecoverer(kafkaTemplate,
                (message, ex) -> new TopicPartition(DeadLetterService.deadLetterTopic(message.topic()), -1));
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(MAX_RETRIES);
        backOff.setInitialInterval(retryInitialMs);
        backOff.setMultiplier(2);
        DefaultErrorHandler handler = new DefaultErrorHandler((message, ex) -> {
            publisher.accept(message, ex);
            metrics.messageDeadLettered(message.topic());
        }, backOff);
        handler.addNotRetryableExceptions(IllegalArgumentException.class, NullPointerException.class,
                JacksonException.class, EntityNotFoundException.class,
                JpaObjectRetrievalFailureException.class, InvalidDataAccessApiUsageException.class);
        handler.setCommitRecovered(true);
        return handler;
    }
}
