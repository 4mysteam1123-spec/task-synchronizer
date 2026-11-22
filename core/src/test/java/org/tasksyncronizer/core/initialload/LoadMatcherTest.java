package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CircuitOpenException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What happens to a record the load has read: recognized by the
 * {@code entity_pair} row that names it, or given a counterpart because no row
 * does (IL-18) — and, either way, never given a second one.
 *
 * <p>Every scenario that computed a declared key and resolved candidates from
 * an index went with the mechanism (IL-3…IL-7). What is left is the creation
 * path and the re-read of a page, which is where the interesting orderings are.
 */
class LoadMatcherTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC),
            org.tasksyncronizer.core.pair.DeferredOperations.unavailable());
    private final List<RaisedIncident> incidents = new ArrayList<>();
    private final List<String> created = new ArrayList<>();

    @Test
    void aRecordWithNoCandidateHasItsCounterpartCreated() {
        UUID flowId = flowSyncing();

        matcher().accept(record(flowId, "EXT-1"), dsl());

        assertThat(created).containsExactly("EXT-1");
        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1"))
                .hasValueSatisfying(pair ->
                        assertThat(pair.identity().externalIdA()).isEqualTo("own-99"));
    }

    @Test
    void thePairIsWrittenBeforeTheCounterpartIsCreated() {
        UUID flowId = flowSyncing();
        List<String> pairStateSeenByTheCreator = new ArrayList<>();

        LoadMatcher matcher = new LoadMatcher(configs, lifecycle, pairs,
                (record, pairId, recorder, context) -> {
                    // What the external system's create call sees of our state:
                    // the pair must already be there, or a crash here would
                    // leave an entity nothing names.
                    pairs.findBySideId(context, record.flowId(), record.selection(),
                                    record.side(), record.entity().id())
                            .ifPresent(pair -> pairStateSeenByTheCreator.add(
                                    String.valueOf(pair.identity().externalIdA())));
                    recorder.created("own-99");
                    return CreatedCounterpart.complete("own-99", canonOf(record));
                },
                (ctx, incident) -> incidents.add(incident));

        matcher.accept(record(flowId, "EXT-1"), dsl());

        assertThat(pairStateSeenByTheCreator)
                .as("the pair is reserved first, naming its source record and no counterpart yet")
                .containsExactly("null");
    }

    @Test
    void aRecordThatAlreadyHasAPairIsLeftAlone() {
        UUID flowId = flowSyncing();
        matcher().accept(record(flowId, "EXT-1"), dsl());
        created.clear();

        matcher().accept(record(flowId, "EXT-1"), dsl());

        assertThat(created)
                .as("a page re-read after a restart must not create a second counterpart")
                .isEmpty();
    }

    @Test
    void aCreatedPairIsSynchronizedWithASnapshotOfWhatWasApplied() {
        UUID flowId = flowSyncing();

        matcher().accept(record(flowId, "EXT-1"), dsl());

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        assertThat(pair.state())
                .as("creation succeeded, so the pair resolves out of PENDING like any other (D12)")
                .isEqualTo(PairState.SYNCED);
        assertThat(new EntityPairSnapshotRepository(dsl()).findById(pair.id()))
                .hasValueSatisfying(snapshot -> {
                    assertThat(snapshot.fields()).containsKey("title");
                    assertThat(snapshot.canonVersion())
                            .as("a canonized pair, not the zero of a pair that has never been")
                            .isNotZero();
                });
    }

    @Test
    void aCreationASkipRuleSuppressesWritesNothingAndParksThePair() {
        UUID flowId = flowSuppressingCreation();

        matcher().accept(record(flowId, "EXT-1"), dsl());

        assertThat(created)
                .as("D106: the suppressed operation is the creation itself, so nothing is written")
                .isEmpty();
        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1"))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.SKIPPED));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("IL-8.11: a pair whose permit was consumed is reported, never created again")
    void aPairReservedButNeverConfirmedIsReportedRatherThanCreatedAgain() {
        UUID flowId = flowSyncing();
        // What an interruption between the external create and the recording of
        // its id leaves behind: a pair naming its source record, nothing yet on
        // the other side, and no permit — it was taken away before the create.
        EntityPair reserved = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-1"));
        lifecycle.consumeCreatePermit(dsl(), reserved.id());

        matcher().accept(record(flowId, "EXT-1"), dsl());

        assertThat(created)
                .as("the counterpart may well exist; creating a second one is the duplicate the "
                        + "reservation order exists to prevent")
                .isEmpty();
        assertThat(incidents).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.CREATE_UNCONFIRMED);
            assertThat(incident.externalIdB()).isEqualTo("EXT-1");
        });
        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1"))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.PENDING));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("PAIR-7.4: a suppressed pair whose rule still matches stays SKIPPED, quietly")
    void aPairParkedByASkipRuleIsNotMistakenForAnUnconfirmedCreation() {
        UUID flowId = flowSuppressingCreation();
        matcher().accept(record(flowId, "EXT-1"), dsl());
        incidents.clear();

        matcher().accept(record(flowId, "EXT-1"), dsl());

        assertThat(incidents)
                .as("a SKIPPED pair names no counterpart on purpose, and nothing about it is unconfirmed")
                .isEmpty();
        assertThat(created).isEmpty();
        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1"))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.SKIPPED));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("PAIR-7.1 / IL-8.10: a suppressed record that left its rule is created in the same delivery")
    void aSuppressedRecordThatLeftItsRuleIsCreated() {
        UUID flowId = flowSuppressingCreation();
        matcher().accept(record(flowId, "EXT-1"), dsl());
        EntityPair skipped = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        incidents.clear();

        boolean wrote = matcher().accept(record(flowId, "EXT-1", "backlog"), dsl());

        assertThat(wrote).isTrue();
        assertThat(created)
                .as("§9.7: the draft left, so it is created on the tick that saw it leave")
                .containsExactly("EXT-1");
        EntityPair after = pairs.find(dsl(), skipped.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(PairState.SYNCED);
        assertThat(after.identity().externalIdA()).isEqualTo("own-99");
        assertThat(incidents).isEmpty();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("IL-8.8 / IL-8.9: a permitted reservation is created onto, never a second row")
    void aPermittedReservationIsCreatedOnto() {
        UUID flowId = flowSyncing();
        // What an interruption between the reservation's commit and the
        // consumption of its permit leaves behind.
        EntityPair reserved = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-1"));

        boolean wrote = matcher().accept(record(flowId, "EXT-1"), dsl());

        assertThat(wrote).isTrue();
        assertThat(created).containsExactly("EXT-1");
        EntityPair after = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        assertThat(after.id()).isEqualTo(reserved.id());
        assertThat(after.state()).isEqualTo(PairState.SYNCED);
        assertThat(pairs.createPermittedAt(dsl(), reserved.id())).isEmpty();
        assertThat(incidents)
                .as("no create was ever issued for it, so nothing about it is unconfirmed (OPS-5.6)")
                .isEmpty();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("OPS-5.1: CREATE_UNCONFIRMED says a create was issued, and names no batch")
    void theUnconfirmedCreationSaysACreateWasIssued() {
        UUID flowId = flowSyncing();
        EntityPair reserved = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-1"));
        lifecycle.consumeCreatePermit(dsl(), reserved.id());

        matcher().accept(record(flowId, "EXT-1"), dsl());

        assertThat(incidents).singleElement().satisfies(incident ->
                assertThat(incident.detail().fields().get("message"))
                        .startsWith("a create was issued for this record's counterpart and its outcome is unknown")
                        .doesNotContain("batch"));
    }

    @Test
    void aCreationThatNeverReachedTheTargetSystemReleasesItsReservation() {
        UUID flowId = flowSyncing();
        LoadMatcher matcher = matcher((record, pairId, recorder, context) -> {
            throw new CounterpartNotAttemptedException("the circuit is open",
                    new CircuitOpenException("jira", new IllegalStateException("open")));
        });

        assertThatThrownBy(() -> matcher.accept(record(flowId, "EXT-1"), dsl()))
                .as("the failure belongs to the batch's retry tiers (D35), not to a swallow here")
                .isInstanceOf(CounterpartNotAttemptedException.class);

        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1"))
                .as("nothing was written to the target system, so there is no uncertainty to record")
                .isEmpty();
    }

    @Test
    void aRecordWhoseCreationWasNeverAttemptedIsLoadedNormallyOnTheNextBatch() {
        UUID flowId = flowSyncing();
        LoadMatcher failing = matcher((record, pairId, recorder, context) -> {
            throw new CounterpartNotAttemptedException("rate limited",
                    new TransientConnectorException("429"));
        });
        try {
            failing.accept(record(flowId, "EXT-1"), dsl());
        } catch (CounterpartNotAttemptedException expected) {
            // the batch aborts; the next one re-reads this page
        }
        incidents.clear();

        matcher().accept(record(flowId, "EXT-1"), dsl());

        assertThat(created)
                .as("a record whose counterpart was never created is created now, rather than being "
                        + "reported as an entity an operator should go and find")
                .containsExactly("EXT-1");
        assertThat(incidents).isEmpty();
    }

    private LoadMatcher matcher() {
        return matcher((record, pairId, recorder, context) -> {
            created.add(record.entity().id());
            recorder.created("own-99");
            return CreatedCounterpart.complete("own-99", canonOf(record));
        });
    }

    private LoadMatcher matcher(CounterpartCreator creator) {
        return new LoadMatcher(configs, lifecycle, pairs, creator, (ctx, incident) -> incidents.add(incident));
    }

    /** What a creator hands back: the state it actually applied (D87). */
    private static org.tasksyncronizer.core.canon.CanonEntity canonOf(LoadedRecord record) {
        return new org.tasksyncronizer.core.canon.CanonEntity(
                record.entity().id(), record.selection(), record.entity().updatedAt(), false,
                java.util.Map.of(), java.util.Map.of("title", MAPPER.getNodeFactory().textNode("an issue")), 1);
    }

    private static LoadedRecord record(UUID flowId, String id) {
        return record(flowId, id, "draft");
    }

    private static LoadedRecord record(UUID flowId, String id, String state) {
        var payload = MAPPER.createObjectNode().put("state", state);
        return new LoadedRecord(flowId, TASK, SideLabel.B,
                new ExternalEntity(id, Instant.parse("2026-01-01T00:00:00Z"), false, payload));
    }

    /**
     * Task 2.3: a rule the platform could not evaluate at all does not suppress
     * the record — and does not pass unmentioned either (PAIR-6.3, OPS-6.1).
     *
     * <p>Before the intake point existed this outcome was carried on the gate's
     * result and dropped by every caller. The record flowing on is the easy
     * half; the half that matters is that the analyst's rule is silently not in
     * force, which is exactly the moment an operator has to hear about it.
     */
    @Test
    void aRuleThatCouldNotBeEvaluatedIsReportedAndTheRecordIsStillCreated() {
        UUID flowId = flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {
                    "skipRules": [{"condition": "$number(state) > 1", "appliesTo": "toOwn"}]}}}""");

        matcher().accept(record(flowId, "EXT-1"), dsl());

        assertThat(created)
                .as("a rule nobody could evaluate must not filter out the records it was pointed at")
                .containsExactly("EXT-1");
        assertThat(incidents).singleElement().satisfies(incident -> {
            assertThat(incident.pairId()).isNotNull();
            assertThat(incident.detail().fields()).containsKey("message");
        });
    }

    /** A flow whose rule suppresses creation of records still in draft (§9.7). */
    private UUID flowSuppressingCreation() {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {
                    "skipRules": [{"condition": "state = 'draft'", "appliesTo": "toOwn"}]}}}""");
    }

    private UUID flowSyncing() {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");
    }

    private UUID flow(String json) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document(json), 0);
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
