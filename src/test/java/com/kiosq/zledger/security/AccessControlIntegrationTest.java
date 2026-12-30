package com.kiosq.zledger.security;

import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.infrastructure.security.LocationAccess;
import com.kiosq.zledger.support.TestRedis;
import com.kiosq.zledger.support.TestStores;
import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Siapa boleh melakukan apa: role per endpoint, lokasi per role, akun hanya-baca, dan batas login.
 */
@Testcontainers
@SpringBootTest(properties = {
        "ADMIN_READ_ONLY=true",
        "OWNER_ADMIN_PASSWORD=pemilik-uji-123",
        "app.outbox.poll-interval-ms=3600000"
})
@AutoConfigureMockMvc
class AccessControlIntegrationTest {

    private static final String ID = "00000000-0000-0000-0000-000000000001";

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
    private LocationAccess locationAccess;
    @Autowired
    private JdbcTemplate jdbc;

    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            GET    | /users                              | ADMIN
            POST   | /users                              | ADMIN
            PUT    | /users/{id}/roles                   | ADMIN
            PATCH  | /users/{id}/status                  | ADMIN
            POST   | /users/{id}/password-reset          | ADMIN
            GET    | /admin/metrics                      | ADMIN
            GET    | /admin/outbox                       | ADMIN
            GET    | /admin/dead-letters                 | ADMIN
            POST   | /admin/dead-letters/replay?topic=x  | ADMIN
            POST   | /admin/proofs/voucher-race          | ADMIN
            GET    | /settlements                        | ADMIN
            POST   | /settlements                        | ADMIN
            GET    | /reconciliation/runs                | ADMIN
            POST   | /ledger/accounts                    | ADMIN
            PATCH  | /ledger/accounts/{id}/status        | ADMIN
            POST   | /ledger/transactions/{id}/reverse   | ADMIN
            POST   | /ledger/redeem                      | ADMIN
            POST   | /vouchers                           | ADMIN
            PATCH  | /vouchers/{id}/status               | ADMIN
            DELETE | /payment-proofs/{id}                | ADMIN
            POST   | /ledger/checkout                    | ADMIN CUSTOMER MERCHANT
            POST   | /vouchers/{id}/redeem               | ADMIN CUSTOMER MERCHANT
            POST   | /products                           | ADMIN PROCUREMENT
            PATCH  | /products/sku-uji                   | ADMIN PROCUREMENT
            GET    | /products?status=ALL                | ADMIN PROCUREMENT
            GET    | /locations/search?status=ALL        | ADMIN PROCUREMENT
            POST   | /locations                          | ADMIN PROCUREMENT
            PATCH  | /locations/{id}                     | ADMIN PROCUREMENT
            POST   | /stock/opening                      | ADMIN PROCUREMENT
            POST   | /stock/reconciliation               | ADMIN
            GET    | /stock?locationId={id}              | ADMIN PROCUREMENT STORE_STAFF DC_STAFF FRANCHISE_OWNER
            GET    | /stock/movements?locationId={id}&sku=x | ADMIN PROCUREMENT STORE_STAFF DC_STAFF FRANCHISE_OWNER
            POST   | /orders                             | CUSTOMER
            GET    | /orders                             | ADMIN CUSTOMER
            GET    | /orders/{id}                        | ADMIN CUSTOMER
            POST   | /orders/{id}/pay                    | CUSTOMER
            POST   | /orders/{id}/cancel                 | CUSTOMER
            POST   | /orders/{id}/refunds                | CUSTOMER
            GET    | /store-orders?locationId={id}       | ADMIN STORE_STAFF
            POST   | /store-orders/{id}/status           | ADMIN STORE_STAFF
            GET    | /refunds                            | ADMIN
            POST   | /refunds/{id}/approve               | ADMIN
            POST   | /refunds/{id}/reject                | ADMIN
            GET    | /suppliers                          | ADMIN PROCUREMENT
            POST   | /suppliers                          | ADMIN PROCUREMENT
            PUT    | /suppliers/{id}                     | ADMIN PROCUREMENT
            GET    | /purchase-orders?dcId={id}          | ADMIN PROCUREMENT DC_STAFF
            GET    | /purchase-orders/{id}               | ADMIN PROCUREMENT DC_STAFF
            POST   | /purchase-orders                    | ADMIN PROCUREMENT
            PUT    | /purchase-orders/{id}               | ADMIN PROCUREMENT
            POST   | /purchase-orders/{id}/place         | ADMIN PROCUREMENT
            POST   | /purchase-orders/{id}/cancel        | ADMIN PROCUREMENT
            POST   | /purchase-orders/{id}/close         | ADMIN PROCUREMENT
            POST   | /purchase-orders/{id}/receipts      | ADMIN DC_STAFF
            GET    | /stock-transfers?toId={id}          | ADMIN PROCUREMENT DC_STAFF STORE_STAFF
            POST   | /stock-transfers                    | ADMIN PROCUREMENT
            POST   | /stock-transfers/{id}/dispatch      | ADMIN DC_STAFF
            POST   | /stock-transfers/{id}/receive       | ADMIN STORE_STAFF
            POST   | /stock-transfers/{id}/cancel        | ADMIN PROCUREMENT
            GET    | /replenishment/suggestions          | ADMIN PROCUREMENT
            POST   | /replenishment/suggestions/{id}/accept | ADMIN PROCUREMENT
            GET    | /replenishment/rules?locationId={id} | ADMIN PROCUREMENT
            PUT    | /replenishment/rules                | ADMIN PROCUREMENT
            GET    | /stock/lots?locationId={id}         | ADMIN PROCUREMENT STORE_STAFF DC_STAFF FRANCHISE_OWNER
            GET    | /stock/quarantine?locationId={id}   | ADMIN PROCUREMENT STORE_STAFF DC_STAFF FRANCHISE_OWNER
            POST   | /stock/quarantine/removed           | ADMIN STORE_STAFF DC_STAFF
            GET    | /lots                               | ADMIN PROCUREMENT
            GET    | /lots/{id}/trace                    | ADMIN PROCUREMENT
            GET    | /recalls                            | ADMIN PROCUREMENT
            POST   | /recalls                            | ADMIN PROCUREMENT
            GET    | /stock-counts?locationId={id}       | ADMIN PROCUREMENT STORE_STAFF DC_STAFF
            POST   | /stock-counts                       | ADMIN STORE_STAFF DC_STAFF
            POST   | /stock-counts/{id}/items            | ADMIN STORE_STAFF DC_STAFF
            POST   | /stock-counts/{id}/submit           | ADMIN STORE_STAFF DC_STAFF
            POST   | /stock-counts/{id}/approve          | ADMIN PROCUREMENT
            POST   | /stock-counts/{id}/reject           | ADMIN PROCUREMENT
            GET    | /assets?locationId={id}             | ADMIN PROCUREMENT STORE_STAFF DC_STAFF
            POST   | /assets                             | ADMIN PROCUREMENT STORE_STAFF DC_STAFF
            POST   | /assets/swaps                       | ADMIN STORE_STAFF
            POST   | /assets/returns                     | ADMIN STORE_STAFF
            POST   | /assets/refills                     | ADMIN STORE_STAFF DC_STAFF
            POST   | /assets/moves                       | ADMIN STORE_STAFF DC_STAFF
            POST   | /assets/retirements                 | ADMIN PROCUREMENT
            GET    | /franchise/stores/{id}              | ADMIN FRANCHISE_OWNER
            GET    | /franchise/stores/{id}/settlements  | ADMIN FRANCHISE_OWNER
            POST   | /franchise/agreements               | ADMIN
            GET    | /vouchers/mine                      | *
            GET    | /products                           | *
            GET    | /products/sku-uji                   | *
            GET    | /products/sku-uji/availability      | *
            GET    | /locations/{id}                     | *
            GET    | /locations/search                   | *
            GET    | /locations                          | *
            GET    | /vouchers                           | *
            GET    | /ledger/accounts                    | *
            """)
    @DisplayName("Setiap endpoint hanya terbuka untuk role yang berhak")
    void endpointsAreLimitedByRole(String method, String path, String allowed) throws Exception {
        String url = path.replace("{id}", ID);
        call(null, method, url, "{}").andExpect(status().isUnauthorized());
        for (UserRole role : UserRole.values()) {
            int status = call(jwtService.generateToken("uji", List.of(role.name())), method, url, "{}")
                    .andReturn().getResponse().getStatus();
            if ("*".equals(allowed) || Arrays.asList(allowed.split(" ")).contains(role.name())) {
                // Isi permintaannya sengaja kosong; yang diuji hanya boleh masuk atau tidak.
                assertThat(status).as("%s sebagai %s", url, role).isNotIn(401, 403, 405);
            } else {
                assertThat(status).as("%s sebagai %s", url, role).isEqualTo(403);
            }
        }
    }

    @Test
    @DisplayName("Role diganti: token lama mati, refresh memuat role baru, lokasi lain dijawab tidak ada")
    void changingRolesTakesEffectImmediately() throws Exception {
        UUID store = TestStores.register(jdbc, "store-" + unique());
        UUID otherStore = TestStores.register(jdbc, "store-" + unique());
        String owner = login("owner-admin", "pemilik-uji-123").get("accessToken").asString();
        String username = "petugas" + unique();
        String userId = createUser(owner, username, """
                "roles":["CUSTOMER"]""").get("id").asString();
        JsonNode session = login(username, "rahasia123");

        JsonNode changed = read(call(owner, "PUT", "/users/" + userId + "/roles", """
                {"roles":["STORE_STAFF"],"locations":{"STORE_STAFF":["%s"]}}""".formatted(store))
                .andExpect(status().isOk()));
        assertThat(changed.at("/locations/STORE_STAFF/0/id").asString()).isEqualTo(store.toString());

        call(session.get("accessToken").asString(), "GET", "/auth/me", null).andExpect(status().isUnauthorized());
        JsonNode fresh = read(call(null, "POST", "/auth/refresh",
                "{\"refreshToken\":\"" + session.get("refreshToken").asString() + "\"}").andExpect(status().isOk()));
        assertThat(fresh.get("roles").toString()).isEqualTo("[\"STORE_STAFF\"]");
        call(fresh.get("accessToken").asString(), "POST", "/ledger/checkout", "{}").andExpect(status().isForbidden());

        Authentication staff = as(username, "STORE_STAFF");
        assertThat(locationAccess.canAccess(staff, store, UserRole.STORE_STAFF)).isTrue();
        assertThat(locationAccess.canAccess(staff, store, UserRole.FRANCHISE_OWNER)).isFalse();
        assertThat(locationAccess.canAccess(as(username, "CUSTOMER"), store, UserRole.STORE_STAFF)).isFalse();
        assertThat(locationAccess.canAccess(as("orang-lain", "STORE_STAFF"), store, UserRole.STORE_STAFF)).isFalse();
        assertThat(locationAccess.canAccess(null, store, UserRole.STORE_STAFF)).isFalse();
        assertThat(locationAccess.canAccess(as("x", "ADMIN"), store)).isTrue();
        assertThatThrownBy(() -> locationAccess.require(staff, otherStore, UserRole.STORE_STAFF))
                .isInstanceOf(EntityNotFoundException.class);

        // Dipindah ke toko lain: cache dihapus, jadi berlaku tanpa menunggu 60 detik.
        call(owner, "PUT", "/users/" + userId + "/roles", """
                {"roles":["STORE_STAFF"],"locations":{"STORE_STAFF":["%s"]}}""".formatted(otherStore))
                .andExpect(status().isOk());
        assertThat(locationAccess.canAccess(staff, store, UserRole.STORE_STAFF)).isFalse();
        assertThat(locationAccess.canAccess(staff, otherStore, UserRole.STORE_STAFF)).isTrue();
    }

    @Test
    @DisplayName("Pasangan role dan lokasi yang salah ditolak tanpa mengubah apa pun")
    void rejectsWrongLocations() throws Exception {
        UUID store = TestStores.register(jdbc, "store-" + unique());
        UUID dc = TestStores.registerDc(jdbc);
        String owner = login("owner-admin", "pemilik-uji-123").get("accessToken").asString();
        String userId = createUser(owner, "gudang" + unique(), """
                "roles":["DC_STAFF"],"locations":{"DC_STAFF":["%s"]}""".formatted(dc)).get("id").asString();

        for (String body : List.of(
                "{\"roles\":[]}",
                "{\"roles\":[\"STORE_STAFF\"]}",
                "{\"roles\":[\"STORE_STAFF\"],\"locations\":{\"STORE_STAFF\":[\"" + dc + "\"]}}",
                "{\"roles\":[\"DC_STAFF\"],\"locations\":{\"DC_STAFF\":[\"" + store + "\"]}}",
                "{\"roles\":[\"DC_STAFF\"],\"locations\":{\"DC_STAFF\":[\"" + ID + "\"]}}",
                "{\"roles\":[\"CUSTOMER\"],\"locations\":{\"STORE_STAFF\":[\"" + store + "\"]}}",
                "{\"roles\":[\"MERCHANT\"]}")) {
            call(owner, "PUT", "/users/" + userId + "/roles", body).andExpect(status().isBadRequest());
        }
        call(owner, "GET", "/users/" + userId, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0]").value("DC_STAFF"))
                .andExpect(jsonPath("$.locations.DC_STAFF[0].id").value(dc.toString()));

        String ownerId = read(call(owner, "GET", "/auth/me", null)).get("id").asString();
        call(owner, "PUT", "/users/" + ownerId + "/roles", "{\"roles\":[\"CUSTOMER\"]}")
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Admin demo melihat semuanya, tetapi tidak bisa mengubah apa pun selain uji Pusat bukti")
    void demoAdminIsReadOnly() throws Exception {
        JsonNode session = login("admin", "admin123");
        String demo = session.get("accessToken").asString();
        assertThat(session.get("readOnly").asBoolean()).isTrue();
        assertThat(session.get("roles").toString()).isEqualTo("[\"ADMIN\"]");

        call(demo, "GET", "/users", null).andExpect(status().isOk());
        call(demo, "GET", "/admin/outbox/summary", null).andExpect(status().isOk());
        call(demo, "POST", "/reconciliation/runs", "{}").andExpect(status().is2xxSuccessful());
        JsonNode race = read(call(demo, "POST", "/admin/proofs/voucher-race", "{}").andExpect(status().isOk()));
        long won = 0;
        for (JsonNode result : race.get("results")) {
            won += result.get("ok").asBoolean() ? 1 : 0;
            assertThat(result.get("status").asInt()).isIn(200, 400, 409);
        }
        assertThat(won).isEqualTo(5);
        assertThat(race.at("/voucher/remainingQuota").asInt()).isZero();

        for (String[] target : new String[][]{{"POST", "/users"}, {"PATCH", "/users/" + ID + "/status"},
                {"POST", "/users/" + ID + "/password-reset"}, {"POST", "/vouchers"},
                {"POST", "/ledger/accounts"}, {"DELETE", "/payment-proofs/" + ID}}) {
            call(demo, target[0], target[1], "{}").andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("READ_ONLY_ACCOUNT"));
        }
        call(null, "POST", "/auth/change-password", """
                {"username":"admin","currentPassword":"admin123","newPassword":"dibajak123"}""")
                .andExpect(status().isForbidden());

        // Tanda hanya-baca tidak hilang setelah refresh.
        JsonNode refreshed = read(call(null, "POST", "/auth/refresh",
                "{\"refreshToken\":\"" + session.get("refreshToken").asString() + "\"}"));
        call(refreshed.get("accessToken").asString(), "POST", "/vouchers", "{}").andExpect(status().isForbidden());

        assertThat(login("owner-admin", "pemilik-uji-123").get("readOnly").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("Sepuluh password salah mengunci username itu dari alamat itu saja")
    void loginAttemptsAreLimited() throws Exception {
        String owner = login("owner-admin", "pemilik-uji-123").get("accessToken").asString();
        String username = "tebak" + unique();
        createUser(owner, username, "\"roles\":[\"CUSTOMER\"]");

        for (int i = 0; i < 9; i++) {
            tryLogin(username, "salah-" + i, "10.0.0.1").andExpect(status().isUnauthorized());
        }
        tryLogin(username, "rahasia123", "10.0.0.1").andExpect(status().isOk()); // berhasil: hitungan mulai lagi
        for (int i = 0; i < 5; i++) {
            tryLogin(username.toUpperCase(), "salah-" + i, "10.0.0.1").andExpect(status().isUnauthorized());
            mockMvc.perform(json(request(HttpMethod.POST, "/api/v1/auth/change-password"), """
                    {"username":"%s","currentPassword":"salah12345","newPassword":"barubaru1"}""".formatted(username))
                    .with(from("10.0.0.1"))).andExpect(status().isUnauthorized());
        }
        tryLogin(username, "rahasia123", "10.0.0.1").andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.errorCode").value("TOO_MANY_ATTEMPTS"));

        tryLogin(username, "rahasia123", "10.0.0.2").andExpect(status().isOk());
        tryLogin("customer", "customer123", "10.0.0.1").andExpect(status().isOk());
    }

    @Test
    @DisplayName("Belanja ke toko yang tidak terdaftar ditolak, dan nama akun toko tidak bisa didaftarkan")
    void storesCannotBeInvented() throws Exception {
        String customer = login("customer", "customer123").get("accessToken").asString();
        String body = """
                {"ownerId":"customer","merchantId":"%s","totalAmount":1000,"currency":"IDR","idempotencyKey":"%s",
                 "tenders":[{"currency":"IDR","amount":1000}]}""";
        String fake = "store-palsu-" + unique();
        mockMvc.perform(json(request(HttpMethod.POST, "/api/v1/ledger/checkout"), body.formatted(fake, unique()))
                        .header("Authorization", "Bearer " + customer).header("X-Idempotency-Key", unique()))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts WHERE owner_id = ?", Long.class, fake)).isZero();

        call(null, "POST", "/auth/register", "{\"username\":\"" + fake + "\",\"password\":\"rahasia123\"}")
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("Akun demo merchant: pemilik toko-001 yang juga bisa belanja; petugas tidak diberi dompet")
    void seededRolesAndWallets() throws Exception {
        JsonNode merchant = read(call(login("merchant", "merchant123").get("accessToken").asString(),
                "GET", "/auth/me", null));
        assertThat(merchant.get("roles").toString()).isEqualTo("[\"CUSTOMER\",\"FRANCHISE_OWNER\"]");
        assertThat(merchant.at("/locations/FRANCHISE_OWNER/0/code").asString()).isEqualTo("toko-001");

        String owner = login("owner-admin", "pemilik-uji-123").get("accessToken").asString();
        String staff = "kasir" + unique();
        createUser(owner, staff, "\"roles\":[\"PROCUREMENT\"]");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts WHERE owner_id = ?", Long.class, staff)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts WHERE owner_id = 'merchant'", Long.class))
                .isEqualTo(2);

        call(owner, "GET", "/locations?type=STORE&city=subang", null).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code == 'toko-001')]").exists())
                .andExpect(jsonPath("$[0].ledgerOwnerId").doesNotExist());
        call(owner, "GET", "/locations?type=GUDANG", null).andExpect(status().isBadRequest());
    }

    private JsonNode createUser(String token, String username, String roles) throws Exception {
        return read(mockMvc.perform(json(request(HttpMethod.POST, "/api/v1/users"), """
                        {"username":"%s","password":"rahasia123",%s}""".formatted(username, roles))
                        .header("Authorization", "Bearer " + token).header("X-Idempotency-Key", unique()))
                .andExpect(status().isCreated()));
    }

    private JsonNode login(String username, String password) throws Exception {
        return read(tryLogin(username, password, "127.0.0.1").andExpect(status().isOk()));
    }

    private ResultActions tryLogin(String username, String password, String address) throws Exception {
        return mockMvc.perform(json(request(HttpMethod.POST, "/api/v1/auth/login"),
                "{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)).with(from(address)));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private ResultActions call(String token, String method, String path, String body) throws Exception {
        MockHttpServletRequestBuilder builder = body == null
                ? get("/api/v1" + path) : json(request(HttpMethod.valueOf(method), "/api/v1" + path), body);
        return mockMvc.perform(token == null ? builder : builder.header("Authorization", "Bearer " + token));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String body) {
        return builder.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private JsonNode read(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private static Authentication as(String username, String role) {
        return new TestingAuthenticationToken(username, null, "ROLE_" + role);
    }

    private static String unique() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
