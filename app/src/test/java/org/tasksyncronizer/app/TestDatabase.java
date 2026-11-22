package org.tasksyncronizer.app;

import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Empties the schema between two tests that share one container.
 *
 * <p>Closing the Spring context is not enough, and the difference is not
 * tidiness. A test that activated a flow leaves behind its {@code flow} row, its
 * {@code flow.config}, its {@code scheduled_tasks} entry and its pairs. The next
 * test starts a fresh context against fresh WireMock stubs, and db-scheduler
 * picks that flow up again — resolving its connectors by name onto <em>this</em>
 * test's stubs. Work item numbers and {@code PPTS-1xx} identifiers restart with
 * every stub, so the previous test's flow addresses this one's records: what a
 * stub was sent grows, and what it holds changes, under assertions that count
 * both. JUnit's method order is deterministic but not stable — renaming any test
 * reshuffles it — so the failure arrives as a flake with no local cause.
 *
 * <p>Truncating rather than dropping the schema keeps Flyway's history, so the
 * next context starts without re-running every migration.
 */
final class TestDatabase {

    private TestDatabase() {
    }

    /** Every table but Flyway's own, emptied. Call after the context is closed. */
    static void wipe(PostgreSQLContainer<?> postgres) {
        try (Connection connection = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {

            statement.execute("""
                    DO $$
                    DECLARE table_name text;
                    BEGIN
                      FOR table_name IN
                        SELECT tablename FROM pg_tables
                         WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'
                      LOOP
                        EXECUTE 'TRUNCATE TABLE ' || quote_ident(table_name) || ' CASCADE';
                      END LOOP;
                    END $$;""");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot empty the test schema between tests", e);
        }
    }
}
