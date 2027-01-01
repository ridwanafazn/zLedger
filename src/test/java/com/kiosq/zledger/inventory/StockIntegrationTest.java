package com.kiosq.zledger.inventory;

import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.inventory.StockPort.Movement;
import com.kiosq.zledger.inventory.StockPort.MovementType;
import com.kiosq.zledger.support.TestRedis;
import com.kiosq.zledger.support.TestStores;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Ledger stok di bawah permintaan bersamaan, dan siapa yang boleh melihatnya.
 */
@Testcontainers
@SpringBootTest(properties = "app.outbox.poll-interval-ms=3600000")
@AutoConfigureMockMvc
class StockIntegrationTest {

    private static final String RICE = "beras-pandan-5kg";
    private static final String OIL = "minyak-goreng-2l";

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
    }

    @Autowired
    private StockPort stock;
    @Autowired
    private StockService stockService;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private JdbcTemplate jdbc;
    private UUID store;

    @BeforeEach
    void setUp() {
        store = TestStores.register(jdbc, "store-" + UUID.randomUUID());
        stock.post(List.of(move(RICE, MovementType.RECEIPT, 100, "awal"), move(OIL, MovementType.RECEIPT, 100, "awal")));
    }

    @Test
    @DisplayName("150 penjualan serentak atas 100 barang: tepat 100 berhasil, stok 0, tidak pernah minus")
    void neverSellsMoreThanItHas() throws Exception {
        List<String> results = race(150, i -> {
            stock.post(List.of(move(RICE, MovementType.SALE, -1, "jual-" + i)));
            return "ok";
        });
        assertThat(results.stream().filter("ok"::equals)).hasSize(100);
        assertThat(results.stream().filter("InsufficientStockException"::equals)).hasSize(50);
        assertThat(onHand(RICE)).isZero();
        assertThat(jdbc.queryForObject("SELECT min(balance_after) FROM stock_movements WHERE location_id = ?",
                Integer.class, store)).isZero();
        assertThat(stockService.reconcile().status()).isEqualTo("BALANCED");
    }

    @Test
    @DisplayName("Dokumen yang sama dikirim 20 kali serentak hanya mengubah stok sekali")
    void sameDocumentCountsOnce() throws Exception {
        List<String> results = race(20, i -> String.valueOf(
                stock.post(List.of(move(RICE, MovementType.RECEIPT, 7, "kiriman-1"))).getFirst().replayed()));
        assertThat(results.stream().filter("false"::equals)).hasSize(1);
        assertThat(results.stream().filter("true"::equals)).hasSize(19);
        assertThat(onHand(RICE)).isEqualTo(107);
        assertThatThrownBy(() -> stock.post(List.of(move(RICE, MovementType.RECEIPT, 8, "kiriman-1"))))
                .isInstanceOf(ResourceConflictException.class);
    }

    @Test
    @DisplayName("Dua barang dengan urutan terbalik tidak deadlock, dan satu baris gagal membatalkan semuanya")
    void linesAreAtomicAndOrdered() throws Exception {
        List<String> results = race(60, i -> {
            Movement rice = move(RICE, MovementType.SALE, -1, "pesanan-" + i);
            Movement oil = move(OIL, MovementType.SALE, -1, "pesanan-" + i);
            stock.post(i % 2 == 0 ? List.of(rice, oil) : List.of(oil, rice));
            return "ok";
        });
        assertThat(results).containsOnly("ok");
        assertThat(onHand(RICE)).isEqualTo(40);
        assertThat(onHand(OIL)).isEqualTo(40);

        assertThatThrownBy(() -> stock.post(List.of(move(RICE, MovementType.SALE, -1, "besar"),
                move(OIL, MovementType.SALE, -41, "besar")))).isInstanceOf(InsufficientStockException.class);
        assertThat(onHand(RICE)).isEqualTo(40);
    }

    @Test
    @DisplayName("Riwayat tidak bisa diubah, dan saldo yang diutak-atik ketahuan")
    void tamperingIsDetected() {
        assertThatThrownBy(() -> jdbc.update("UPDATE stock_movements SET quantity_delta = 1 WHERE location_id = ?", store))
                .hasMessageContaining("hanya boleh ditambah");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM stock_movements WHERE location_id = ?", store))
                .hasMessageContaining("hanya boleh ditambah");

        jdbc.update("UPDATE stock_balances SET on_hand = 99 WHERE location_id = ? AND sku = ?", store, RICE);
        jdbc.update("INSERT INTO stock_balances (location_id, sku, on_hand) VALUES (?, 'sku-hantu', 0)", store);
        try {
            StockReconciliationResponse result = stockService.reconcile();
            assertThat(result.status()).isEqualTo("DISCREPANCY");
            assertThat(result.discrepancies()).containsExactly(
                    new StockReconciliationResponse.Discrepancy(store, RICE, 99, 100));
            assertThat(result.unknownReferences()).containsExactly("sku-hantu");
        } finally {
            jdbc.update("UPDATE stock_balances SET on_hand = 100 WHERE location_id = ? AND sku = ?", store, RICE);
            jdbc.update("DELETE FROM stock_balances WHERE sku = 'sku-hantu'");
        }
        assertThat(stockService.reconcile().status()).isEqualTo("BALANCED");
    }

    @Test
    @DisplayName("Petugas toko A tidak bisa melihat stok toko B; pengadaan pusat bisa keduanya")
    void stockIsLimitedToAssignedPlaces() throws Exception {
        UUID other = TestStores.register(jdbc, "store-" + UUID.randomUUID());
        String staff = "petugas-" + UUID.randomUUID().toString().substring(0, 8);
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO app_users (id, username, password_hash, version) VALUES (?, ?, 'x', 0)", id, staff);
        jdbc.update("INSERT INTO app_user_roles (user_id, role) VALUES (?, 'STORE_STAFF')", id);
        jdbc.update("INSERT INTO user_role_locations VALUES (?, 'STORE_STAFF', ?)", id, store);

        for (String path : List.of("/stock?locationId=", "/stock/movements?sku=" + RICE + "&locationId=")) {
            get(staff, "STORE_STAFF", path + store).andExpect(status().isOk())
                    .andExpect(jsonPath("$.content").isNotEmpty());
            get(staff, "STORE_STAFF", path + other).andExpect(status().isNotFound());
            get(staff, "STORE_STAFF", path + UUID.randomUUID()).andExpect(status().isNotFound());
            get("pusat", "PROCUREMENT", path + other).andExpect(status().isOk());
        }
    }

    @Test
    @DisplayName("Daftar stok: paling sedikit lebih dulu, bisa dicari menurut nama, dan stok awal hanya sekali")
    void listsAndOpensStock() throws Exception {
        String path = "/stock?locationId=" + store;
        String opening = """
                {"locationId":"%s","items":[{"sku":"chitato-65g","quantity":%d}]}""";
        post("/stock/opening", opening.formatted(store, 4)).andExpect(status().isCreated());
        post("/stock/opening", opening.formatted(store, 4)).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].replayed").value(true));
        post("/stock/opening", opening.formatted(store, 9)).andExpect(status().isConflict());
        post("/stock/opening", opening.formatted(UUID.randomUUID(), 4)).andExpect(status().isNotFound());
        post("/stock/opening", opening.formatted(store, 4).replace("chitato-65g", "paket-sarapan"))
                .andExpect(status().isBadRequest());

        get("pusat", "PROCUREMENT", path).andExpect(jsonPath("$.page.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].name").value("Chitato Beef Mala"))
                .andExpect(jsonPath("$.content[0].available").value(4));
        get("pusat", "PROCUREMENT", path + "&low=true").andExpect(jsonPath("$.page.totalElements").value(1));
        get("pusat", "PROCUREMENT", path + "&q=bimoli").andExpect(jsonPath("$.content[0].sku").value(OIL));
        get("pusat", "PROCUREMENT", path + "&q=tidak-ada").andExpect(jsonPath("$.content").isEmpty());
    }

    private interface Task {
        String run(int index) throws Exception;
    }

    private static List<String> race(int count, Task task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int index = i;
                Callable<String> attempt = () -> {
                    start.await();
                    try {
                        return task.run(index);
                    } catch (RuntimeException ex) {
                        return ex.getClass().getSimpleName();
                    }
                };
                futures.add(pool.submit(attempt));
            }
            start.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    private Movement move(String sku, MovementType type, int delta, String document) {
        return new Movement(store, sku, type, delta, "UJI", document, sku, "uji");
    }

    private int onHand(String sku) {
        return jdbc.queryForObject("SELECT on_hand FROM stock_balances WHERE location_id = ? AND sku = ?",
                Integer.class, store, sku);
    }

    private ResultActions get(String username, String role, String path) throws Exception {
        return mockMvc.perform(request(HttpMethod.GET, "/api/v1" + path)
                .header("Authorization", "Bearer " + jwtService.generateToken(username, List.of(role))));
    }

    private ResultActions post(String path, String body) throws Exception {
        return mockMvc.perform(request(HttpMethod.POST, "/api/v1" + path)
                .header("Authorization", "Bearer " + jwtService.generateToken("pusat", List.of("PROCUREMENT")))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
