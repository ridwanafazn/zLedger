package com.kiosq.zledger.catalog;

import co.elastic.clients.transport.rest5_client.low_level.Rest5ClientBuilder;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.core5.util.Timeout;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.elasticsearch.autoconfigure.Rest5ClientBuilderCustomizer;
import org.springframework.stereotype.Component;

/**
 * Batas menunggu jawaban Elasticsearch. {@code spring.elasticsearch.socket-timeout} tidak cukup: server yang membeku
 * dengan koneksi masih terbuka tetap ditunggu tanpa batas.
 */
@Component
@ConditionalOnProperty(name = "app.search.enabled", havingValue = "true")
class SearchTimeout implements Rest5ClientBuilderCustomizer {

    private static final Timeout LIMIT = Timeout.ofSeconds(3);

    @Override
    public void customize(Rest5ClientBuilder builder) {
        // Hanya batas waktunya yang diubah.
    }

    @Override
    public void customize(RequestConfig.Builder request) {
        request.setResponseTimeout(LIMIT).setConnectionRequestTimeout(LIMIT);
    }
}
