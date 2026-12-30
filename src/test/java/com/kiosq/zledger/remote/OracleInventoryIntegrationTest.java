package com.kiosq.zledger.remote;

import org.junit.jupiter.api.AfterAll;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.utility.MountableFile;

import java.time.Duration;

/**
 * Uji {@link SplitServicesIntegrationTest} dengan stok, pembelian, dan tabung di Oracle.
 */
class OracleInventoryIntegrationTest extends SplitServicesIntegrationTest {

    private final OracleContainer oracle = new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
            .withUsername("kiosq").withPassword("lokal")
            .withCopyFileToContainer(MountableFile.forHostPath("deploy/split/oracle-grants.sql"),
                    "/container-entrypoint-initdb.d/grants.sql")
            .withStartupTimeout(Duration.ofMinutes(5));

    @Override
    SplitStack start() {
        oracle.start();
        return new SplitStack(oracle);
    }

    @AfterAll
    void stopDatabase() {
        oracle.stop();
    }
}
