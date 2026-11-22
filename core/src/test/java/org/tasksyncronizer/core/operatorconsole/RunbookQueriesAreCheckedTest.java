package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Task 11.5 (OPS-16): the runbook's queries are checked against the schema this
 * jar ships, not written as illustrative pseudo-SQL.
 *
 * <p>OPS-16.1 makes an unchecked runbook an incomplete delivery rather than
 * deferred documentation, and the reason is what the runbook is <em>for</em>:
 * triage with the HTTP surface switched off (OPS-1.2). A query that does not run
 * is discovered by the one person who cannot afford to discover it — the
 * operator working through an outage with no screens.
 *
 * <p>Planned rather than executed. Every statement is put to the database with
 * {@code EXPLAIN}, which resolves every relation, column and type without
 * writing anything — so the inserts in the runbook are proved to be about the
 * columns that exist, and prove it without leaving rows behind.
 */
class RunbookQueriesAreCheckedTest extends AbstractOperatorConsolePostgresTest {

    private static final Pattern SQL_BLOCK = Pattern.compile("```sql\\n(.*?)```", Pattern.DOTALL);

    /** The named parameters the runbook writes, as values Postgres can plan. */
    private static final List<String[]> PARAMETERS = List.of(
            new String[] {":flow", "'00000000-0000-0000-0000-000000000000'::uuid"},
            new String[] {":incident", "'00000000-0000-0000-0000-000000000000'::uuid"},
            new String[] {":pair", "'00000000-0000-0000-0000-000000000000'::uuid"},
            new String[] {":classifier", "'FIELD_MISSING'"},
            new String[] {":revision", "'r3'"},
            new String[] {":actor", "'operator'"});

    @Test
    void everyQueryTheRunbookGivesRunsAgainstTheShippedSchema() {
        List<String> statements = triageQueriesOf(deploymentDoc());

        assertThat(statements)
                .as("the runbook section is where these live; an empty list means the section moved"
                        + " and this test stopped checking anything")
                .isNotEmpty();
        statements.forEach(sql -> assertThatCode(() -> dsl().execute("explain " + bound(sql)))
                .as("runbook query:%n%s", sql)
                .doesNotThrowAnyException());
    }

    /** The fenced SQL of the triage section, and of that section alone. */
    private static List<String> triageQueriesOf(String document) {
        int from = document.indexOf("## Triage without the console");
        int to = document.indexOf("## Failure modes to watch", from);
        assertThat(from).as("the triage section").isNotNegative();
        assertThat(to).as("the section after it").isGreaterThan(from);

        List<String> statements = new ArrayList<>();
        Matcher blocks = SQL_BLOCK.matcher(document.substring(from, to));
        while (blocks.find()) {
            statements.add(blocks.group(1).strip());
        }
        return statements;
    }

    private static String bound(String sql) {
        String bound = sql;
        for (String[] parameter : PARAMETERS) {
            bound = bound.replace(parameter[0], parameter[1]);
        }
        return bound;
    }

    private static String deploymentDoc() {
        // The test's working directory is the module's, and the docs are the
        // repository's — one level up, wherever the module sits.
        Path doc = Path.of("..", "docs", "deployment.md");
        try {
            return Files.readString(doc);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + doc.toAbsolutePath(), e);
        }
    }
}
