package com.kiosq.zledger.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;

import java.util.Map;

/**
 * Satu Redis untuk semua integration test, dinyalakan saat pertama dipakai dan dibuang oleh
 * Testcontainers. Tanpa ini test memakai Redis development di localhost:6379.
 */
public final class TestRedis {

    private static final GenericContainer<?> REDIS =
            new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private TestRedis() {
    }

    public static void register(DynamicPropertyRegistry registry) {
        settings().forEach((name, value) -> registry.add(name, () -> value));
    }

    public static Map<String, Object> settings() {
        REDIS.start();
        return Map.of("spring.data.redis.host", REDIS.getHost(), "spring.data.redis.port", REDIS.getMappedPort(6379));
    }
}
