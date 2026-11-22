package org.tasksyncronizer.core.conflictresolution;

import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.Result;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The counts of CR-14, read the way an operator reads them: by executing the
 * SQL that stands in {@code docs/deployment.md}.
 *
 * <p><b>Why the tests go through the runbook rather than through a repository
 * method.</b> The runbook's query is the way in without a surface (D59), and
 * {@code v_flow_health} carries the same numbers as columns (OCC-2). Two
 * statements of one rule — confirmed rows only (CR-8.2), and a carried deletion
 * counted as one event rather than as one row per field of the record it
 * destroyed — part company in silence, one of them being in a document nothing
 * executes is exactly how it happens. So the assertions are laid on the
 * artifact, the artifact is run, and {@code FlowHealthMasterColumnsTest} holds
 * the view to it.
 *
 * <p>The blocks are found by the alias each query gives its number, not by their
 * position in the section: a query moved, or a fourth added, must not silently
 * hand a test the wrong SQL.
 */
public final class RunbookCounts {

    private static final Pattern SQL_BLOCK = Pattern.compile("```sql\\n(.*?)```", Pattern.DOTALL);

    /** The heading the master section opens with, and the one after it. */
    private static final String FROM = "### Declaring a master, and what it does not do";
    private static final String TO = "### A record the receiving system refuses";

    /** Every SQL block of the section about declaring a master, in order. */
    public static List<String> queriesOfTheMasterSection() {
        String document = deploymentDoc();
        int from = document.indexOf(FROM);
        int to = document.indexOf(TO, from);
        if (from < 0 || to <= from) {
            throw new IllegalStateException(
                    "The section about declaring a master moved or was renamed, so nothing was"
                            + " checked. Headings looked for: '" + FROM + "' .. '" + TO + "'");
        }
        List<String> statements = new ArrayList<>();
        Matcher blocks = SQL_BLOCK.matcher(document.substring(from, to));
        while (blocks.find()) {
            statements.add(blocks.group(1).strip());
        }
        return statements;
    }

    /**
     * How often master's word outweighed an edit, by canonical field — the
     * runbook's own query (CR-14, D73).
     */
    public static Map<String, Long> resolutionsByField(DSLContext dsl, UUID flowId) {
        Result<Record> rows = dsl.fetch(bound(queryAliased("resolutions"), flowId));
        Map<String, Long> counts = new LinkedHashMap<>();
        rows.forEach(row -> counts.put(
                (String) row.get("canon_field"), ((Number) row.get("resolutions")).longValue()));
        return counts;
    }

    /** How many carried master deletions this flow has confirmed (CR-6, CR-14). */
    public static long deletionsCarried(DSLContext dsl, UUID flowId) {
        return dsl.fetchSingle(bound(queryAliased("deletions_carried"), flowId))
                .get("deletions_carried", Long.class);
    }

    private static String queryAliased(String alias) {
        List<String> matching = queriesOfTheMasterSection().stream()
                .filter(sql -> sql.contains("as " + alias))
                .toList();
        if (matching.size() != 1) {
            throw new IllegalStateException("The runbook holds " + matching.size() + " queries"
                    + " naming their number '" + alias + "'; exactly one is expected, or a test is"
                    + " asserting on SQL nobody reads.");
        }
        return matching.getFirst();
    }

    /** The placeholders the runbook writes, as values Postgres can plan and run. */
    private static String bound(String sql, UUID flowId) {
        return sql.replace("'<flow id>'", "'" + flowId + "'");
    }

    private static String deploymentDoc() {
        Path doc = Path.of("..", "docs", "deployment.md");
        try {
            return Files.readString(doc);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + doc.toAbsolutePath(), e);
        }
    }

    private RunbookCounts() {
    }
}
