package com.kiosq.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Setiap path sampai ke service pemiliknya, dan service yang mati dijawab dengan problem+json.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class GatewayTest {

    private static final HttpServer LEDGER = service("ledger");
    private static final HttpServer ORDER = service("order");

    private final HttpClient http = HttpClient.newHttpClient();
    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("LEDGER_URL", () -> "http://localhost:" + LEDGER.getAddress().getPort());
        registry.add("ORDER_URL", () -> "http://localhost:" + ORDER.getAddress().getPort());
        registry.add("INVENTORY_URL", () -> "http://localhost:1");
    }

    private static HttpServer service(String name) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/", exchange -> {
                if (exchange.getRequestURI().getPath().endsWith("/ramai")) {
                    pause();
                }
                byte[] body = (name + " " + exchange.getRequestURI() + " "
                        + exchange.getRequestHeaders().getFirst("Authorization") + from(exchange)).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void pause() {
        try {
            Thread.sleep(300);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Hanya bila diminta, supaya uji lain tetap ringkas. */
    private static String from(HttpExchange exchange) {
        var headers = exchange.getRequestHeaders();
        return !exchange.getRequestURI().getPath().endsWith("/login") ? "" : " " + headers.get("X-Forwarded-For")
                + headers.get("X-Forwarded-Host") + headers.get("Forwarded");
    }

    @AfterAll
    static void stop() {
        LEDGER.stop(0);
        ORDER.stop(0);
    }

    @ParameterizedTest
    @CsvSource({
            "/api/v1/orders, order", "/api/v1/orders/1/pay, order", "/api/v1/products?q=beras, order",
            "/api/v1/store-orders, order", "/api/v1/refunds/1/approve, order", "/api/v1/auth/me, ledger",
            "/api/v1/ledger/transactions, ledger", "/api/v1/locations/search?type=STORE, ledger",
            "/api/v1/admin/outbox, ledger", "/api/v1/reconciliation/runs, ledger"})
    void routesToTheOwner(String path, String owner) throws Exception {
        HttpResponse<String> response = get(path);
        assertEquals(200, response.statusCode());
        assertEquals(owner + " " + path + " Bearer x", response.body());
    }

    @Test
    void stoppedServiceIsReportedAsProblem() throws Exception {
        for (String path : new String[]{"/api/v1/stock?locationId=1", "/api/v1/assets", "/api/v1/stock-counts/1"}) {
            HttpResponse<String> response = get(path);
            assertEquals(503, response.statusCode());
            assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElseThrow());
            assertTrue(response.body().contains("SERVICE_UNAVAILABLE"));
        }
    }

    @Test
    void busyServiceIsNotTreatedAsBroken() {
        var calls = IntStream.range(0, 200).mapToObj(i -> http.sendAsync(HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/ledger/ramai")).build(),
                HttpResponse.BodyHandlers.ofString())).toList();
        assertEquals(200, calls.stream().filter(call -> call.join().statusCode() == 200).count());
    }

    @Test
    void clientCannotFakeItsAddress() throws Exception {
        String body = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
                .header("Authorization", "x").header("X-Forwarded-For", "1.2.3.4").header("Forwarded", "for=1.2.3.4")
                .header("X-Forwarded-Host", "jahat.example").build(), HttpResponse.BodyHandlers.ofString()).body();
        assertTrue(body.matches(".* \\[[0-9a-f.:]+]\\[localhost:" + port + "]null"), body);
        assertFalse(body.contains("1.2.3.4"));
    }

    @Test
    void internalApiHasNoRoute() throws Exception {
        assertEquals(404, get("/internal/grants?username=admin").statusCode());
        assertEquals("ledger /v3/api-docs Bearer x", get("/docs/ledger").body());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer x").build(), HttpResponse.BodyHandlers.ofString());
    }
}
