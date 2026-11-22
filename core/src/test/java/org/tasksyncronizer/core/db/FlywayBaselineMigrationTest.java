package org.tasksyncronizer.core.db;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class FlywayBaselineMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void baselineMigrationAppliesCleanlyAndRecordsHistory() throws Exception {
        Flyway flyway = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .load();

        MigrateResult result = flyway.migrate();

        assertThat(result.success).isTrue();
        // >= 1, not == 1: later capabilities add their own migrations on top of
        // the baseline (see V1's own comment) — this test only asserts the
        // baseline itself applied cleanly, checked specifically below.
        assertThat(result.migrationsExecuted).isGreaterThanOrEqualTo(1);

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement statement = connection.createStatement();
                // Every migration must have actually applied, not just the baseline:
                // a silently skipped later migration (e.g. V2) would otherwise leave
                // this test green while the schema it was supposed to create never
                // showed up.
                ResultSet resultSet = statement.executeQuery(
                        "select count(*) as failed from flyway_schema_history where success = false")) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getInt("failed")).isZero();
        }

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "select count(*) as applied from flyway_schema_history where success = true")) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getInt("applied")).isEqualTo(result.migrationsExecuted);
        }
    }
}
