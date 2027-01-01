package com.kiosq.zledger.remote;

import com.kiosq.zledger.FinLedgerEngineApplication;
import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.support.TestApi.Reply;
import com.kiosq.zledger.support.TestRedis;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Ledger, order, dan inventory sebagai tiga aplikasi dengan database masing-masing, disambung lewat {@link FaultProxy}.
 */
class SplitStack implements AutoCloseable {

    private static final Pattern ORDER = Pattern.compile("/(orders|store-orders|refunds|products|stores)\\b.*");
    private static final Pattern INVENTORY = Pattern.compile("/(stock|lots|recalls|stock-counts|purchase-orders|"
            + "suppliers|stock-transfers|replenishment|assets)\\b.*");

    private final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");
    private final EmbeddedKafkaKraftBroker kafka = new EmbeddedKafkaKraftBroker(1, 1);
    private final List<ConfigurableApplicationContext> apps = new ArrayList<>();
    private final HttpClient http = HttpClient.newHttpClient();
    private final int ledgerPort = freePort();
    private final int orderPort = freePort();
    private final int inventoryPort = freePort();

    final FaultProxy toLedger;
    final FaultProxy toInventory;
    final JdbcTemplate ledger;
    final JdbcTemplate order;
    final JdbcTemplate inventory;
    private final JwtService jwt;
    private final ObjectMapper json;

    /** @param inventoryDatabase {@code null} untuk PostgreSQL */
    SplitStack(JdbcDatabaseContainer<?> inventoryDatabase) {
        postgres.start();
        kafka.afterPropertiesSet();
        JdbcTemplate admin = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        admin.execute("CREATE DATABASE kiosq_order");
        admin.execute("CREATE DATABASE kiosq_inventory");
        int ledgerProxy = freePort();
        int inventoryProxy = freePort();
        toLedger = new FaultProxy(ledgerProxy, "http://localhost:" + ledgerPort);
        toInventory = new FaultProxy(inventoryProxy, "http://localhost:" + inventoryPort);

        ConfigurableApplicationContext ledgerApp = start("ledger", ledgerPort, database(postgres.getJdbcUrl()));
        ledger = ledgerApp.getBean(JdbcTemplate.class);
        jwt = ledgerApp.getBean(JwtService.class);
        json = ledgerApp.getBean(ObjectMapper.class);

        List<String> imported = List.of("--app.import.url=" + postgres.getJdbcUrl(),
                "--app.import.username=" + postgres.getUsername(), "--app.import.password=" + postgres.getPassword(),
                "--app.services.ledger=http://localhost:" + ledgerProxy);
        List<String> orderArgs = new ArrayList<>(imported);
        orderArgs.addAll(database(sibling("kiosq_order")));
        orderArgs.add("--app.services.inventory=http://localhost:" + inventoryProxy);
        order = start("order", orderPort, orderArgs).getBean(JdbcTemplate.class);

        List<String> inventoryArgs = new ArrayList<>(imported);
        inventoryArgs.add("--app.services.order=http://localhost:" + orderPort);
        if (inventoryDatabase == null) {
            inventoryArgs.addAll(database(sibling("kiosq_inventory")));
            inventoryArgs.add("--app.database=postgresql");
        } else {
            inventoryArgs.addAll(List.of("--app.database=oracle",
                    "--spring.datasource.url=" + inventoryDatabase.getJdbcUrl(),
                    "--spring.datasource.username=" + inventoryDatabase.getUsername(),
                    "--spring.datasource.password=" + inventoryDatabase.getPassword()));
        }
        inventory = start("inventory", inventoryPort, inventoryArgs).getBean(JdbcTemplate.class);
    }

    private String sibling(String name) {
        return "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + name;
    }

    private List<String> database(String url) {
        return List.of("--spring.datasource.url=" + url, "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword());
    }

    private ConfigurableApplicationContext start(String role, int port, List<String> arguments) {
        List<String> all = new ArrayList<>(arguments);
        TestRedis.settings().forEach((name, value) -> all.add("--" + name + "=" + value));
        Map.of("server.port", port, "management.server.port", 0,
                "spring.kafka.bootstrap-servers", kafka.getBrokersAsString(), "app.kafka.listener-retry-ms", 500,
                "app.outbox.poll-interval-ms", 200, "app.order.saga-interval-ms", 200,
                "app.order.expiry-interval-ms", 3_600_000, "spring.datasource.hikari.maximum-pool-size", 15,
                "logging.level.com.kiosq.zledger", "INFO").forEach((name, value) -> all.add("--" + name + "=" + value));
        ConfigurableApplicationContext app = new SpringApplicationBuilder(FinLedgerEngineApplication.class)
                .profiles(role).run(all.toArray(String[]::new));
        apps.add(app);
        return app;
    }

    Reply send(String user, String role, String method, String path, String body, String key) {
        return call(jwt.generateToken(user, List.of(role)), method, "/api/v1" + path, portOf(path), body, key);
    }

    Reply internal(String token, String path) {
        return call(token, "GET", path, ledgerPort, null, null);
    }

    String serviceToken() {
        return jwt.generateServiceToken("uji");
    }

    String userToken(String user, String role) {
        return jwt.generateToken(user, List.of(role));
    }

    private int portOf(String path) {
        return ORDER.matcher(path).matches() ? orderPort : INVENTORY.matcher(path).matches() ? inventoryPort : ledgerPort;
    }

    private Reply call(String token, String method, String path, int port, String body, String key) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body.replace('\'', '"')));
        if (key != null) {
            request.header("X-Idempotency-Key", key);
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Reply(response.statusCode(), json.readTree(response.body().isEmpty() ? "{}" : response.body()));
        } catch (IOException | InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Override
    public void close() {
        apps.reversed().forEach(ConfigurableApplicationContext::close);
        toLedger.close();
        toInventory.close();
        kafka.destroy();
        postgres.stop();
    }
}
