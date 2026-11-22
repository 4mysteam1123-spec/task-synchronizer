package org.tasksyncronizer.core.mapping;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.RevisionRef;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;

/**
 * Walking one entity's history through a flow's mapping (D84, D86, D135).
 *
 * <p>The sequence lives here rather than in each of its callers, because a
 * second loop over the same history is not a second copy of a few lines — it is
 * a second answer about what the history did, and the dry run's answer would
 * differ from the transfer's on the first entity where nobody could tell any
 * more (DRY-14).
 *
 * <p>Lazily, one step at a time, and that is load-bearing rather than tidy: the
 * transfer writes each patch to the receiving system before the next revision is
 * read, and a read that fails at revision five must leave the four already
 * written where they are (DRY-10). Computing the whole feed first would make a
 * failure anywhere undo the writes that had succeeded — writes no rollback can
 * take back.
 */
class RevisionReplayTest {

    private static final MappingComputer COMPUTER =
            new MappingComputer(CrossFlowValueSource.noSubscriptions());

    private static final SideMapping SOURCE = side("""
            {
              "canonFields": {"title": {"kind": "scalar"}, "status": {"kind": "scalar"}},
              "read": {"title": "summary", "status": "state"},
              "write": {}
            }
            """);

    private static final SideMapping TARGET = side("""
            {
              "canonFields": {"title": {"kind": "scalar"}, "status": {"kind": "scalar"}},
              "read": {},
              "write": {"title": "System.Title", "status": "System.State"}
            }
            """);

    /** Four states of one entity: only the second and the fourth change anything. */
    private static final Map<String, String> STATES = new LinkedHashMap<>(Map.of(
            "1", "{\"summary\": \"Milestone\", \"state\": \"open\"}",
            "2", "{\"summary\": \"Milestone 1\", \"state\": \"open\"}",
            "3", "{\"summary\": \"Milestone 1\", \"state\": \"open\"}",
            "4", "{\"summary\": \"Milestone 1\", \"state\": \"shut\"}"));

    private static final List<RevisionRef> HISTORY = List.of(
            revision("1"), revision("2"), revision("3"), revision("4"));

    private static RevisionRef revision(String number) {
        return new RevisionRef(number, Instant.parse("2026-09-0" + number + "T00:00:00Z"));
    }

    /** Reads what a source system would answer, and records what was asked of it. */
    private static final class Recorded implements RevisionSource {

        private final List<String> reads = new ArrayList<>();
        private final String failsOn;

        Recorded(String failsOn) {
            this.failsOn = failsOn;
        }

        @Override
        public List<RevisionRef> revisions(String entityId, Optional<String> sinceRevision) {
            // A connector that cannot narrow server-side hands back the whole
            // history, which is what the anchor truncation exists for (D110).
            return HISTORY;
        }

        @Override
        public ExternalEntity at(String entityId, String revision) {
            reads.add(revision);
            if (revision.equals(failsOn)) {
                throw new IllegalStateException("the source refused revision " + revision);
            }
            return new ExternalEntity(entityId, Instant.parse("2026-09-06T00:00:00Z"), false,
                    json(STATES.get(revision)));
        }
    }

    private static RevisionReplay replay(RevisionSource source) {
        return new RevisionReplay(COMPUTER, source, "7", SOURCE, TARGET,
                UserIdentityResolver.empty(), UserIdentityResolver.empty(),
                EnumDictionary.empty(), EnumDictionary.empty());
    }

    @Test
    void everyStepIsThePatchBetweenNeighbouringRevisions() {
        RevisionReplay replay = replay(new Recorded(null));
        List<RevisionReplay.Step> steps = new ArrayList<>();

        replay.from(replay.stateAt("1"), HISTORY.subList(1, HISTORY.size())).forEachRemaining(steps::add);

        assertThat(steps).extracting(step -> step.revision().revision()).containsExactly("2", "3", "4");
        assertThat(nativeFieldsOf(steps.get(0))).containsExactly("System.Title");
        assertThat(steps.get(1).patch().patch())
                .as("a revision that changed nothing the mapping carries produces no patch")
                .isEmpty();
        assertThat(nativeFieldsOf(steps.get(2))).containsExactly("System.State");
    }

    @Test
    void aStepIsComputedOnlyWhenItIsAskedFor() {
        Recorded source = new Recorded(null);
        RevisionReplay replay = replay(source);

        var steps = replay.from(replay.stateAt("1"), HISTORY.subList(1, HISTORY.size()));
        steps.next();

        assertThat(source.reads)
                .as("a caller that writes each patch before the next is read must not have the whole"
                        + " history read out from under it")
                .containsExactly("1", "2");
    }

