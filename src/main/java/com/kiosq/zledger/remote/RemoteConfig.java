package com.kiosq.zledger.remote;

import com.kiosq.zledger.catalog.CatalogItems;
import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.inventory.OrderStock;
import com.kiosq.zledger.service.CouponPort;
import com.kiosq.zledger.service.LocationPort;
import com.kiosq.zledger.service.OrderLedger;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;

/**
 * Port modul yang dijalankan service lain. Pemakainya tidak tahu bedanya selain {@code ServiceUnavailableException}.
 */
final class RemoteConfig {

    private RemoteConfig() {
    }

    @Configuration
    @Profile("order")
    static class ForOrder {

        @Bean
        ServiceClient ledgerClient(@Value("${app.services.ledger}") String url,
                                   @Value("${app.services.timeout:3s}") Duration timeout, RestClient.Builder http,
                                   JwtService tokens, ObjectMapper json, MeterRegistry meters) {
            return client("ledger", url, "order", timeout, http, tokens, json, meters);
        }

        @Bean
        ServiceClient inventoryClient(@Value("${app.services.inventory}") String url,
                                      @Value("${app.services.timeout:3s}") Duration timeout, RestClient.Builder http,
                                      JwtService tokens, ObjectMapper json, MeterRegistry meters) {
            return client("inventory", url, "order", timeout, http, tokens, json, meters);
        }

        @Bean
        LocationPort locationPort(ServiceClient ledgerClient) {
            return new CachedLocations(ledgerClient.proxy(LocationPort.class));
        }

        @Bean
        CouponPort couponPort(ServiceClient ledgerClient) {
            return ledgerClient.proxy(CouponPort.class);
        }

        @Bean
        OrderLedger orderLedger(ServiceClient ledgerClient) {
            return ledgerClient.proxy(OrderLedger.class);
        }

        @Bean
        OrderStock orderStock(ServiceClient inventoryClient) {
            return inventoryClient.proxy(OrderStock.class);
        }
    }

    @Configuration
    @Profile("inventory")
    static class ForInventory {

        @Bean
        ServiceClient ledgerClient(@Value("${app.services.ledger}") String url,
                                   @Value("${app.services.timeout:3s}") Duration timeout, RestClient.Builder http,
                                   JwtService tokens, ObjectMapper json, MeterRegistry meters) {
            return client("ledger", url, "inventory", timeout, http, tokens, json, meters);
        }

        @Bean
        ServiceClient orderClient(@Value("${app.services.order}") String url,
                                  @Value("${app.services.timeout:3s}") Duration timeout, RestClient.Builder http,
                                  JwtService tokens, ObjectMapper json, MeterRegistry meters) {
            return client("order", url, "inventory", timeout, http, tokens, json, meters);
        }

        @Bean
        LocationPort locationPort(ServiceClient ledgerClient) {
            return new CachedLocations(ledgerClient.proxy(LocationPort.class));
        }

        @Bean
        CatalogItems catalogItems(ServiceClient orderClient) {
            return orderClient.proxy(CatalogItems.class);
        }

        @Bean
        OrderStock.OrderNumbers orderNumbers(ServiceClient orderClient) {
            return orderClient.proxy(OrderStock.OrderNumbers.class);
        }
    }

    private static ServiceClient client(String target, String url, String caller, Duration timeout,
                                        RestClient.Builder http, JwtService tokens, ObjectMapper json,
                                        MeterRegistry meters) {
        ServiceClient client = new ServiceClient(target, url, caller, timeout, http, tokens, json);
        Gauge.builder("finledger.circuit.open", client.breaker(),
                        breaker -> breaker.getState() == CircuitBreaker.State.OPEN ? 1 : 0)
                .description("1 selama panggilan ke service ini dihentikan sementara")
                .tag("target", target).register(meters);
        return client;
    }
}
