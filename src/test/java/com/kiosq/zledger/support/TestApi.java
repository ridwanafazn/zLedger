package com.kiosq.zledger.support;

import com.kiosq.zledger.infrastructure.security.JwtService;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Memanggil API sebagai role tertentu, untuk uji yang melewati beberapa modul.
 */
public record TestApi(MockMvc mvc, JwtService jwt, ObjectMapper json, JdbcTemplate jdbc) {

    public record Reply(int status, JsonNode body) {
        public String text(String pointer) {
            return body.at(pointer).asString("");
        }

        public int number(String pointer) {
            return body.at(pointer).asInt(Integer.MIN_VALUE);
        }
    }

    public interface Task {
        Object run(int index) throws Exception;
    }

    public Reply get(String user, String role, String path) {
        return send(user, role, HttpMethod.GET, path, null, null);
    }

    public Reply post(String user, String role, String path, String body) {
        return send(user, role, HttpMethod.POST, path, body, null);
    }

    public Reply post(String user, String role, String path, String body, String key) {
        return send(user, role, HttpMethod.POST, path, body, key);
    }

    public Reply send(String user, String role, HttpMethod method, String path, String body, String key) {
        try {
            MockHttpServletRequestBuilder request = MockMvcRequestBuilders.request(method, "/api/v1" + path)
                    .header("Authorization", "Bearer " + jwt.generateToken(user, List.of(role)));
            if (body != null) {
                request.contentType(MediaType.APPLICATION_JSON).content(body.replace('\'', '"'));
            }
            if (key != null) {
                request.header("X-Idempotency-Key", key);
            }
            MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
            String content = response.getContentAsString(StandardCharsets.UTF_8);
            return new Reply(response.getStatus(), json.readTree(content.isEmpty() ? "{}" : content));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Petugas dengan satu role di satu lokasi. */
    public String staff(String role, UUID location) {
        UUID id = UUID.randomUUID();
        String username = "petugas-" + id.toString().substring(0, 8);
        jdbc.update("INSERT INTO app_users (id, username, password_hash, version) VALUES (?, ?, 'x', 0)", id, username);
        jdbc.update("INSERT INTO app_user_roles (user_id, role) VALUES (?, ?)", id, role);
        jdbc.update("INSERT INTO user_role_locations VALUES (?, ?, ?)", id, role, location);
        return username;
    }

    /** Semua mulai bersamaan. Exception dikembalikan sebagai nama class-nya. */
    public static List<Object> race(int count, Task task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(Math.min(count, 20))) {
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        return task.run(index);
                    } catch (RuntimeException ex) {
                        return ex.getClass().getSimpleName();
                    }
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }
}
