package com.kiosq.zledger.franchise;

import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.support.TestApi;
import com.kiosq.zledger.support.TestApi.Reply;
import com.kiosq.zledger.support.TestRedis;
import com.kiosq.zledger.support.TestStores;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Royalti waralaba di pencairan, batas akses pemilik toko, dan penukaran tabung bernomor seri.
 */
@Testcontainers
@SpringBootTest(properties = {"app.outbox.poll-interval-ms=3600000", "app.settlement.close-delay=0s"})
@AutoConfigureMockMvc
class FranchiseAndAssetIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        TestRedis.register(registry);
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
    }

    @Autowired
    private JdbcTemplate jdbc;
    private TestApi api;
    private UUID store;
    private String merchant;
    private String tag;

    @Autowired
    void api(MockMvc mvc, JwtService jwt, ObjectMapper json, JdbcTemplate jdbcTemplate) {
        api = new TestApi(mvc, jwt, json, jdbcTemplate);
    }

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        merchant = "store-" + tag.toLowerCase();
        store = TestStores.register(jdbc, merchant);
    }

    @Test
    @DisplayName("Pencairan memakai royalti perjanjian; tarif lain dan periode yang melintasi perubahan ditolak")
    void settlementsFollowTheAgreement() {
        sell(100_000);
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Jakarta"));
        assertThat(agree("5", today.minusDays(10)).status()).isEqualTo(201);
        assertThat(agree("7", today.minusDays(3)).status()).as("mundur").isEqualTo(409);

        Reply batch = settle(today.minusDays(5).atStartOfDay(), LocalDateTime.now(ZoneOffset.UTC), null);
        assertThat(batch.status()).isEqualTo(201);
        assertThat(batch.body().at("/feeAmount").decimalValue()).isEqualByComparingTo("5000");
        assertThat(settle(today.minusDays(9).atStartOfDay(), today.minusDays(8).atStartOfDay(), "1").status()).isEqualTo(400);
        Reply crossing = preview(today.minusDays(20).atStartOfDay(), today.minusDays(5).atStartOfDay());
        assertThat(crossing.status()).isEqualTo(400);
        assertThat(crossing.text("/detail")).contains("berubah pada");
        assertThat(preview(today.minusDays(30).atStartOfDay(), today.minusDays(20).atStartOfDay())
                .body().at("/feePercent").decimalValue()).as("sebelum perjanjian: nilai konfigurasi").isEqualByComparingTo("1");

        Reply agreements = agree("7.5", today.plusDays(1));
        assertThat(agreements.text("/1/endsOn")).isEqualTo(today.plusDays(1).toString());
        assertThat(agreements.body().at("/0/endsOn").isNull()).isTrue();
    }

    @Test
    @DisplayName("Pemilik waralaba hanya melihat keuangan tokonya dan tidak bisa mengubah apa pun")
    void ownersSeeOnlyTheirStore() {
        sell(80_000);
        String owner = api.staff("FRANCHISE_OWNER", store);
        Reply mine = api.get(owner, "FRANCHISE_OWNER", "/franchise/stores/" + store);
        assertThat(mine.body().at("/unsettled").decimalValue()).isEqualByComparingTo("80000");
        assertThat(mine.body().at("/sales/gross").decimalValue()).isEqualByComparingTo("80000");
        assertThat(mine.number("/sales/payments")).isEqualTo(1);
        settle(LocalDateTime.now(ZoneOffset.UTC).minusHours(1), LocalDateTime.now(ZoneOffset.UTC), null);
        assertThat(api.get(owner, "FRANCHISE_OWNER", "/franchise/stores/" + store + "/settlements")
                .number("/page/totalElements")).isEqualTo(1);

        UUID other = TestStores.register(jdbc, "store-x" + tag.toLowerCase());
        for (String path : List.of("", "/settlements")) {
            assertThat(api.get(owner, "FRANCHISE_OWNER", "/franchise/stores/" + other + path).status()).isEqualTo(404);
        }
        assertThat(api.post(owner, "FRANCHISE_OWNER", "/franchise/agreements", "{}").status()).isEqualTo(403);
        assertThat(api.get("admin", "ADMIN", "/franchise/stores/" + TestStores.registerDc(jdbc)).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("Tabung yang sama diperebutkan sepuluh pelanggan: satu yang dapat, dan klik ganda tidak menukar dua kali")
    void swapsAreAtomic() throws Exception {
        String staff = api.staff("STORE_STAFF", store);
        assertThat(register(staff, "LPG_3KG", true, "A", "B").status()).isEqualTo(201);
        assertThat(register(staff, "LPG_3KG", true, "A").status()).as("nomor kembar").isEqualTo(409);

        List<Object> race = TestApi.race(10, i -> swap(staff, "pelanggan-" + i, "A", null, "rebut-" + i).status());
        assertThat(race).containsOnlyOnce(200).filteredOn(Integer.valueOf(409)::equals).hasSize(9);

        List<Object> twins = TestApi.race(8, i -> swap(staff, "Bu Sri", "B", "A", "klik").status());
        assertThat(twins).containsOnly(200);
        assertThat(swap(staff, "Orang lain", "B", "A", "klik").status()).as("kunci sama, isi beda").isEqualTo(409);
        Reply out = api.get(staff, "STORE_STAFF", "/assets/" + tag + "-B");
        assertThat(out.text("/holder")).isEqualTo("Bu Sri");
        assertThat(out.body().at("/events").size()).isEqualTo(2);
        Reply in = api.get(staff, "STORE_STAFF", "/assets/" + tag + "-A");
        assertThat(in.text("/status")).isEqualTo("EMPTY");
        assertThat(in.body().at("/events").size()).as("daftar, keluar, masuk").isEqualTo(3);
    }

    @Test
    @DisplayName("Siklus tabung: jenis berbeda ditolak, isi ulang di DC, lokasi lain tidak bisa menyentuhnya")
    void assetLifecycle() {
        UUID dc = TestStores.registerDc(jdbc);
        String staff = api.staff("STORE_STAFF", store);
        String gudang = api.staff("DC_STAFF", dc);
        register(staff, "LPG_3KG", true, "A");
        register(staff, "GALON_19L", true, "G");
        swap(staff, "Pak Budi", "G", null, "k1");
        assertThat(swap(staff, "Pak Budi", "A", "G", "k2").status()).as("galon ditukar LPG").isEqualTo(400);
        assertThat(api.get(staff, "STORE_STAFF", "/assets/" + tag + "-A").text("/status")).isEqualTo("FILLED");
        assertThat(swap(staff, "Pak Budi", "A", "ZZZZ", "k3").status()).as("belum terdaftar").isEqualTo(404);
        String serials = "'serials':['" + tag + "-G']}";
        String body = "{'locationId':'" + store + "','serial':'" + tag + "-G'}";
        assertThat(api.post(staff, "STORE_STAFF", "/assets/returns", body).text("/status")).isEqualTo("EMPTY");
        assertThat(api.post(gudang, "DC_STAFF", "/assets/refills", "{'locationId':'" + dc + "'," + serials).status()).isEqualTo(409);
        assertThat(api.post(staff, "STORE_STAFF", "/assets/moves", "{'fromId':'" + store + "','toId':'" + dc + "'," + serials)
                .status()).isEqualTo(200);
        assertThat(api.post(gudang, "DC_STAFF", "/assets/refills", "{'locationId':'" + dc + "'," + serials).text("/0/status"))
                .isEqualTo("FILLED");
        assertThat(api.get(staff, "STORE_STAFF", "/assets/" + tag + "-G").status()).as("sudah di DC").isEqualTo(404);
        assertThat(api.get(gudang, "DC_STAFF", "/assets/summary?locationId=" + dc).number("/0/count")).isEqualTo(1);
        assertThat(api.post("pusat", "PROCUREMENT", "/assets/retirements", "{'locationId':'" + dc + "','serial':'" + tag
                + "-G','note':'bocor'}").text("/status")).isEqualTo("RETIRED");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("DELETE FROM asset_events WHERE serial = ?", tag + "-G"))
                .hasMessageContaining("hanya boleh ditambah");
    }

    private Reply register(String staff, String kind, boolean filled, String... serials) {
        return api.post(staff, "STORE_STAFF", "/assets", "{'locationId':'" + store + "','kind':'" + kind + "','filled':" + filled
                + ",'serials':[" + java.util.Arrays.stream(serials).map(s -> "'" + tag.toLowerCase() + "-" + s + "'")
                .collect(java.util.stream.Collectors.joining(",")) + "]}");
    }

    private Reply swap(String staff, String customer, String out, String in, String key) {
        String incoming = in == null ? "null" : "'" + (in.length() == 1 ? tag + "-" + in : in) + "'";
        return api.post(staff, "STORE_STAFF", "/assets/swaps", "{'locationId':'" + store + "','customer':'" + customer
                + "','outSerial':'" + tag + "-" + out + "','inSerial':" + incoming + "}", key);
    }

    private Reply agree(String percent, LocalDate from) {
        return api.post("admin", "ADMIN", "/franchise/agreements", "{'locationId':'" + store + "','royaltyPercent':" + percent
                + ",'startsOn':'" + from + "'}");
    }

    private Reply settle(LocalDateTime from, LocalDateTime to, String fee) {
        return api.post("admin", "ADMIN", "/settlements", "{'merchantId':'" + merchant + "','currency':'IDR','periodStart':'"
                + from + "','periodEnd':'" + to + "','feePercent':" + fee + "}", UUID.randomUUID().toString());
    }

    private Reply preview(LocalDateTime from, LocalDateTime to) {
        return api.get("admin", "ADMIN", "/settlements/preview?merchantId=" + merchant + "&from=" + from + "&to=" + to);
    }

    private void sell(long amount) {
        for (String[] account : new String[][]{{"beli-" + tag, "LIABILITY"}, {merchant, "REVENUE"}}) {
            for (String currency : List.of("IDR", "A_POIN")) {
                BigDecimal opening = account[1].equals("LIABILITY") ? new BigDecimal(amount) : BigDecimal.ZERO;
                jdbc.update("""
                        INSERT INTO accounts (id, owner_id, account_name, account_type, currency, balance, opening_balance)
                        VALUES (gen_random_uuid(), ?, 'uji', CAST(? AS account_type), CAST(? AS currency), ?, ?)
                        """, account[0], account[1], currency, opening, opening);
            }
        }
        Reply paid = api.post("beli-" + tag, "CUSTOMER", "/ledger/checkout", "{'idempotencyKey':'beli-" + tag + "','ownerId':'beli-" + tag + "','merchantId':'"
                + merchant + "','totalAmount':" + amount + ",'currency':'IDR','tenders':[{'currency':'IDR','amount':" + amount + "}]}", "beli-" + tag);
        assertThat(paid.status()).as("%s", paid.body()).isBetween(200, 201);
    }
}
