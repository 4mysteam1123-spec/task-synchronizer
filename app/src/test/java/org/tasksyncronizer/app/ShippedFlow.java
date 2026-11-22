package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The flow's document and the field registry it is checked against, as they are
 * <b>shipped</b> — read from the repository rather than from a copy in test
 * resources (D-M23).
 *
 * <p>There is no loader that reads a flow document off disk: {@code
 * FlowActivation} takes a {@code JsonNode}, and an operator carries the file by
 * hand until {@code operator-console} lands. So the file that will actually be
 * deployed is checked by nothing unless a test opens that exact path — and a
 * copy under {@code src/test/resources} would go on passing while the shipped
 * file rotted.
 */
final class ShippedFlow {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static final String SELECTION = "products";

    /** The second shipped flow — the {@code Monorepo} team project (TSMR-2). */
    static final String MONOREPO_SELECTION = "monorepo";

    /** The third — the {@code KAVKIS} team project (TSK-2). */
    static final String KAVKIS_SELECTION = "kavkis";

    /**
     * The fourth and last — the {@code ALM-Support} team project (TSA-2), whose
     * single work item type exhausts the catalogue of cards.
     */
    static final String ALM_SELECTION = "almSupport";

    private ShippedFlow() {
    }

    /** The flow's document, as an operator will carry it. */
    static ObjectNode productsDocument() {
        return documentOf("sfera-tfs-products");
    }

    /**
     * The flow's own README, which carries the composition figures, the list of
     * values due for replacement and the readiness table.
     */
    static String flowReadme() {
        return readmeOf("sfera-tfs-products");
    }

    static ObjectNode monorepoDocument() {
        return documentOf("sfera-tfs-monorepo");
    }

    static String monorepoReadme() {
        return readmeOf("sfera-tfs-monorepo");
    }

    static ObjectNode kavkisDocument() {
        return documentOf("sfera-tfs-kavkis");
    }

    static String kavkisReadme() {
        return readmeOf("sfera-tfs-kavkis");
    }

    static ObjectNode almDocument() {
        return documentOf("sfera-tfs-alm");
    }

    static String almReadme() {
        return readmeOf("sfera-tfs-alm");
    }

    /**
     * Any shipped flow's document, by the directory it lives in.
     *
     * <p>Named per flow above rather than only here: a test that reads "some
     * flow's document" reads no flow's in particular, and the point of reading
     * the shipped file is that it is <em>this</em> file that will be carried.
     */
    static ObjectNode documentOf(String flowDirectory) {
        return (ObjectNode) read(root().resolve("config/flows/" + flowDirectory + "/flow.json"));
    }

    static String readmeOf(String flowDirectory) {
        return text(root().resolve("config/flows/" + flowDirectory + "/README.md"));
    }

    /**
     * The attributes «Сфера» does not have yet — the output of the discovery
     * pass, listed beside the document rather than derived at run time.
     */
    static String attributesToCreate() {
        return attributesToCreateOf("sfera-tfs-products");
    }

    /**
     * The same list for the {@code Monorepo} flow — one row, and the row is a
     * consequence of the registry giving {@code KL.IsComponentWf} a code of its
     * own rather than sharing {@code component} with {@code KL.ComponentIds}
     * (TSMR-7).
     */
    static String monorepoAttributesToCreate() {
        return attributesToCreateOf("sfera-tfs-monorepo");
    }

    /**
     * The same list for the {@code KAVKIS} flow — the discovery pass that flow
     * still owes, 157 rows of it (TSK-2, TSP-20).
     */
    static String kavkisAttributesToCreate() {
        return attributesToCreateOf("sfera-tfs-kavkis");
    }

    /**
     * The same list for the {@code ALM-Support} flow — twelve rows out of this
     * project's 60 codes, because the analytical table names the other 48
     * (TSA-2, TSP-20).
     *
     * <p>Not the shortest of the four, and the counts are not a ranking worth
     * writing down: {@code Monorepo} ships one row, this flow twelve,
     * {@code KAVKIS} 112 and {@code Products} 157. What the list is defined as
     * is checked — {@code theAttributeListIsTheDifferenceItSaysItIs} re-derives
     * it as the difference between the registry and the analytical table — and
     * that is the statement to rely on.
     */
    static String almAttributesToCreate() {
        return attributesToCreateOf("sfera-tfs-alm");
    }

    private static String attributesToCreateOf(String flowDirectory) {
        return text(root().resolve(
                "config/flows/" + flowDirectory + "/attributes-to-create.md"));
    }

    /**
     * The work item field registry, as markdown — the source of truth for
     * <em>composition</em> (TSP-2).
     *
     * <p>The analytical table beside it is deliberately not read <em>for
     * composition</em>: it stopped being the source of composition when the
     * registry gained a code for every one of its rows, and two documents
     * describing one composition — one of which quietly stopped being the
     * source — is the second source of truth that D-P2 exists to prevent.
     */
    static String fieldRegistry() {
        return text(root().resolve("docs/tfs-workitem-field-registry.md"));
    }

    /**
     * The analytical table, which answers a different question: which «Сфера»
     * attributes <em>exist</em>. It is read for that and for nothing else —
     * {@code attributes-to-create.md} is the registry's applicable rows minus
     * the codes this table names, and re-deriving that is the only way the list
     * beside the document can be checked at all.
     */
    static String analyticalTable() {
        return text(root().resolve("docs/tfs-sfera-field-mapping.md"));
    }

    /**
     * The repository root, found by walking up from wherever the runner started
     * the JVM: which directory that is belongs to Gradle, not to the test. The
     * walk itself is {@link ProductionSources}', so this is not a third copy of
     * it — the guardrails that search the source tree need the same root.
     */
    static Path root() {
        return ProductionSources.repositoryRoot();
    }

    private static ObjectNode read(Path file) {
        try {
            return (ObjectNode) MAPPER.readTree(text(file));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot parse " + file, e);
        }
    }

    /**
     * What has already been read off disk, by path.
     *
     * <p>Held because these files are read <em>per accessor call</em> and the
     * accessors are called inside assertions: one composition check walks 157
     * listed rows and asks the registry for each of them, which without this is
     * 314 reads and re-parses of a 1400-line file in a single test method. The
     * files are the repository's own and nothing writes them while a test runs,
     * so a read is a constant.
     *
     * <p>The <em>text</em> and not the parsed document: a caller is handed a
     * fresh {@code ObjectNode} each time and several of them edit it (a scope
     * with a second team project, a document saved under another flow's id),
     * and one shared tree would carry those edits into the next test.
     */
    private static final Map<Path, String> READ = new ConcurrentHashMap<>();

    private static String text(Path file) {
        return READ.computeIfAbsent(file, path -> {
            try {
                return Files.readString(path);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot read " + path, e);
            }
        });
    }
}