    @Test
    void aRefusalPartWayThroughLeavesTheStepsAlreadyComputedAlone() {
        RevisionReplay replay = replay(new Recorded("4"));
        List<RevisionReplay.Step> taken = new ArrayList<>();

        var steps = replay.from(replay.stateAt("1"), HISTORY.subList(1, HISTORY.size()));
        assertThatThrownBy(() -> {
            while (steps.hasNext()) {
                taken.add(steps.next());
            }
        }).isInstanceOf(IllegalStateException.class);

        assertThat(taken).extracting(step -> step.revision().revision()).containsExactly("2", "3");
    }

    @Test
    void theHistoryAfterAnAnchorDropsTheAnchorAndEverythingBeforeIt() {
        RevisionReplay replay = replay(new Recorded(null));

        assertThat(replay.historyAfter("2"))
                .extracting(RevisionRef::revision)
                .containsExactly("3", "4");
    }

    @Test
    void aConnectorThatAlreadyNarrowedTheHistoryIsNotTruncatedTwice() {
        RevisionReplay replay = new RevisionReplay(COMPUTER, new RevisionSource() {

            @Override
            public List<RevisionRef> revisions(String entityId, Optional<String> sinceRevision) {
                return HISTORY.subList(2, HISTORY.size());
            }

            @Override
            public ExternalEntity at(String entityId, String revision) {
                throw new UnsupportedOperationException();
            }
        }, "7", SOURCE, TARGET, UserIdentityResolver.empty(), UserIdentityResolver.empty(),
                EnumDictionary.empty(), EnumDictionary.empty());

        assertThat(replay.historyAfter("2"))
                .extracting(RevisionRef::revision)
                .containsExactly("3", "4");
    }

    private static final SideMapping ENUM_TARGET = side("""
            {
              "canonFields": {"title": {"kind": "scalar"}, "status": {"kind": "enum"}},
              "enumMap": {"status": {"Active": "open"}},
              "read": {},
              "write": {"title": "System.Title",
                        "status": [{"nativeField": "System.State", "expression": "$mapEnum($)"}]}
            }
            """);

    /** Status goes somewhere the target cannot follow at 2, stays there at 3, and comes back at 4. */
    private static final Map<String, String> GAPPED = Map.of(
            "1", "{\"summary\": \"Milestone\", \"state\": \"open\"}",
            "2", "{\"summary\": \"Milestone\", \"state\": \"shut\"}",
            "3", "{\"summary\": \"Milestone 1\", \"state\": \"shut\"}",
            "4", "{\"summary\": \"Milestone 1\", \"state\": \"open\"}");

    @Test
    void aGapIsNotTheBaseOfTheNextStepSoItIsTriedAgainAndCarriedOnceItResolves() {
        RevisionReplay replay = new RevisionReplay(COMPUTER, new RevisionSource() {

            @Override
            public List<RevisionRef> revisions(String entityId, Optional<String> sinceRevision) {
                return HISTORY;
            }

            @Override
            public ExternalEntity at(String entityId, String revision) {
                return new ExternalEntity(entityId, Instant.parse("2026-09-06T00:00:00Z"), false,
                        json(GAPPED.get(revision)));
            }
        }, "7", SOURCE, ENUM_TARGET, UserIdentityResolver.empty(), UserIdentityResolver.empty(),
                EnumDictionary.empty(), EnumDictionary.empty());
        List<RevisionReplay.Step> steps = new ArrayList<>();

        replay.from(replay.stateAt("1"), HISTORY.subList(1, HISTORY.size())).forEachRemaining(steps::add);

        assertThat(steps.get(0).patch().holes()).containsExactly("status");
        assertThat(steps.get(0).carried().values())
                .as("what went, and nothing the target never got (IL-22)")
                .doesNotContainKey("status");
        assertThat(steps.get(1).patch().holes())
                .as("not carried at 2, so not the base at 3: tried again, raised again")
                .containsExactly("status");
        assertThat(nativeFieldsOf(steps.get(2)))
                .as("IL-22.5: resolvable again at 4, and carried by 4's own patch")
                .containsExactly("System.State");
        assertThat(steps.get(2).patch().holes()).isEmpty();
    }

    private static List<String> nativeFieldsOf(RevisionReplay.Step step) {
        return step.patch().patch().orElseThrow().changes().stream()
                .map(CanonFieldChange::nativeField)
                .toList();
    }
}
