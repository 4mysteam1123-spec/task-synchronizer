package org.tasksyncronizer.core.mapping;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CanonFieldChange;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;

/**
 * The composition of a link change, computed where every other patch is
 * computed (D135) and no longer inside the phase that writes it.
 *
 * <p>It takes the sets the receiving side holds and should hold — already
 * translated into that side's identifiers, which is {@code entity_pair}'s
 * answer and not the mapping's — and produces what {@code update} carries:
 * the structural added/removed pair of D117 for a {@code cardinality: many}
 * field, and the single value for a {@code one} field, including the explicit
 * null that clears it (LINK-22).
 */
class LinkPatchTest {

    private static final MappingComputer COMPUTER =
            new MappingComputer(CrossFlowValueSource.noSubscriptions());

    private static final SideMapping TARGET = side("""
            {
              "canonFields": {
                "parent": {"kind": "link", "cardinality": "one"},
                "blocks": {"kind": "link", "cardinality": "many"},
                "title": {"kind": "scalar"}
              },
              "read": {},
              "write": {
                "parent": "System.Parent",
                "blocks": "System.Blocks",
                "title": "System.Title"
              }
            }
            """);

    @Test
    void aFirstLinkIsEverythingAddedAndNothingRemoved() {
        PatchComputation computed = COMPUTER.linkPatchOf(TARGET,
                Map.of(), Map.of("blocks", List.of("T-1", "T-2")),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(changeOf(computed, "blocks")).isInstanceOfSatisfying(
                CanonFieldChange.LinkSetChange.class, change -> {
                    assertThat(change.nativeField()).isEqualTo("System.Blocks");
                    assertThat(change.added()).extracting(node -> node.asText())
                            .containsExactly("T-1", "T-2");
                    assertThat(change.removed()).isEmpty();
                });
    }

    @Test
    void aTargetThatWentAwayIsRemovedAndTheOnesThatStayedAreNotResent() {
        PatchComputation computed = COMPUTER.linkPatchOf(TARGET,
                Map.of("blocks", List.of("T-1", "T-2")), Map.of("blocks", List.of("T-2", "T-3")),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(changeOf(computed, "blocks")).isInstanceOfSatisfying(
                CanonFieldChange.LinkSetChange.class, change -> {
                    assertThat(change.added()).extracting(node -> node.asText()).containsExactly("T-3");
                    assertThat(change.removed()).extracting(node -> node.asText()).containsExactly("T-1");
                });
    }

    @Test
    void theSameTargetsInAnotherOrderAreNoChangeAtAll() {
        // LINK-20.2. Compared by order, a system that returns its links in no
        // fixed order produces a write on every tick, for ever.
        PatchComputation computed = COMPUTER.linkPatchOf(TARGET,
                Map.of("blocks", List.of("T-1", "T-2")), Map.of("blocks", List.of("T-2", "T-1")),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(computed.patch()).isEmpty();
    }

    @Test
    void aSingleValuedLinkThatMovedCarriesTheNewTargetAlone() {
        PatchComputation computed = COMPUTER.linkPatchOf(TARGET,
                Map.of("parent", List.of("T-1")), Map.of("parent", List.of("T-9")),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(changeOf(computed, "parent")).isInstanceOfSatisfying(
                CanonFieldChange.ResolvedValue.class, change -> {
                    assertThat(change.nativeField()).isEqualTo("System.Parent");
                    assertThat(change.nativeValue().asText()).isEqualTo("T-9");
                });
    }

    @Test
    void aSingleValuedLinkClearedToNothingIsWrittenAsAnExplicitNull() {
        // LINK-22: a cleared `cardinality: one` link is the same removal as any
        // other and travels the same way. Left out of the patch, the receiving
        // side would keep pointing at a record the source no longer names.
        PatchComputation computed = COMPUTER.linkPatchOf(TARGET,
                Map.of("parent", List.of("T-1")), Map.of(),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(changeOf(computed, "parent")).isInstanceOfSatisfying(
                CanonFieldChange.ResolvedValue.class, change ->
                        assertThat(change.nativeValue().isNull()).isTrue());
    }

    @Test
    void aFieldThatNeverNamedATargetAndStillDoesNotIsNotWrittenAtAll() {
        // The creation case: clearing a link the record never had is a write
        // that says nothing, and on a backfill it is one such write per record.
        PatchComputation computed = COMPUTER.linkPatchOf(TARGET,
                Map.of(), Map.of("parent", List.of()),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(computed.patch()).isEmpty();
    }

    @Test
    void aScalarFieldTakesNoPartHoweverItsValuesStand() {
        PatchComputation computed = COMPUTER.linkPatchOf(TARGET,
                Map.of(), Map.of("title", List.of("not a link")),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(computed.patch()).isEmpty();
    }

    @Test
    void aLinkFieldTheReceivingSideDoesNotWriteProducesNothing() {
        SideMapping readOnly = side("""
                {"canonFields": {"parent": {"kind": "link", "cardinality": "one"}},
                 "read": {"parent": "System.Parent"}, "write": {}}
                """);

        PatchComputation computed = COMPUTER.linkPatchOf(readOnly,
                Map.of(), Map.of("parent", List.of("T-1")),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(computed.patch()).isEmpty();
    }

    private static CanonFieldChange changeOf(PatchComputation computed, String canonField) {
        return computed.patch().orElseThrow().changes().stream()
                .filter(change -> change.canonField().equals(canonField))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "no change for '" + canonField + "' in " + computed.patch()));
    }
}
