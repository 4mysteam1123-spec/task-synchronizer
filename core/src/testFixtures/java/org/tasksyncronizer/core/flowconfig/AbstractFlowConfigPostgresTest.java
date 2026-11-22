package org.tasksyncronizer.core.flowconfig;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;

/**
 * Shared Testcontainers Postgres + Flyway-migrated {@link DataSource} for the
 * flow-config tests, and for any capability's tests that exercise the save
 * path with its own sections registered. Pooled rather than a single connection
 * because the save path's concurrency rule is a compare-and-set between two
 * independent editors: a test sharing one connection could not tell a rejected
 * save from a serialized one.

 * <p>One container for all of them: the field is static and inherited, so the
 * second class to run finds it already started.
 *
 * <p>A test <em>fixture</em> rather than a class in {@code core}'s own tests,
 * because it is needed outside this module too: the flow-admin surface
 * ({@code api}) exercises its resources against the same migrated schema, and a
 * second copy of this file would be a second place to keep the container image
 * and the migration story in step.
 */
@Testcontainers
public abstract class AbstractFlowConfigPostgresTest {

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
        config.setMaximumPoolSize(10);
        dataSource = new HikariDataSource(config);
    }

    @AfterAll
    static void closePool() {
        dataSource.close();
    }

    protected static DataSource dataSource() {
        return dataSource;
    }
}
