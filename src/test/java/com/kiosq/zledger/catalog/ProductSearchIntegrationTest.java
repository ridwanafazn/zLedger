package com.kiosq.zledger.catalog;

import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.support.TestApi;
import com.kiosq.zledger.support.TestApi.Reply;
import com.kiosq.zledger.support.TestRedis;
import com.kiosq.zledger.support.TestStores;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Pencarian lewat Elasticsearch sungguhan, diisi dari Kafka, dan tetap menjawab saat Elasticsearch mati.
 */
@Testcontainers
@SpringBootTest(properties = {"app.search.enabled=true", "app.search.check-interval-ms=1000",
        "app.outbox.poll-interval-ms=200", "app.kafka.listener-retry-ms=500", "app.kafka.retry-initial-ms=50"})
@AutoConfigureMockMvc
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ProductSearchIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @Container
    static ElasticsearchContainer elasticsearch =
            new ElasticsearchContainer("docker.elastic.co/elasticsearch/elasticsearch:9.5.7")
                    .withEnv("xpack.security.enabled", "false").withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        registry.add("spring.elasticsearch.uris", () -> "http://" + elasticsearch.getHttpHostAddress());
    }

    @Autowired
    private ProductIndex index;
    @Autowired
    private JdbcTemplate jdbc;
    private TestApi api;

    @Autowired
    void api(MockMvc mvc, JwtService jwt, ObjectMapper json, JdbcTemplate jdbcTemplate) {
        api = new TestApi(mvc, jwt, json, jdbcTemplate);
    }

    @BeforeEach
    void ready() {
        await().atMost(Duration.ofSeconds(60)).until(index::exists);
    }

    @Test
    @Order(1)
    @DisplayName("Salah ketik, awal kata, dan urutan kata tidak menghalangi; harga selalu dari PostgreSQL")
    void toleratesTypos() {
        assertThat(search("beras pandan")).first().isEqualTo("beras-pandan-5kg");
        assertThat(search("bersa")).contains("beras-pandan-5kg");
        assertThat(search("minyk gorng")).contains("minyak-goreng-2l");
        assertThat(search("goreng minyak")).contains("minyak-goreng-2l");
        assertThat(search("pand")).contains("beras-pandan-5kg");
        assertThat(search("beras-pandan-5kg")).first().isEqualTo("beras-pandan-5kg");
        assertThat(search("zzzzqq")).isEmpty();
        jdbc.update("UPDATE products SET price = 71000 WHERE sku = 'beras-pandan-5kg'");
        assertThat(api.get("a", "CUSTOMER", "/products?q=bersa").number("/content/0/price")).isEqualTo(71_000);
    }

    @Test
    @Order(2)
    @DisplayName("Produk baru dan yang dihentikan sampai lewat Kafka; event lama tidak menimpa yang baru")
    void followsTheCatalog() {
        String sku = "uji-" + UUID.randomUUID().toString().substring(0, 8);
        create(sku, "Kecap Manis Bangau");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(search("kecp bangau")).containsExactly(sku));

        patch(sku, "{'version':0,'name':'Sambal Bangau'}");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(search("smbal bangau")).containsExactly(sku));
        index.put(ProductIndex.Entry.of(sku, "Kecap Manis Bangau", "Sembako", "SIMPLE", "ACTIVE", List.of()), 0);
        patch(sku, "{'version':1,'status':'INACTIVE'}");
        assertThat(search("bangau")).as("langsung hilang, sebelum indeksnya menyusul").isEmpty();
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(total("bangau")).isZero());
    }

    @Test
    @Order(3)
    @DisplayName("Di satu toko: hanya barang yang dijual, dan paket hanya bila semua isinya ada")
    void filtersByStore() {
        UUID store = TestStores.register(jdbc, "store-" + UUID.randomUUID());
        List<String> parts = jdbc.queryForList(
                "SELECT component_sku FROM product_components WHERE bundle_sku = 'paket-sarapan'", String.class);
        open(store, parts.subList(0, parts.size() - 1));
        assertThat(searchIn(store, "paket")).isEmpty();
        assertThat(searchIn(store, "bersa pandn")).hasSize(parts.subList(0, parts.size() - 1).contains("beras-pandan-5kg") ? 1 : 0);
        open(store, parts.subList(parts.size() - 1, parts.size()));
        assertThat(searchIn(store, "paket srapan")).containsExactly("paket-sarapan");
    }

    @Test
    @Order(4)
    @DisplayName("Bangun ulang sambil katalog berubah: pencarian tidak pernah kosong dan tidak ada yang tertinggal")
    void rebuildsWithoutDowntime() throws Exception {
        assertThat(api.post("a", "PROCUREMENT", "/admin/search/rebuild", "{}").status()).isEqualTo(403);
        String tag = "Zamrud" + UUID.randomUUID().toString().substring(0, 4);
        AtomicBoolean done = new AtomicBoolean();
        List<Object> results = TestApi.race(4, i -> {
            if (i == 0) {
                for (int n = 0; n < 3; n++) {
                    assertThat(api.post("admin", "ADMIN", "/admin/search/rebuild", "{}").number("/products")).isPositive();
                }
                done.set(true);
                return 0;
            }
            int made = 0;
            while (!done.get()) {
                if (i == 1) {
                    create("uji-" + UUID.randomUUID().toString().substring(0, 12), tag + " barang");
                    made++;
                }
                assertThat(index.search(new ProductQuery(null, "beras", "ACTIVE", null, 0, 24)).skus()).isNotEmpty();
            }
            return made;
        });
        int made = results.stream().mapToInt(Integer.class::cast).sum();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(total(tag)).isEqualTo(made));
    }

    /** Terakhir, karena container-nya dibekukan. */
    @Test
    @Order(5)
    @DisplayName("Elasticsearch mati: PostgreSQL menjawab dengan cepat, dan indeks diperbaiki setelah hidup lagi")
    void survivesAnOutage() {
        String sku = "uji-" + UUID.randomUUID().toString().substring(0, 8);
        elasticsearch.getDockerClient().pauseContainerCmd(elasticsearch.getContainerId()).exec();
        try {
            assertThat(search("beras pandan")).contains("beras-pandan-5kg");
            long started = System.nanoTime();
            assertThat(search("beras pandan")).contains("beras-pandan-5kg");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
            create(sku, "Tepung Cendrawasih");
            assertThat(search("Cendrawasih")).containsExactly(sku);
        } finally {
            elasticsearch.getDockerClient().unpauseContainerCmd(elasticsearch.getContainerId()).exec();
        }
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> assertThat(search("cendrawsih")).containsExactly(sku));
    }

    private void create(String sku, String name) {
        assertThat(api.post("pusat", "PROCUREMENT", "/products", "{'sku':'" + sku + "','name':'" + name
                + "','category':'Sembako','unit':'pcs','price':1000}").status()).isEqualTo(201);
    }

    private void patch(String sku, String body) {
        assertThat(api.send("pusat", "PROCUREMENT", HttpMethod.PATCH, "/products/" + sku, body, null).status()).isEqualTo(200);
    }

    private void open(UUID store, List<String> skus) {
        List<String> items = skus.stream().map(sku -> "{'sku':'" + sku + "','quantity':9}").toList();
        assertThat(api.post("pusat", "PROCUREMENT", "/stock/opening", "{'locationId':'" + store + "','items':["
                + String.join(",", items) + "]}", UUID.randomUUID().toString()).status()).isEqualTo(201);
    }

    private List<String> search(String q) {
        return skus("/products?q=" + q);
    }

    private List<String> searchIn(UUID store, String q) {
        return skus("/products?locationId=" + store + "&q=" + q);
    }

    private long total(String q) {
        return api.get("a", "CUSTOMER", "/products?q=" + q).number("/page/totalElements");
    }

    private List<String> skus(String path) {
        Reply reply = api.get("a", "CUSTOMER", path);
        assertThat(reply.status()).as("%s", reply.body()).isEqualTo(200);
        List<String> skus = new ArrayList<>();
        reply.body().at("/content").forEach(item -> skus.add(item.get("sku").asString()));
        return skus;
    }
}
