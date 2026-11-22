package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CanonPatchComputerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final UUID PAIR_ID = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    /**
     * For the cases below that keep link arrays in {@code fields} rather than in
     * {@link CanonEntity#links()} — there the flattened baseline already carries
     * them, so there is genuinely nothing to supply separately. The tests that
     * exercise {@code links()} pass a real map.
     */
    private static final Map<String, List<String>> NO_LINKS = Map.of();

    /**
     * Stands in for mapping-config's {@code write} expressions (D100): the core
     * resolves every value before the connector sees it (D104). Uppercasing is
     * an arbitrary but visible transformation — a test asserting on the
     * resolved value proves resolution ran, which an identity function could
     * not.
     */
    private static final CanonFieldResolver UPPERCASING = (canonField, canonValue) ->
            canonValue.isTextual() ? new TextNode(canonValue.asText().toUpperCase()) : canonValue;

    private static final CanonFieldResolver IDENTITY = (canonField, canonValue) -> canonValue;

    private static final PatchFieldSpec TITLE = PatchFieldSpec.scalar("title", "summary");
    private static final PatchFieldSpec STATUS = new PatchFieldSpec(
            "status", "state", FieldKind.ENUM, Cardinality.ONE);
    private static final PatchFieldSpec RELATED = PatchFieldSpec.manyLink("related", "issuelinks");

    // ------------------------------------------------------- 3.5 scalar diff

    @Test
    void aPatchForOneChangedScalarContainsOnlyThatField() {
        EntityPairSnapshot snapshot = snapshotOf(Map.of(
                "title", new TextNode("original"),
                "status", new TextNode("open")));
        CanonEntity desired = entityOf(Map.of(
                "title", new TextNode("renamed"),
                "status", new TextNode("open")));

        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshot, NO_LINKS, desired, List.of(TITLE, STATUS), IDENTITY);

        assertThat(patch.changes()).singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.ResolvedValue.class, change -> {
                    assertThat(change.canonField()).isEqualTo("title");
                    assertThat(change.kind()).isEqualTo(FieldKind.SCALAR);
                    assertThat(change.nativeValue()).isEqualTo(new TextNode("renamed"));
                });
    }

    @Test
    void anUnchangedEntityProducesNoPatchAtAll() {
        Map<String, JsonNode> same = Map.of("title", new TextNode("stable"));

        assertThat(CanonPatchComputer.patchFor(
                snapshotOf(same), NO_LINKS, entityOf(same), List.of(TITLE), IDENTITY)).isEmpty();
    }

    @Test
    void everyChangedFieldIsInTheOnePatch() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("title", new TextNode("a"), "status", new TextNode("open"))), NO_LINKS,
                entityOf(Map.of("title", new TextNode("b"), "status", new TextNode("closed"))),
                List.of(TITLE, STATUS),
                IDENTITY);

        assertThat(patch.changes()).extracting(CanonFieldChange::canonField)
                .containsExactlyInAnyOrder("title", "status");
    }

    @Test
    void aFieldTheMappingDoesNotCoverIsNeverPatchedEvenWhenItChanged() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("title", new TextNode("a"), "unmapped", new TextNode("x"))), NO_LINKS,
                entityOf(Map.of("title", new TextNode("b"), "unmapped", new TextNode("y"))),
                List.of(TITLE),
                IDENTITY);

        assertThat(patch.changes()).extracting(CanonFieldChange::canonField).containsExactly("title");
    }

    /**
     * A field newly appearing in the canonical entity is a change to send, not
     * an absence to skip — otherwise a value set for the first time never
     * reaches the external system.
     */
    @Test
    void aFieldAbsentFromTheSnapshotIsAnAddition() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of()), NO_LINKS,
                entityOf(Map.of("title", new TextNode("first value"))),
                List.of(TITLE),
                IDENTITY);

        assertThat(patch.changes()).singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.ResolvedValue.class,
                        change -> assertThat(change.nativeValue()).isEqualTo(new TextNode("first value")));
    }

    /**
     * "Cleared" and "not mentioned" are different instructions to a connector:
     * the first must be sent as an explicit null, the second must not be sent
     * at all, or clearing a field would be indistinguishable from leaving it
     * alone.
     */
    @Test
    void aFieldThatDisappearedFromTheEntityIsPatchedAsAnExplicitNull() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("title", new TextNode("was set"))), NO_LINKS,
                entityOf(Map.of()),
                List.of(TITLE),
                IDENTITY);

        assertThat(patch.changes()).singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.ResolvedValue.class,
                        change -> assertThat(change.nativeValue()).isEqualTo(NullNode.getInstance()));
    }

    // ---------------------------------------------------- 3.2 resolved values

    @Test
    void valuesAreResolvedByTheCoreBeforeTheyEnterThePatch() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("status", new TextNode("open"))), NO_LINKS,
                entityOf(Map.of("status", new TextNode("in progress"))),
                List.of(STATUS),
                UPPERCASING);

        assertThat(patch.changes()).singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.ResolvedValue.class, change -> {
                    assertThat(change.kind()).isEqualTo(FieldKind.ENUM);
                    assertThat(change.nativeValue()).as("already mapped; the connector does no lookup (D104)")
                            .isEqualTo(new TextNode("IN PROGRESS"));
                });
    }

    /**
     * The diff is taken on canonical values and the resolution applied after.
     * The other order would compare native values, so two canonical values that
     * resolve to the same native one would look like a change on every cycle.
     */
    @Test
    void theDiffIsTakenBeforeResolutionNotAfter() {
        CanonFieldResolver collapsing = (canonField, canonValue) -> new TextNode("same-native-value");

        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("status", new TextNode("open"))), NO_LINKS,
                entityOf(Map.of("status", new TextNode("closed"))),
                List.of(STATUS),
                collapsing);

        assertThat(patch.changes()).hasSize(1);
    }

    // -------------------------------------------- 3.6 many-cardinality links

    @Test
    void aManyCardinalityLinkFieldIsPatchedAsAddedAndRemovedNotAMergedArray() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("related", array("OPS-1", "OPS-2"))), NO_LINKS,
                entityOf(Map.of("related", array("OPS-2", "OPS-3"))),
                List.of(RELATED),
                IDENTITY);

        assertThat(patch.changes()).singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.LinkSetChange.class, change -> {
                    assertThat(change.canonField()).isEqualTo("related");
                    assertThat(change.kind()).isEqualTo(FieldKind.LINK);
                    assertThat(change.added()).containsExactly(new TextNode("OPS-3"));
                    assertThat(change.removed()).containsExactly(new TextNode("OPS-1"));
                });
    }

    @Test
    void aManyLinkWithOnlyAdditionsHasAnEmptyRemovedList() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("related", array("OPS-1"))), NO_LINKS,
                entityOf(Map.of("related", array("OPS-1", "OPS-2"))),
                List.of(RELATED),
                IDENTITY);

        assertThat(patch.changes()).singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.LinkSetChange.class, change -> {
                    assertThat(change.added()).containsExactly(new TextNode("OPS-2"));
                    assertThat(change.removed()).isEmpty();
                });
    }

    /**
     * Reordering is not a change: link collections are union-merged sets (D107),
     * and an external API's arbitrary ordering would otherwise produce a
     * remove-then-add pair on every poll.
     */
    @Test
    void reorderingAManyLinkFieldIsNotAChange() {
        assertThat(CanonPatchComputer.patchFor(
                snapshotOf(Map.of("related", array("OPS-1", "OPS-2"))), NO_LINKS,
                entityOf(Map.of("related", array("OPS-2", "OPS-1"))),
                List.of(RELATED),
                IDENTITY)).isEmpty();
    }

    @Test
    void resolutionIsAppliedToEachLinkElement() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("related", array("ops-1"))), NO_LINKS,
                entityOf(Map.of("related", array("ops-1", "ops-2"))),
                List.of(RELATED),
                UPPERCASING);

        assertThat(patch.changes()).singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.LinkSetChange.class,
                        change -> assertThat(change.added()).containsExactly(new TextNode("OPS-2")));
    }

    @Test
    void aCardinalityOneLinkKeepsTheSingleValueShape() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("parent", array("OPS-1"))), NO_LINKS,
                entityOf(Map.of("parent", array("OPS-9"))),
                List.of(PatchFieldSpec.oneLink("parent", "parentKey")),
                IDENTITY);

        assertThat(patch.changes()).singleElement().isInstanceOf(CanonFieldChange.ResolvedValue.class);
    }

    // ------------------------------------- 3.6 links held where D7 puts them

    /**
     * The case the flattened-map design exists for, and the one that used to be
     * silently broken: the link lives in {@link CanonEntity#links()}, so the
     * snapshot — built from {@code fields()} alone — has no trace of it. Given
     * the baseline explicitly, a dropped target is a removal.
     */
    @Test
    void aLinkRemovalIsDetectedWhenTheBaselineLinkSetIsSupplied() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of()),
                Map.of("related", List.of("OPS-1", "OPS-2")),
                entityWithLinks(Map.of("related", List.of("OPS-2"))),
                List.of(RELATED),
                IDENTITY);

        assertThat(patch.changes()).singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.LinkSetChange.class, change -> {
                    assertThat(change.removed()).containsExactly(new TextNode("OPS-1"));
                    assertThat(change.added()).isEmpty();
                });
    }

    /**
     * The steady state: nothing changed, so nothing is sent. Without a baseline
     * for links this produced a full re-send of the link set on every single
     * cycle, forever — the flow never converging on an entity it had already
     * synchronized.
     */
    @Test
    void anUnchangedLinkSetProducesNoPatchOnEveryCycle() {
        Map<String, List<String>> agreed = Map.of("related", List.of("OPS-1", "OPS-2"));

        assertThat(CanonPatchComputer.patchFor(
                snapshotOf(Map.of()),
                agreed,
                entityWithLinks(agreed),
                List.of(RELATED),
                IDENTITY)).isEmpty();
    }

    @Test
    void aBaselineWithoutTheLinkAtAllMakesEveryTargetAnAddition() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of()),
                NO_LINKS,
                entityWithLinks(Map.of("related", List.of("OPS-1"))),
                List.of(RELATED),
                IDENTITY);

        assertThat(patch.changes()).singleElement()
                .isInstanceOfSatisfying(CanonFieldChange.LinkSetChange.class,
                        change -> assertThat(change.added()).containsExactly(new TextNode("OPS-1")));
    }

    // ------------------------------------------ 3.2 per-element link resolving

    /**
     * {@link CanonFieldResolver} takes one target id, never the collection —
     * that is what a {@code $lookup} can act on. A resolver handed the whole
     * array answers null or nonsense, and the corrupted link goes out on the
     * wire without anything failing.
     */
    @Test
    void createResolvesEachLinkTargetIndividuallyNotTheWholeArray() {
        List<JsonNode> seenByResolver = new ArrayList<>();
        CanonFieldResolver recording = (canonField, canonValue) -> {
            seenByResolver.add(canonValue);
            return canonValue;
        };

        EntityDraft draft = CanonPatchComputer.computeDraft(
                entityWithLinks(Map.of("related", List.of("OPS-1", "OPS-2"))),
                List.of(RELATED),
                recording);

        assertThat(seenByResolver).containsExactly(new TextNode("OPS-1"), new TextNode("OPS-2"));
        assertThat(draft.values()).singleElement().satisfies(value ->
                assertThat(value.nativeValue()).containsExactly(new TextNode("OPS-1"), new TextNode("OPS-2")));
    }

    @Test
    void createAppliesResolutionToEveryLinkTarget() {
        EntityDraft draft = CanonPatchComputer.computeDraft(
                entityWithLinks(Map.of("related", List.of("ops-1", "ops-2"))),
                List.of(RELATED),
                UPPERCASING);

        assertThat(draft.values()).singleElement().satisfies(value ->
                assertThat(value.nativeValue()).containsExactly(new TextNode("OPS-1"), new TextNode("OPS-2")));
    }

    /**
     * A one-cardinality link is a single target; the one-element list is
     * {@link CanonEntity}'s storage shape, not something the resolver should
     * have to know about.
     */
    @Test
    void aCardinalityOneLinkIsResolvedAsASingleTargetNotAOneElementArray() {
        List<JsonNode> seenByResolver = new ArrayList<>();
        CanonFieldResolver recording = (canonField, canonValue) -> {
            seenByResolver.add(canonValue);
            return canonValue;
        };

        EntityDraft draft = CanonPatchComputer.computeDraft(
                entityWithLinks(Map.of("parent", List.of("OPS-9"))),
                List.of(PatchFieldSpec.oneLink("parent", "parentKey")),
                recording);

        assertThat(seenByResolver).containsExactly(new TextNode("OPS-9"));
        assertThat(draft.values()).singleElement().satisfies(value ->
                assertThat(value.nativeValue()).isEqualTo(new TextNode("OPS-9")));
    }

    // -------------------------------------------------------- 3.4 create path

    @Test
    void createCarriesEveryMappedFieldAsAResolvedValue() {
        EntityDraft draft = CanonPatchComputer.computeDraft(
                entityOf(Map.of("title", new TextNode("new one"), "status", new TextNode("open"))),
                List.of(TITLE, STATUS),
                UPPERCASING);

        assertThat(draft.selection()).isEqualTo("issue");
        assertThat(draft.values()).extracting(CanonFieldChange.ResolvedValue::canonField)
                .containsExactlyInAnyOrder("title", "status");
        assertThat(draft.values()).extracting(value -> value.nativeValue().asText())
                .containsExactlyInAnyOrder("NEW ONE", "OPEN");
    }

    @Test
    void createCarriesAManyLinkAsItsFullListNotAnAddedRemovedStructure() {
        EntityDraft draft = CanonPatchComputer.computeDraft(
                entityOf(Map.of("related", array("OPS-1", "OPS-2"))),
                List.of(RELATED),
                IDENTITY);

        assertThat(draft.values()).singleElement().satisfies(value -> {
            assertThat(value.kind()).isEqualTo(FieldKind.LINK);
            assertThat(value.nativeValue().isArray()).isTrue();
            assertThat(value.nativeValue()).containsExactly(new TextNode("OPS-1"), new TextNode("OPS-2"));
        });
    }

    @Test
    void createOmitsAMappedFieldTheEntityHasNoValueFor() {
        EntityDraft draft = CanonPatchComputer.computeDraft(
                entityOf(Map.of("title", new TextNode("only this"))),
                List.of(TITLE, STATUS),
                IDENTITY);

        assertThat(draft.values()).extracting(CanonFieldChange.ResolvedValue::canonField)
                .containsExactly("title");
    }

    // ------------------------------------------------------------ guardrails

    @Test
    void computePatchRefusesWhenNothingChanged() {
        Map<String, JsonNode> same = Map.of("title", new TextNode("stable"));

        assertThatThrownBy(() -> CanonPatchComputer.computePatch(
                snapshotOf(same), NO_LINKS, entityOf(same), List.of(TITLE), IDENTITY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no changes");
    }

    @Test
    void everyChangeCarriesTheNativeFieldItIsWrittenUnder() {
        EntityPatch patch = CanonPatchComputer.computePatch(
                snapshotOf(Map.of("title", new TextNode("before"), "related", array("OPS-1"))), NO_LINKS,
                entityOf(Map.of("title", new TextNode("after"), "related", array("OPS-2"))),
                List.of(TITLE, RELATED),
                IDENTITY);

        assertThat(patch.changes())
                .as("CONN-10.3: the address comes from the flow's configuration, checked against the"
                        + " discovered schema at save time — never from the canonical name, which a"
                        + " connector could only guess at")
                .extracting(CanonFieldChange::canonField, CanonFieldChange::nativeField)
                .containsExactlyInAnyOrder(
                        tuple("title", "summary"),
                        tuple("related", "issuelinks"));
    }

    @Test
    void aDraftCarriesTheNativeFieldOfEveryValue() {
        EntityDraft draft = CanonPatchComputer.computeDraft(
                entityOf(Map.of("title", new TextNode("new"))), List.of(TITLE), IDENTITY);

        assertThat(draft.values())
                .as("CONN-10.5: the creation path cannot be addressed differently from the update one")
                .singleElement()
                .satisfies(value -> assertThat(value.nativeField()).isEqualTo("summary"));
    }

    @Test
    void duplicateFieldSpecsAreRejectedRatherThanSilentlyWinning() {
        assertThatThrownBy(() -> CanonPatchComputer.computePatch(
                snapshotOf(Map.of()), NO_LINKS,
                entityOf(Map.of("title", new TextNode("x"))),
                List.of(TITLE, PatchFieldSpec.scalar("title", "summary")),
                IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("title");
    }

    // ---------------------------------------------------------------- helpers

    private static EntityPairSnapshot snapshotOf(Map<String, JsonNode> fields) {
        return EntityPairSnapshot.of(PAIR_ID, entityOf(fields));
    }

    private static CanonEntity entityOf(Map<String, JsonNode> fields) {
        return new CanonEntity(
                "OPS-1", "issue", Instant.parse("2026-01-01T00:00:00Z"), false,
                Map.of(), new LinkedHashMap<>(fields), 1);
    }

    /** An entity whose links live in {@code links()}, where D7 puts them. */
    private static CanonEntity entityWithLinks(Map<String, List<String>> links) {
        return new CanonEntity(
                "OPS-1", "issue", Instant.parse("2026-01-01T00:00:00Z"), false,
                new LinkedHashMap<>(links), Map.of(), 1);
    }

    private static ArrayNode array(String... values) {
        ArrayNode node = MAPPER.createArrayNode();
        for (String value : values) {
            node.add(value);
        }
        return node;
    }
}
