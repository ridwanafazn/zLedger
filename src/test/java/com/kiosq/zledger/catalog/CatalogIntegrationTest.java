package com.kiosq.zledger.catalog;

import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.support.TestRedis;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Katalog, lokasi, dan ketersediaan lewat API, dengan database dan Redis sungguhan.
 */
@Testcontainers
@SpringBootTest(properties = "app.outbox.poll-interval-ms=3600000")
@AutoConfigureMockMvc
class CatalogIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;

    @Test
    @DisplayName("Rak toko pertama langsung terisi setelah migrasi, dan paket mengikuti stok isinya")
    void firstStoreIsStockedByMigration() throws Exception {
        UUID store = jdbc.queryForObject("SELECT id FROM locations WHERE code = 'toko-001'", UUID.class);
        call("CUSTOMER", "GET", "/products?category=Sembako&locationId=" + store, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].sku").value(contains(
                        "beras-pandan-5kg", "minyak-goreng-2l", "telur-ayam-1kg", "paket-sarapan")))
                .andExpect(jsonPath("$.content[1].price").value(38500))
                .andExpect(jsonPath("$.content[0].availability").value("AVAILABLE"));
        call("CUSTOMER", "GET", "/products/paket-sarapan?locationId=" + store, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("BUNDLE"))
                .andExpect(jsonPath("$.availability").value("AVAILABLE"))
                .andExpect(jsonPath("$.components.length()").value(3));
    }

    @Test
    @DisplayName("Toko baru: rak kosong, lalu hanya menampilkan barang yang diisi, dan paket bila isinya lengkap")
    void shelfFollowsTheStore() throws Exception {
        String a = product(12_000);
        String b = product(8_000);
        String bundle = sku();
        call("PROCUREMENT", "POST", "/products", """
                {"sku":"%s","name":"Paket %s","category":"Sembako","unit":"2 barang","price":19000,
                 "components":[{"sku":"%s","quantity":1},{"sku":"%s","quantity":6}]}""".formatted(bundle, bundle, a, b))
                .andExpect(status().isCreated());
        JsonNode store = store("Toko " + a);
        String shelf = "/products?locationId=" + store.get("id").asString();
        assertThat(store.get("merchantId").asString()).isEqualTo("store-" + store.get("code").asString());

        call("CUSTOMER", "GET", shelf, null).andExpect(jsonPath("$.content").isEmpty());
        open(store, a, 5);
        call("CUSTOMER", "GET", shelf, null).andExpect(jsonPath("$.content[*].sku").value(contains(a)))
                .andExpect(jsonPath("$.content[0].availability").value("LOW"));
        // 5 potong tidak cukup untuk satu paket berisi 6.
        open(store, b, 5);
        call("CUSTOMER", "GET", shelf + "&q=" + bundle, null)
                .andExpect(jsonPath("$.content[0].availability").value("OUT"));

        call("CUSTOMER", "GET", "/products/" + a + "/availability", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].location.name").value("Toko " + a))
                .andExpect(jsonPath("$.content[0].availability").value("LOW"));
        call("CUSTOMER", "GET", "/products/" + a + "/availability?q=tidak-ada", null)
                .andExpect(jsonPath("$.content").isEmpty());
    }

    @Test
    @DisplayName("Harga baru langsung terlihat walau daftar dan detail sudah di-cache; perubahan basi ditolak")
    void updatesInvalidateTheCache() throws Exception {
        String sku = product(10_000);
        String list = "/products";
        for (int i = 0; i < 2; i++) {
            call("CUSTOMER", "GET", "/products/" + sku, null).andExpect(jsonPath("$.price").value(10000));
            call("CUSTOMER", "GET", list, null).andExpect(jsonPath("$.content[*].sku").value(hasItem(sku)));
        }
        assertThat(redis.keys("finledger:catalog:*:sku:" + sku)).hasSize(1);

        call("PROCUREMENT", "PATCH", "/products/" + sku, "{\"version\":0,\"price\":11500}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        call("CUSTOMER", "GET", "/products/" + sku, null).andExpect(jsonPath("$.price").value(11500));
        call("PROCUREMENT", "PATCH", "/products/" + sku, "{\"version\":0,\"price\":9000}")
                .andExpect(status().isConflict());

        call("PROCUREMENT", "PATCH", "/products/" + sku, "{\"version\":1,\"status\":\"INACTIVE\"}")
                .andExpect(status().isOk());
        call("CUSTOMER", "GET", list, null).andExpect(jsonPath("$.content[*].sku").value(not(hasItem(sku))));
        call("CUSTOMER", "GET", "/products/" + sku, null).andExpect(status().isNotFound());
        call("PROCUREMENT", "GET", "/products/" + sku, null).andExpect(status().isOk());
        call("PROCUREMENT", "GET", "/products?status=INACTIVE&q=" + sku, null)
                .andExpect(jsonPath("$.content.length()").value(1));
    }

    @Test
    @DisplayName("Isi cache yang rusak dianggap tidak ada")
    void corruptCacheIsIgnored() throws Exception {
        String sku = product(10_000);
        String generation = redis.opsForValue().get(CatalogCache.GENERATION);
        redis.opsForValue().set("finledger:catalog:" + generation + ":sku:" + sku, "{rusak");
        call("CUSTOMER", "GET", "/products/" + sku, null).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Barang yang menjadi isi paket aktif tidak bisa dihentikan lebih dulu")
    void bundlesKeepTheirParts() throws Exception {
        String part = product(5_000);
        String bundle = sku();
        String body = """
                {"sku":"%s","name":"Paket","category":"Snack","unit":"1 paket","price":9000,
                 "components":[{"sku":"%s","quantity":2}]}""".formatted(bundle, part);
        call("PROCUREMENT", "POST", "/products", body).andExpect(status().isCreated());
        call("PROCUREMENT", "POST", "/products", body).andExpect(status().isConflict());
        call("PROCUREMENT", "POST", "/products", body.replace(part, bundle).replace("\"sku\":\"" + bundle + "\",\"name",
                "\"sku\":\"" + sku() + "\",\"name")).andExpect(status().isBadRequest());

        call("PROCUREMENT", "PATCH", "/products/" + part, "{\"version\":0,\"status\":\"INACTIVE\"}")
                .andExpect(status().isConflict());
        call("PROCUREMENT", "PATCH", "/products/" + bundle, "{\"version\":0,\"status\":\"INACTIVE\"}")
                .andExpect(status().isOk());
        call("PROCUREMENT", "PATCH", "/products/" + part, "{\"version\":0,\"status\":\"INACTIVE\"}")
                .andExpect(status().isOk());
        call("PROCUREMENT", "PATCH", "/products/" + bundle, "{\"version\":1,\"status\":\"ACTIVE\"}")
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"sku\":\"Huruf Besar\"", "\"price\":0", "\"price\":1000.5", "\"price\":-1", "\"category\":\"Mainan\"",
            "\"name\":\" \"", "\"imageUrl\":\"http://169.254.169.254/x\"",
            "\"imageUrl\":\"https://upload.wikimedia.org/wikipedia/commons/../../x\""})
    @DisplayName("Produk yang tidak sah ditolak")
    void rejectsInvalidProducts(String override) throws Exception {
        String field = override.substring(1, override.indexOf('"', 1));
        String valid = """
                {"sku":"%s","name":"Uji","category":"Snack","unit":"1 pak","price":1000,"imageUrl":""}"""
                .formatted(sku());
        String body = valid.replaceAll("\"" + field + "\":(\"[^\"]*\"|[0-9]+)", override);
        assertThat(body).isNotEqualTo(valid);
        call("PROCUREMENT", "POST", "/products", body).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Pencarian memperlakukan % dan _ sebagai huruf biasa")
    void searchEscapesWildcards() throws Exception {
        call("CUSTOMER", "GET", "/products?q=%25", null).andExpect(jsonPath("$.content").isEmpty());
        call("CUSTOMER", "GET", "/locations/search?q=_", null).andExpect(jsonPath("$.content").isEmpty());
        call("CUSTOMER", "GET", "/products?q=INDOMIE", null)
                .andExpect(jsonPath("$.content[*].sku").value(hasItem("indomie-goreng-5")));
        // Halaman di luar jangkauan tetap menyebut total yang benar.
        for (int page : new int[]{0, 7}) {
            call("CUSTOMER", "GET", "/products?q=indomie-goreng&page=" + page, null)
                    .andExpect(jsonPath("$.page.totalElements").value(1));
        }
    }

    @Test
    @DisplayName("Lokasi: kode unik, versi dijaga, dan yang ditutup hilang dari pembeli")
    void managesLocations() throws Exception {
        JsonNode store = store("Toko Awal");
        String id = store.get("id").asString();
        call("PROCUREMENT", "POST", "/locations", """
                {"code":"%s","type":"STORE","name":"Lain","city":"Subang"}""".formatted(store.get("code").asString()))
                .andExpect(status().isConflict());
        call("PROCUREMENT", "POST", "/locations", """
                {"code":"dc-uji-x","type":"DC","name":"DC","city":"Subang","ownership":"FRANCHISE"}""")
                .andExpect(status().isBadRequest());
        call("CUSTOMER", "GET", "/locations/search?q=" + store.get("merchantId").asString(), null)
                .andExpect(jsonPath("$.content.length()").value(1));

        call("PROCUREMENT", "PATCH", "/locations/" + id, "{\"version\":0,\"name\":\"Toko Baru\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Toko Baru"));
        call("PROCUREMENT", "PATCH", "/locations/" + id, "{\"version\":0,\"name\":\"Basi\"}")
                .andExpect(status().isConflict());
        call("PROCUREMENT", "PATCH", "/locations/" + id, "{\"version\":1,\"status\":\"INACTIVE\"}")
                .andExpect(status().isOk());
        call("CUSTOMER", "GET", "/locations/" + id, null).andExpect(status().isNotFound());
        call("CUSTOMER", "GET", "/products?locationId=" + id, null).andExpect(status().isNotFound());
        call("PROCUREMENT", "GET", "/locations/" + id, null).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Pembayaran pertama yang serentak ke toko baru semuanya masuk")
    void simultaneousFirstPayments() throws Exception {
        JsonNode store = store("Toko Ramai");
        int buyers = 8;
        for (int i = 0; i < buyers; i++) {
            jdbc.update("""
                    INSERT INTO accounts (id, owner_id, account_name, account_type, currency, balance, opening_balance)
                    VALUES (gen_random_uuid(), ?, 'Uji', 'LIABILITY', 'IDR', 50000, 50000) ON CONFLICT DO NOTHING
                    """, "pembeli-" + store.get("code").asString() + i);
        }
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(buyers)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < buyers; i++) {
                String owner = "pembeli-" + store.get("code").asString() + i;
                results.add(pool.submit(() -> {
                    start.await();
                    String key = UUID.randomUUID().toString();
                    return mockMvc.perform(request(HttpMethod.POST, "/api/v1/ledger/checkout")
                            .contentType(MediaType.APPLICATION_JSON).header("X-Idempotency-Key", key)
                            .header("Authorization", "Bearer " + jwtService.generateToken(owner, List.of("CUSTOMER")))
                            .content("""
                                    {"ownerId":"%s","merchantId":"%s","totalAmount":10000,"currency":"IDR",
                                     "idempotencyKey":"%s","tenders":[{"currency":"IDR","amount":10000}]}"""
                                    .formatted(owner, store.get("merchantId").asString(), key)))
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> result : results) {
                statuses.add(result.get());
            }
        }
        assertThat(statuses).hasSize(buyers).containsOnly(200);
    }

    private void open(JsonNode store, String sku, int quantity) throws Exception {
        call("PROCUREMENT", "POST", "/stock/opening", """
                {"locationId":"%s","items":[{"sku":"%s","quantity":%d}]}"""
                .formatted(store.get("id").asString(), sku, quantity)).andExpect(status().isCreated());
    }

    private JsonNode store(String name) throws Exception {
        return objectMapper.readTree(call("PROCUREMENT", "POST", "/locations", """
                {"code":"%s","type":"STORE","name":"%s","city":"Subang"}""".formatted(sku().substring(0, 20), name))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }

    private String product(int price) throws Exception {
        String sku = sku();
        call("PROCUREMENT", "POST", "/products", """
                {"sku":"%s","name":"Uji %s","category":"Snack","unit":"1 pak","price":%d}""".formatted(sku, sku, price))
                .andExpect(status().isCreated());
        return sku;
    }

    private static String sku() {
        return "uji-" + UUID.randomUUID();
    }

    private ResultActions call(String role, String method, String path, String body) throws Exception {
        var builder = request(HttpMethod.valueOf(method), java.net.URI.create("/api/v1" + path))
                .header("Authorization", "Bearer " + jwtService.generateToken("uji-" + role.toLowerCase(), List.of(role)));
        return mockMvc.perform(body == null ? builder : builder.contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
