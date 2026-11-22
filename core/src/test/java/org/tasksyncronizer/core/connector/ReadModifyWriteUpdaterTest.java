package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 6.2/6.3: the reference read-modify-write path for a connector whose
 * external API only accepts whole-resource writes (D108).
 *
 * <p>The template exists so the hard part is written once. A connector author
 * facing a PUT-only API will otherwise reach for the obvious three lines —
 * read, merge, write — which is precisely the version that loses a third
 * party's change without anyone noticing.
 */
class ReadModifyWriteUpdaterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final EntityPatch PATCH = new EntityPatch(List.of(
            new CanonFieldChange.ResolvedValue("title", "summary", FieldKind.SCALAR, new TextNode("patched"))));

    @Test
    void readsMergesAndWritesInThatOrder() {
        RecordingUpdater updater = new RecordingUpdater(
                current("v1", MAPPER.createObjectNode().put("summary", "before").put("unmapped", "keep me")));

        updater.apply("OPS-1", PATCH);

        assertThat(updater.steps).containsExactly("read", "write");
        assertThat(updater.written.get("summary").asText()).isEqualTo("patched");
        assertThat(updater.written.get("unmapped").asText())
                .as("a whole-resource write must carry back the fields the flow does not map")
                .isEqualTo("keep me");
    }

    @Test
    void passesTheVersionItReadBackAsTheWritePrecondition() {
        RecordingUpdater updater = new RecordingUpdater(current("etag-7", MAPPER.createObjectNode()));

        updater.apply("OPS-1", PATCH);

        assertThat(updater.writtenWithVersion).isEqualTo("etag-7");
    }

    /**
     * The whole point of D108's {@code false} branch: a write rejected on its
     * version precondition is reported, not retried blindly over the top of the
     * change that caused it.
     */
    @Test
    void reportsAVersionConflictAsAConcurrentModificationIncident() {
        RecordingUpdater updater = new RecordingUpdater(current("etag-7", MAPPER.createObjectNode()));
        updater.rejectWrites = true;

        assertThatThrownBy(() -> updater.apply("OPS-1", PATCH))
                .isInstanceOf(ConcurrentModificationIncident.class)
                .hasFieldOrPropertyWithValue("entityId", "OPS-1");
    }

    @Test
    void theIncidentCarriesTheD70Classifier() {
        assertThat(new ConcurrentModificationIncident("OPS-1", "conflict").classifier())
                .isEqualTo("CONCURRENT_MODIFICATION");
    }

    @Test
    void aConflictIsNotRetriedInProcess() {
        RecordingUpdater updater = new RecordingUpdater(current("etag-7", MAPPER.createObjectNode()));
        updater.rejectWrites = true;

        assertThatThrownBy(() -> updater.apply("OPS-1", PATCH))
                .isInstanceOf(ConcurrentModificationIncident.class);

        assertThat(updater.writeAttempts).as("re-reading and rewriting would clobber the intervening change")
                .hasValue(1);
    }

    @Test
    void anEntityThatVanishedBetweenPollAndWriteIsNotAConflict() {
        RecordingUpdater updater = new RecordingUpdater(Optional.empty());

        assertThatThrownBy(() -> updater.apply("OPS-1", PATCH))
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(ConcurrentModificationIncident.class);
    }

    @Test
    void aManyLinkChangeIsMergedIntoTheWholeResourceWrite() {
        RecordingUpdater updater = new RecordingUpdater(current("v1",
                (ObjectNode) MAPPER.createObjectNode().set("related", MAPPER.createArrayNode().add("OPS-1"))));

        updater.apply("OPS-9", new EntityPatch(List.of(new CanonFieldChange.LinkSetChange(
                "related", "related", List.of(new TextNode("OPS-2")), List.of(new TextNode("OPS-1"))))));

        assertThat(updater.written.withArray("related"))
                .as("added applied, removed dropped — reconstructed from the patch, not from a second read")
                .containsExactly(new TextNode("OPS-2"));
    }

    // ---------------------------------------------- the address rides along

    @Test
    void aChangeIsWrittenUnderTheNativeFieldNameItCarriesNotTheCanonicalOne() {
        RecordingUpdater updater = new RecordingUpdater(current("v1",
                MAPPER.createObjectNode().put("summary", "before")));

        updater.apply("OPS-1", new EntityPatch(List.of(new CanonFieldChange.ResolvedValue(
                "title", "summary", FieldKind.SCALAR, new TextNode("renamed")))));

        assertThat(updater.written.get("summary").asText())
                .as("the field the external system actually has must be the one that changes")
                .isEqualTo("renamed");
        assertThat(updater.written.has("title"))
                .as("a canonically-named key the external system never had would be sent as junk, "
                        + "while the real field silently keeps its old value")
                .isFalse();
    }

    @Test
    void aLinkSetIsMergedIntoTheNativeLinkFieldNotTheCanonicalOne() {
        RecordingUpdater updater = new RecordingUpdater(current("v1",
                (ObjectNode) MAPPER.createObjectNode().set("issuelinks", MAPPER.createArrayNode().add("OPS-1"))));

        updater.apply("OPS-9", new EntityPatch(List.of(new CanonFieldChange.LinkSetChange(
                "related", "issuelinks",
                List.of(new TextNode("OPS-2")), List.of(new TextNode("OPS-1"))))));

        assertThat(updater.written.withArray("issuelinks"))
                .as("the merge must read and rewrite the native link array, not invent a second one")
                .containsExactly(new TextNode("OPS-2"));
        assertThat(updater.written.has("related")).isFalse();
    }

    /**
     * D108's documented-limitation case. The template still works; what changes
     * is that it can no longer promise detection, and that has to be visible
     * rather than assumed.
     */
    @Test
    void anExternalSystemWithoutAConcurrencyPrimitiveIsDeclaredUnguarded() {
        ConnectorCapabilities capabilities = ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.unsupported(OptimisticConcurrency.NONE))
                .build();

        assertThat(capabilities.hasUnguardedWriteRaceWindow()).isTrue();
        assertThat(ConnectorLimitations.describe("legacy-crm", capabilities))
                .get(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .contains("legacy-crm")
                .contains("read-modify-write")
                .contains("§12");
    }

    /**
     * Both of these declare the pagination guarantee explicitly, because the
     * claim they make is about the <em>write</em> path and
     * {@code supportsIdCursorPagination} defaults to the conservative answer —
     * a connector that has not declared it has a page-boundary limitation to
     * document (D119, CD-10), which is a true statement about a different axis
     * and would otherwise be what these assertions caught.
     */
    @Test
    void aGuardedConnectorHasNoWriteLimitationToDocument() {
        ConnectorCapabilities capabilities = ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.unsupported(OptimisticConcurrency.ETAG))
                .supportsIdCursorPagination(true)
                .build();

        assertThat(ConnectorLimitations.describe("guarded-crm", capabilities)).isEmpty();
    }

    @Test
    void aPatchingConnectorHasNoWriteLimitationToDocument() {
        assertThat(ConnectorLimitations.describe("modern", ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .supportsIdCursorPagination(true)
                .build())).isEmpty();
    }

    private static Optional<VersionedEntity> current(String version, ObjectNode payload) {
        return Optional.of(new VersionedEntity(version, payload));
    }

    /**
     * Minimal concrete updater, recording the steps the template drove. It
     * translates no names at all — it no longer can, which is the point: the
     * address arrives with the change (CONN-10.3).
     */
    private static class RecordingUpdater extends ReadModifyWriteUpdater {

        private final Optional<VersionedEntity> current;
        final List<String> steps = new ArrayList<>();
        final AtomicInteger writeAttempts = new AtomicInteger();

        ObjectNode written;
        String writtenWithVersion;
        boolean rejectWrites;

        private RecordingUpdater(Optional<VersionedEntity> current) {
            this.current = current;
        }

        @Override
        protected Optional<VersionedEntity> read(String id) {
            steps.add("read");
            return current;
        }

        @Override
        protected void write(String id, JsonNode wholeEntity, String expectedVersion) {
            steps.add("write");
            writeAttempts.incrementAndGet();
            if (rejectWrites) {
                throw new ConcurrentModificationIncident(id, "version " + expectedVersion + " is stale");
            }
            written = (ObjectNode) wholeEntity;
            writtenWithVersion = expectedVersion;
        }
    }
}
