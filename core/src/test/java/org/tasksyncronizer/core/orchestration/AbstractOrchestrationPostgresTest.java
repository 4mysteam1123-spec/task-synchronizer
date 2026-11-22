package org.tasksyncronizer.core.orchestration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * Shared Testcontainers Postgres + Flyway-migrated {@link DataSource} for the
 * orchestration tests. A pooled {@link HikariDataSource} rather than a single
 * connection, because the mechanisms under test here are about connections:
 * db-scheduler claims tasks over its own connections, and the per-flow
 * advisory lock (D34) is scoped to whichever connection acquired it, so a
 * test sharing one connection everywhere could not distinguish "lock held by
 * this session" from "lock held by another session".
 */
@Testcontainers
abstract class AbstractOrchestrationPostgresTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static HikariDataSource dataSource;

    @BeforeAll
    static void migrateAndPool() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .load()
                .migrate();

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(POSTGRES.getJdbcUrl());
        config.setUsername(POSTGRES.getUsername());
        config.setPassword(POSTGRES.getPassword());
        // Enough for a two-node race test (each simulated node holds one
        // connection for its lock) plus db-scheduler's own polling.
        config.setMaximumPoolSize(10);
        dataSource = new HikariDataSource(config);
    }

    @AfterAll
    static void closePool() {
        dataSource.close();
    }

    static DataSource dataSource() {
        return dataSource;
    }

    /**
     * A connection outside the pool, for tests that damage the connection
     * deliberately (killing a backend to simulate a node crash) and must not
     * hand the wreckage back to Hikari for another test to borrow.
     */
    static Connection unpooledConnection() throws SQLException {
        return DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}
