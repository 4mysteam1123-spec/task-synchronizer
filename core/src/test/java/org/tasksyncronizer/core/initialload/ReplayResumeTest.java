package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.attachments.AttachmentRefRepository;
import org.tasksyncronizer.core.attachments.StoredAttachmentIntake;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.connector.CircuitOpenException;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 8.4–8.6: a replay the process died in the middle of is picked up from
 * the revision it had applied — not from the first, which would rewrite history
 * already written, and not from the latest, which is the collapsed creation
 * D84 forbids.
 */
class ReplayResumeTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final RevisionReplayProgressRepository replayProgress = new RevisionReplayProgressRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC),
            DeferredOperations.unavailable());
    private final List<RaisedIncident> incidents = new ArrayList<>();

    @Test
    void theRemainingRevisionsAreAppliedAndTheReplayIsCompleted() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();
        halfDoneReplay(flowId, "EXT-1", "own-1", "r1");

        int resumed = resumer(system).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl());

        assertThat(resumed)
                .as("counted in entities, which is the unit the batch's budget is in — a record with "
                        + "a deep history is one record, not one per revision")
                .isEqualTo(1);
        assertThat(system.writes())
                .as("the counterpart already exists; what is left is the updates")
                .containsExactly("update own-1", "update own-1");
        assertThat(system.anchorsAskedFor())
                .as("the connector is asked for what comes after the revision we stopped at")
                .containsExactly(Optional.of("r1"));
        assertThat(replayProgress.find(dsl(), flowId, TASK, "EXT-1"))
                .hasValueSatisfying(progress -> {
                    assertThat(progress.lastAppliedRevision()).isEqualTo("r3");
                    assertThat(progress.creationComplete()).isTrue();
                });
    }

    @Test
    void anAppliedRevisionIsNeverAppliedTwice() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();
        halfDoneReplay(flowId, "EXT-1", "own-1", "r2");

        resumer(system).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl());

        assertThat(system.patches())
                .as("r3 and nothing before it")
                .singleElement()
                .satisfies(patch -> assertThat(patch.changes())
                        .extracting(change -> change.canonField())
                        .as("IL-22.6: from an empty base, so r3 whole — the state at r2 does not say"
                                + " which of its fields the target received")
                        .containsExactly("title", "status"));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("IL-22.6: a resume with nothing left does not take the anchor's gap for delivered")
    void aResumeWithNothingLeftDoesNotTakeTheAnchorsGapForDelivered() {
        // The node stopped after the last revision's progress committed and
        // before the creation was completed: nothing is left to apply, and the
        // anchor's state says nothing about which of its fields went.
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first draft", "open")
                .withRevision("r2", "first draft", "open")
                .withRevision("r3", "second draft", "blocked");

        ResumedReplay resumed = creator(system).resumeFrom(
                flowId, TASK, UUID.randomUUID(), SideLabel.B, "EXT-1", "own-1", "r3", dsl());

        assertThat(resumed.complete()).isTrue();
        assertThat(resumed.applied().fields().get("status").asText())
                .as("what the target holds, read once — not the source's BLOCKED, which never went")
                .isEqualTo("OPEN");
        assertThat(system.reads()).containsExactly("own-1");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("IL-22.6: a resume with nothing left carries the anchor once its value resolves")
    void aResumeWithNothingLeftCarriesTheAnchorOnceItsValueResolves() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first draft", "open")
                .withRevision("r2", "first draft", "open")
                .withRevision("r3", "second draft", "blocked");
        long version = configs.versionOf(dsl(), flowId).orElseThrow();
        configs.save(dsl(), flowId, document(flowDocument("\"stuck\": \"BLOCKED\"")), version);

        ResumedReplay resumed = creator(system).resumeFrom(
                flowId, TASK, UUID.randomUUID(), SideLabel.B, "EXT-1", "own-1", "r3", dsl());

        assertThat(system.patches())
                .as("the anchor rewritten whole from an empty base — idempotent for what the target holds")
                .singleElement()
                .satisfies(patch -> assertThat(patch.changes())
                        .filteredOn(change -> change.canonField().equals("status"))
                        .singleElement()
                        .satisfies(change -> assertThat(
                                ((org.tasksyncronizer.core.connector.CanonFieldChange.ResolvedValue) change)
                                        .nativeValue().asText()).isEqualTo("stuck")));
        assertThat(resumed.applied().fields().get("status").asText()).isEqualTo("BLOCKED");
        assertThat(system.reads()).isEmpty();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("IL-22.6: a gap left by a yielded replay is delivered by the resume's first patch")
    void aGapLeftByAYieldedReplayIsDeliveredOnResume() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first draft", "blocked")
                .withRevision("r2", "first draft", "blocked")
                .withRevision("r3", "second draft", "blocked");
        UUID pairId = UUID.randomUUID();
        CreatedCounterpart yielded = creator(system, 2).create(
                new LoadedRecord(flowId, TASK, SideLabel.B, system.getAtRevision("EXT-1", "r3")),
                pairId, CounterpartRecorder.ignoring(), dsl());
        assertThat(yielded.complete()).isFalse();

        long version = configs.versionOf(dsl(), flowId).orElseThrow();
        configs.save(dsl(), flowId, document(flowDocument("\"stuck\": \"BLOCKED\"")), version);
        ResumedReplay resumed = creator(system).resumeFrom(
                flowId, TASK, pairId, SideLabel.B, "EXT-1", "own-1", "r2", dsl());

        assertThat(system.patches().get(system.patches().size() - 1).changes())
                .filteredOn(change -> change.canonField().equals("status"))
                .singleElement()
                .satisfies(change -> assertThat(
                        ((org.tasksyncronizer.core.connector.CanonFieldChange.ResolvedValue) change)
                                .nativeValue().asText()).isEqualTo("stuck"));
        assertThat(resumed.applied().fields().get("status").asText()).isEqualTo("BLOCKED");
        assertThat(system.reads()).as("nothing left undelivered at the end").isEmpty();
    }

    @Test
    void aFinishedReplayIsNotPickedUpAgain() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();
        halfDoneReplay(flowId, "EXT-1", "own-1", "r3");
        replayProgress.creationComplete(dsl(), flowId, TASK, "EXT-1");

        assertThat(resumer(system).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl())).isZero();
        assertThat(system.writes()).isEmpty();
    }

    @Test
    void aResumedReplayThatExhaustsTheHistoryFinishesThePairsCreation() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();
        EntityPair pair = halfDoneReplay(flowId, "EXT-1", "own-1", "r1");

        resumer(system).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl());

        assertThat(pairs.find(dsl(), pair.id()))
                .hasValueSatisfying(reloaded -> assertThat(reloaded.state())
                        .as("the last revision is applied, so the pair resolves out of PENDING like "
                                + "any other creation (D12, D84)")
                        .isEqualTo(PairState.SYNCED));
        assertThat(new EntityPairSnapshotRepository(dsl()).findById(pair.id()))
                .hasValueSatisfying(snapshot -> {
                    assertThat(snapshot.fields())
                            .as("the state of the last applied revision, which is what every later "
                                    + "three-way comparison runs against (D87)")
                            .containsKey("title");
                    assertThat(snapshot.canonVersion()).isNotZero();
                });
    }

    @Test
    void aResumedReplayLeavesThePairsEstablishedLinkBaselineAlone() {
        // `EntityPairSnapshotRepository.save` writes the links column
        // unconditionally — it has to, or "these links were never established"
        // would be unreachable once anything had been (CANON-10) — so a caller
        // handing it `EntityPairSnapshot.of(...)`, whose links are "not
        // written", rolls the baseline back to NULL. This method is reached for
        // a pair that is no longer PENDING as well, and for one of those the
        // baseline is established: rolled back, the next comparison would align
        // the pair afresh off both sides and read a side whose links have since
        // moved as agreeing with the other.
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();
        EntityPair pair = halfDoneReplay(flowId, "EXT-1", "own-1", "r1");
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        UUID target = UUID.randomUUID();
        new EntityPairSnapshotRepository(dsl()).save(new org.tasksyncronizer.core.canon
                .EntityPairSnapshot(pair.id(), Map.of(), Map.of(),
                org.tasksyncronizer.core.canon.SnapshotLinks.of(
                        Map.of("parent", List.of(target))), 1));

        resumer(system).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl());

        assertThat(new EntityPairSnapshotRepository(dsl()).findById(pair.id()))
                .hasValueSatisfying(snapshot -> {
                    assertThat(snapshot.links().written()).isTrue();
                    assertThat(snapshot.links().targetsOf("parent")).containsExactly(target);
                });
    }

    @Test
    void aResumeThatYieldsAtItsRevisionBudgetLeavesThePairPending() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();
        EntityPair pair = halfDoneReplay(flowId, "EXT-1", "own-1", "r1");

        resumer(system, 1).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl());

        assertThat(pairs.find(dsl(), pair.id()))
                .hasValueSatisfying(reloaded -> assertThat(reloaded.state()).isEqualTo(PairState.PENDING));
        assertThat(replayProgress.find(dsl(), flowId, TASK, "EXT-1"))
                .hasValueSatisfying(progress -> {
                    assertThat(progress.lastAppliedRevision()).isEqualTo("r2");
                    assertThat(progress.creationComplete()).isFalse();
                });
    }

    @Test
    void aTransientFailureLeavesThePairResumableRatherThanParkingIt() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake() {
            @Override
            public void update(String id, EntityPatch patch) {
                throw new CircuitOpenException("jira", new IllegalStateException("open"));
            }
        }.withRevision("r1", "first draft", "open")
                .withRevision("r2", "second draft", "open");
        EntityPair pair = halfDoneReplay(flowId, "EXT-1", "own-1", "r1");

        assertThatThrownBy(() ->
                resumer(system).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl()))
                .as("an open circuit says 'not now', not 'never' (D19, D35)")
                .isInstanceOf(CircuitOpenException.class);

        assertThat(pairs.find(dsl(), pair.id()))
                .hasValueSatisfying(reloaded -> assertThat(reloaded.state())
                        .as("parked on a timeout, an ordinary network failure becomes a terminal "
                                + "state an operator has to clear by hand")
                        .isEqualTo(PairState.PENDING));
        assertThat(incidents).isEmpty();
        assertThat(replayProgress.find(dsl(), flowId, TASK, "EXT-1"))
                .hasValueSatisfying(progress -> assertThat(progress.creationComplete()).isFalse());
    }

    @Test
    void aRevisionThePruningSourceNoLongerHoldsMovesThePairToError() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();
        EntityPair pair = halfDoneReplay(flowId, "EXT-1", "own-1", "r0-pruned");

        resumer(system).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl());

        assertThat(pairs.find(dsl(), pair.id()))
                .hasValueSatisfying(reloaded -> assertThat(reloaded.state())
                        .as("restarting from the first revision rewrites applied history; jumping to "
                                + "the latest is the collapsed creation D84 forbids")
                        .isEqualTo(PairState.ERROR));
        assertThat(incidents).singleElement().satisfies(incident -> {
            assertThat(incident.classifier())
                    .as("D114's own classifier for a replay that cannot go on, rather than a "
                            + "transform that never failed")
                    .isEqualTo(IncidentClassifier.REVISION_REPLAY_BLOCKED);
            assertThat(incident.detail().canonicalJson()).contains("r0-pruned");
        });
        assertThat(system.writes()).isEmpty();
    }

    @Test
    void aParkedPairIsNotAttemptedAgainAndDoesNotWedgeTheBatch() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();
        EntityPair blocked = halfDoneReplay(flowId, "EXT-1", "own-1", "r0-pruned");
        halfDoneReplay(flowId, "EXT-2", "own-2", "r1");

        resumer(system).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl());
        List<Optional<String>> afterFirstBatch = system.anchorsAskedFor();

        // The pair is parked and its progress row stays — creation really is
        // unfinished. The next batch of the same load meets it again, and it is
        // the first row the query returns.
        assertThatCode(() -> resumer(system).resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl()))
                .as("a blocked pair must not stop the batch: this pass runs before the load, so the "
                        + "throw would take the index, the load and the link phase with it — and the "
                        + "flow's backfill would never finish at all (IL-17)")
                .doesNotThrowAnyException();

        assertThat(system.anchorsAskedFor())
                .as("and the refused call is not re-issued once per tick either")
                .isEqualTo(afterFirstBatch);
        assertThat(incidents)
                .as("nor is the same incident raised again — it was reported when it happened")
                .hasSize(1);
        assertThat(pairs.find(dsl(), blocked.id()))
                .hasValueSatisfying(reloaded -> assertThat(reloaded.state()).isEqualTo(PairState.ERROR));
        assertThat(replayProgress.find(dsl(), flowId, TASK, "EXT-2"))
                .as("the entity behind the parked one is still finished")
                .hasValueSatisfying(progress -> assertThat(progress.creationComplete()).isTrue());
    }

    @Test
    void theResumePassStopsAtItsBudget() {
        UUID flowId = flowMapping();
        RevisionCapableFake first = history();
        halfDoneReplay(flowId, "EXT-1", "own-1", "r1");
        halfDoneReplay(flowId, "EXT-2", "own-2", "r1");

        int resumed = resumer(first).resume(flowId, TASK, SideLabel.B, 1, Instant.MAX, dsl());

        assertThat(resumed)
                .as("a resume pass holds the flow's lock like any other pass, so it is bounded like one")
                .isEqualTo(1);
        assertThat(replayProgress.unfinished(dsl(), flowId, TASK, 10))
                .as("the second entity is left for the next batch")
                .singleElement()
                .satisfies(progress -> assertThat(progress.externalId()).isEqualTo("EXT-2"));
    }

    /**
     * IL-20.1 / LINK-32.1: the <b>other</b> place a load puts attachment
     * references on the books, and the only one for a deep history.
     *
     * <p>A record whose history is deeper than the batch's revision budget never
     * reaches {@code LoadMatcher.finish}: the creation returns early and this
     * pass finishes the pair. Without an intake here its references are on
     * nobody's books permanently — polling never delivers a record the load
     * created and nobody has edited since (CD-2), so the attachment job finds no
     * row and reports that there is nothing to carry, which is indistinguishable
     * from a record whose attachments have all arrived.
     */
    @Test
    void aReplayFinishedHerePutsTheRecordsAttachmentsOnTheBooks() {
        UUID flowId = flowMappingCarryingAttachments();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first draft", "open")
                .withRevisionAttaching("r2", "second draft", "open", "ATT-9");
        EntityPair pair = halfDoneReplay(flowId, "EXT-1", "own-1", "r1");
        AttachmentRefRepository carrier = new AttachmentRefRepository();

        new LoadReplayResumer(
                configs, replayProgress, pairs, lifecycle, creator(system),
                (ctx, incident) -> incidents.add(incident),
                Clock.systemUTC(), LoadedLinks.none(),
                new StoredAttachmentIntake(carrier, Clock.systemUTC()))
                .resume(flowId, TASK, SideLabel.B, 10, Instant.MAX, dsl());

        assertThat(carrier.ofPair(dsl(), pair.id()))
                .as("in the same unit of work as the pair's first snapshot and its move to SYNCED,"
                        + " for the reason the links are: committed apart, a SYNCED pair whose"
                        + " attachments nobody recorded is one every later pass reads as finished")
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.side()).isEqualTo(SideLabel.B);
                    assertThat(row.externalId()).isEqualTo("ATT-9");
                    assertThat(row.hashed())
                            .as("the reference is what a reading tick knows; the hash is the"
                                    + " attachment job's, later")
                            .isFalse();
                });
    }

    /** A pair whose counterpart exists and whose replay stopped after {@code lastApplied}. */
    private EntityPair halfDoneReplay(UUID flowId, String sourceId, String counterpartId, String lastApplied) {
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, counterpartId, sourceId));
        replayProgress.applied(dsl(), flowId, TASK, sourceId, lastApplied);
        return pair;
    }

    private LoadReplayResumer resumer(RevisionCapableFake system) {
        return resumer(system, InitialLoadBatchBudget.DEFAULT_REVISIONS);
    }

    private LoadReplayResumer resumer(RevisionCapableFake system, int revisionsPerBatch) {
        return new LoadReplayResumer(
                configs,
                replayProgress,
                pairs,
                lifecycle,
                creator(system, revisionsPerBatch),
                (ctx, incident) -> incidents.add(incident));
    }

    private LoadCounterpartCreator creator(RevisionCapableFake system) {
        return creator(system, InitialLoadBatchBudget.DEFAULT_REVISIONS);
    }

    private LoadCounterpartCreator creator(RevisionCapableFake system, int revisionsPerBatch) {
        return new LoadCounterpartCreator(
                configs,
                Connectors.of(Map.of("own-system", system, "jira", system)),
                UserIdentityResolvers.empty(),
                EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(),
                replayProgress,
                (ctx, incident) -> incidents.add(incident),
                LoadMetrics.none(),
                revisionsPerBatch);
    }

    private RevisionCapableFake history() {
        return new RevisionCapableFake()
                .withRevision("r1", "first draft", "open")
                .withRevision("r2", "second draft", "open")
                .withRevision("r3", "second draft", "in-progress");
    }

    private UUID flowMapping() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document(flowDocument("")), 0);
        return flowId;
    }

    /** @param ownExtra further own-side correspondences, after the two every flow has */
    private static String flowDocument(String ownExtra) {
        return ("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {"status": {"todo": "OPEN", "doing": "IN_PROGRESS"%s}},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum",
                                       "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}],
                            "status": [{"nativeField": "phase", "expression": "$mapEnum(phase)"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "status": [{"nativeField": "phase", "expression": "$mapEnum($)"}]
                          }},
                    "B": {"enumMap": {"status": {"open": "OPEN", "in-progress": "IN_PROGRESS", "blocked": "BLOCKED"}},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum",
                                       "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}]
                          },
                          "write": {
                            "title": [{"nativeField": "summary", "expression": "$"}],
                            "status": [{"nativeField": "state", "expression": "$mapEnum($)"}]
                          }}}}}}""").formatted(ownExtra.isEmpty() ? "" : ", " + ownExtra);
    }

    /** The same flow, with an attachment reference declared on the source side. */
    private UUID flowMappingCarryingAttachments() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "attachments": {"transferAttachments": true},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"},
                                          "attachments": {"kind": "attachmentRef"}},
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "attachments": [{"nativeField": "attachments",
                                             "expression": "attachments.{'id': id, 'fileName': name}"}]
                          }}}}}}"""), 0);
        return flowId;
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
