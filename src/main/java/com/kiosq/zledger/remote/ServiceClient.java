package com.kiosq.zledger.remote;

import com.kiosq.zledger.infrastructure.CorrelationIdFilter;
import com.kiosq.zledger.infrastructure.IdempotencyRejectedException;
import com.kiosq.zledger.infrastructure.InsufficientBalanceException;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.ServiceUnavailableException;
import com.kiosq.zledger.infrastructure.exception.ApiErrorCodes;
import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.inventory.InsufficientStockException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Panggilan ke satu service lain: token service, batas waktu, circuit breaker, dan kesalahan yang diterjemahkan kembali
 * ke exception asalnya. Tidak pernah mengulang sendiri; itu keputusan saga.
 */
@Slf4j
class ServiceClient {

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(1);

    private final String target;
    private final String caller;
    private final Duration timeout;
    private final JwtService tokens;
    private final ObjectMapper json;
    private final CircuitBreaker breaker;
    private final HttpServiceProxyFactory proxies;

    ServiceClient(String target, String url, String caller, Duration timeout, RestClient.Builder http,
                  JwtService tokens, ObjectMapper json) {
        this.target = target;
        this.caller = caller;
        this.timeout = timeout;
        this.tokens = tokens;
        this.json = json;
        this.breaker = CircuitBreaker.of(target, CircuitBreakerConfig.custom()
                .slidingWindowSize(20).minimumNumberOfCalls(10).failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(10))
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .permittedNumberOfCallsInHalfOpenState(3).build());
        breaker.getEventPublisher().onStateTransition(event ->
                log.warn("Circuit breaker {}: {}", target, event.getStateTransition()));
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT_TIMEOUT).build());
        requests.setReadTimeout(timeout);
        this.proxies = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(http.baseUrl(url)
                .requestFactory(requests).requestInterceptor(this::send)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
                    throw translate(response.getStatusCode().value(), response.getBody().readAllBytes());
                }).build())).build();
    }

    <T> T proxy(Class<T> port) {
        return proxies.createClient(port);
    }

    CircuitBreaker breaker() {
        return breaker;
    }

    private ClientHttpResponse send(HttpRequest request, byte[] body, ClientHttpRequestExecution execution) {
        request.getHeaders().setBearerAuth(tokens.generateServiceToken(caller));
        request.getHeaders().set(InternalApi.DEADLINE, String.valueOf(System.currentTimeMillis() + timeout.toMillis()));
        String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
        if (correlationId != null) {
            request.getHeaders().set(CorrelationIdFilter.HEADER, correlationId);
        }
        try {
            breaker.acquirePermission();
        } catch (CallNotPermittedException ex) {
            throw unavailable(false, ex);
        }
        long started = System.nanoTime();
        try {
            ClientHttpResponse response = execution.execute(request, body);
            if (response.getStatusCode().is5xxServerError()) {
                breaker.onError(System.nanoTime() - started, TimeUnit.NANOSECONDS,
                        new IOException("HTTP " + response.getStatusCode().value()));
            } else {
                breaker.onSuccess(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            }
            return response;
        } catch (IOException ex) {
            breaker.onError(System.nanoTime() - started, TimeUnit.NANOSECONDS, ex);
            throw unavailable(!neverConnected(ex), ex);
        }
    }

    private static boolean neverConnected(Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private ServiceUnavailableException unavailable(boolean maybeDone, Throwable cause) {
        log.warn("Service {} tidak menjawab: {}", target, String.valueOf(cause));
        return new ServiceUnavailableException("Sebagian layanan sedang tidak tersedia. Coba lagi sebentar lagi",
                maybeDone, cause);
    }

    private RuntimeException translate(int status, byte[] body) {
        if (status >= 500) {
            return unavailable(true, new IOException("HTTP " + status));
        }
        if (status == 401 || status == 403) {
            // Salah konfigurasi antar service, bukan salah pengguna.
            return unavailable(false, new IOException("Token service ditolak, HTTP " + status));
        }
        JsonNode problem;
        try {
            problem = json.readTree(body);
        } catch (JacksonException ex) {
            return unavailable(true, ex);
        }
        String detail = problem.path("detail").asString("Permintaan ditolak");
        return switch (problem.path("errorCode").asString("")) {
            case ApiErrorCodes.STOCK_INSUFFICIENT -> new InsufficientStockException(
                    problem.path("errors").path(0).asString(""), problem.path("errors").path(1).asInt(0));
            case ApiErrorCodes.BALANCE_INSUFFICIENT -> new InsufficientBalanceException(detail);
            case ApiErrorCodes.IDEMPOTENCY_REJECTED -> new IdempotencyRejectedException(detail);
            case ApiErrorCodes.NOT_FOUND -> new EntityNotFoundException(detail);
            case ApiErrorCodes.CONFLICT -> new ResourceConflictException(detail);
            case ApiErrorCodes.INVALID_REQUEST -> new IllegalArgumentException(detail);
            default -> new ResponseStatusException(HttpStatusCode.valueOf(status), detail);
        };
    }
}
