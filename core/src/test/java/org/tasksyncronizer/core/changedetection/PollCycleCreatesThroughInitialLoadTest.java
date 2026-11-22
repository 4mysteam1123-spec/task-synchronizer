package org.tasksyncronizer.core.changedetection;

import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.CapturedLogs;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 8.1c and 8.1d: what the cycle does with the records it finds (CD-18,
 * CD-19).
 *
 * <p>The whole cycle here, against a real {@code LoadMatcher} over a real
 * {@code LoadCounterpartCreator} and a real target system — because the claim
 * being made is precisely that there is <b>one</b> creation path and this is it.
 * Proved with a recording sink, the claim would be that the cycle calls
 * something, which is not the same thing at all: a second creation path would
 * duplicate the reserve-before-create ordering that makes an interrupted create
 * recoverable, and two copies of that ordering could not be told apart
 * afterwards.
 */
class PollCycleCreatesThroughInitialLoadTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-04T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final WatermarkRepository watermarks = new WatermarkRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final List<RaisedIncident> incidents = new ArrayList<>();

    /** CD-18.1. */
    @Test
    void aRecordNoPairNamesGetsACounterpartByTheBackfillsOwnPath() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));

        cycle(own, external).run(flowId, dsl());

        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1"))
                .as("reserve-before-create, the counterpart id recorded the moment create returned, "
                        + "and the pair SYNCED against the state actually applied (D87)")
                .hasValueSatisfying(pair -> {
                    assertThat(pair.state()).isEqualTo(PairState.SYNCED);
                    assertThat(pair.identity().idOn(SideLabel.A)).isNotNull();
                });
        assertThat(recordsIn(own)).hasSize(1);
    }

    /** CD-18.1: the pair's first snapshot is the state that was actually applied. */
    @Test
    void theNewPairsSnapshotIsTheStateThatWasApplied() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));

        cycle(own, external).run(flowId, dsl());

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        assertThat(new EntityPairSnapshotRepository(dsl()).findById(pair.id()))
                .hasValueSatisfying(snapshot -> {
                    assertThat(snapshot.canonVersion())
                            .as("a present snapshot is not a canonized pair; the version is what says so")
                            .isNotZero();
                    assertThat(snapshot.fields()).containsKey("title");
                });
    }

    /**
     * CD-19.1. The cycle does not apply a change to an already-paired record
     * <em>itself</em>: it hands the record over, and this deployment has been
     * given no applier ({@link org.tasksyncronizer.core.changeapplication.ChangeApplication#none()}),
     * so nothing is written to the counterpart and the pair's snapshot is left
     * where it was.
     *
     * <p>Still the claim it always was, and still worth making: what is proved
     * here is that detecting writes nothing on its own — that the applying half
     * is a collaborator and not a branch inside this loop. A snapshot advanced
     * here would mark as reconciled a change nothing applied. What the applier
     * does when there <em>is</em> one is
     * {@code PollCycleAppliesDetectedChangesTest}'s.
     */
    @Test
    void aChangeToAnAlreadyPairedRecordWritesNothingWhenNoApplierIsDeployed() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        cycle(own, external).run(flowId, dsl());

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        EntityPairSnapshot before = new EntityPairSnapshotRepository(dsl()).findById(pair.id()).orElseThrow();
        int createdByTheFirstCycle = recordsIn(own).size();
        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "in-progress"));

        cycle(own, external).run(flowId, dsl());

        assertThat(recordsIn(own))
                .as("the record is paired, so there is nothing to create")
                .hasSize(createdByTheFirstCycle);
        assertThat(own.patchesReceived())
                .as("the cycle detects; applying is `change-application`'s, and this deployment "
                        + "was given none")
                .isEmpty();
        assertThat(new EntityPairSnapshotRepository(dsl()).findById(pair.id()))
                .hasValueSatisfying(after -> assertThat(after.fieldHashes())
                        .as("the change was not applied, so it must stay outstanding")
                        .isEqualTo(before.fieldHashes()));
    }

    /**
     * CD-19.1, second half. Holding the watermark back at the first paired
     * record is not the conservative option, it is the broken one: after a
     * backfill nearly everything is paired, so the watermark would stop for
     * ever, the query window would grow without bound and the staleness alert
     * would burn permanently while saying nothing.
     */
    @Test
    void theWatermarkAdvancesPastAPairedRecordAllTheSame() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        cycle(own, external).run(flowId, dsl());
        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));

        cycle(own, external).run(flowId, dsl());

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE))
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.value()).isEqualTo(NOON.plusSeconds(600)));
    }

    /**
     * IL-8.7: a creation the receiving system refuses by name does not stop the
     * unit. Thrown past the sink, the refusal unwound the poll of that
     * (selection, side) short of the watermark, and the next cycle met the same
     * record and fell over again — nothing behind it was ever detected.
     */
    @Test
    void aRefusedCreationParksItsPairAndTheUnitGoesOn() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build().refuseNextCreations(1);
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("refused", "open"))
                .seed("EXT-2", NOON.plusSeconds(60), payload("accepted", "open"));

        cycle(own, external).run(flowId, dsl());

        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1"))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.ERROR));
        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-2"))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.SYNCED));
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE))
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.value()).isEqualTo(NOON.plusSeconds(60)));
        assertThat(incidents)
                .extracting(RaisedIncident::classifier)
                .containsExactly(org.tasksyncronizer.core.operatorconsole.IncidentClassifier.CREATE_REFUSED);
    }

    /** CD-4.1 through the real path: the same record twice creates one counterpart. */
    @Test
    void aRecordRedeliveredByTheOverlapWindowIsNotCreatedTwice() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));

        cycle(own, external).run(flowId, dsl());
        cycle(own, external).run(flowId, dsl());

        assertThat(recordsIn(own))
                .as("re-delivery is the price of the overlap window; creating twice would be the bug "
                        + "idempotency exists to rule out")
                .hasSize(1);
    }

    /**
     * CD-18.2. The cycle defines no handling of its own for the window between
     * reserving a pair and recording the counterpart's id — it reaches the same
     * path the backfill does, and that path's answer is the answer.
     *
     * <p>A pair left in {@code PENDING} naming only its source record is exactly
     * what an interruption in that window leaves behind. What must <b>not</b>
     * happen is a second counterpart: the contract offers no way to ask the
     * target system which record it created, so the uncertainty is reported
     * (`CREATE_UNCONFIRMED`) rather than resolved by guessing.
     */
    @Test
    void aCreationInterruptedBeforeItsIdWasRecordedIsReportedRatherThanRetried() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        // The reservation an interrupted create leaves: the pair exists, names
        // the source record, names no counterpart, and carries no permit — it
        // was taken away before the create was issued (PAIR-25).
        org.tasksyncronizer.core.pair.EntityPair reserved = lifecycle.createPending(dsl(),
                new org.tasksyncronizer.core.pair.EntityPairIdentity(flowId, TASK, null, "EXT-1"));
        lifecycle.consumeCreatePermit(dsl(), reserved.id());

        cycle(own, external).run(flowId, dsl());

        assertThat(recordsIn(own))
                .as("a counterpart may already exist under an id nothing knows; creating a second "
                        + "one cannot be undone")
                .isEmpty();
        assertThat(incidents).extracting(RaisedIncident::classifier).contains(IncidentClassifier.CREATE_UNCONFIRMED);
    }

    /**
     * CD-19.2. The remedy for the window this delivery leaves open: wind the
     * watermark back once, by hand, when the applying half ships. Safe by
     * construction rather than by luck — re-processing a record the engine has
     * already handled leaves the system exactly as it was (CD-4).
     */
    @Test
    void windingTheWatermarkBackRereadsTheWindowAndChangesNothingThatWasAlreadyDone() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        cycle(own, external).run(flowId, dsl());
        List<String> afterTheFirstPass = recordsIn(own);

        // What the documented operator procedure does, in one statement.
        dsl().execute("update watermark set watermark = timestamptz '1970-01-01 00:00:00+00'"
                + " where flow_id = ?", flowId);
        cycle(own, external).run(flowId, dsl());

        assertThat(recordsIn(own))
                .as("the whole window is read again and nothing is created twice; that is what makes "
                        + "the rewind a remedy rather than a second problem")
                .isEqualTo(afterTheFirstPass);
        assertThat(own.patchesReceived()).isEmpty();
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE))
                .as("and the cursor comes back to where the data puts it")
                .hasValueSatisfying(recorded -> assertThat(recorded.value()).isEqualTo(NOON));
    }

    /**
     * A cycle that created nothing and attached nothing writes nothing at INFO
     * (#96). The overlap window re-delivers records every cycle, so
     * a record read is what a quiet source looks like, not work — and a
     * heartbeat at INFO on every tick of every flow is a log in which the lines
     * that matter cannot be found. What the applier carries it says itself, and
     * each counterpart created is said at DEBUG — the cycle's INFO summary is
     * where their number is.
     */
    @Test
    void aCycleThatOnlyReReadTheOverlapWindowSaysNothingAtInfo() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        cycle(own, external).run(flowId, dsl());

        List<ILoggingEvent> lines = CapturedLogs.of(PollMergeCycle.class,
                () -> cycle(own, external).run(flowId, dsl()));

        assertThat(lines)
                .as("the redelivered record was read, and that is still not news; a WARN about"
                        + " the document is a different question and stays where it is")
                .noneMatch(line -> line.getLevel() == Level.INFO);
        assertThat(lines)
                .as("the cycle still accounts for itself, one level down")
                .extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(message -> assertThat(message).contains("poll cycle finished", "0 counterpart(s) created"));
    }

    /** A cycle that created a counterpart is worth a line at INFO (#96). */
    @Test
    void aCycleThatCreatedACounterpartSummarizesItselfAtInfo() {
        UUID flowId = flowMapping();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));

        List<ILoggingEvent> lines = CapturedLogs.of(PollMergeCycle.class,
                () -> cycle(own, external).run(flowId, dsl()));

        assertThat(lines)
                .filteredOn(line -> line.getLevel() == Level.INFO)
                .extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(message -> assertThat(message).contains("1 counterpart(s) created"));
    }

    /**
     * What the target system now holds, asked through its own read surface
     * rather than through a counter added to the shared fixture for this test's
     * benefit. "How many records are over there" is the claim being made; a
     * create counter would be a claim about a call.
     */
    private static List<String> recordsIn(InMemoryConnector target) {
        return target.listIds(
                org.tasksyncronizer.core.connector.ScopeDescriptor.everything(),
                java.util.Optional.empty()).items();
    }

    // --- wiring -----------------------------------------------------------

    private PollMergeCycle cycle(InMemoryConnector own, InMemoryConnector external) {
        Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
        LoadedRecordSink sink = new LoadMatcher(
                configs,
                lifecycle,
                pairs,
                new LoadCounterpartCreator(
                        configs,
                        connectors,
                        UserIdentityResolvers.empty(),
                EnumDictionaries.empty(),
                        CrossFlowValueSource.noSubscriptions(),
                        new RevisionReplayProgressRepository(),
                        (ctx, incident) -> incidents.add(incident)),
                (ctx, incident) -> incidents.add(incident));

        return new PollMergeCycle(
                configs,
                connectors,
                watermarks,
                new LoadProgressRepository(),
                pairs,
                sink,
                PollBudget.of(100, Duration.ofHours(1)),
                new SkippedPairSweep(connectors, lifecycle, IncidentIntake.logging(),
                        Clock.fixed(NOON.plusSeconds(10_000), ZoneOffset.UTC)),
                ChangeDetectionMetrics.none(),
                Clock.fixed(NOON.plusSeconds(10_000), ZoneOffset.UTC));
    }

    private static JsonNode payload(String summary, String state) {
        return read("""
                {"summary": "%s", "state": "%s"}""".formatted(summary, state));
    }

    /** Side B (jira) is read; side A (the own system) is written. */
    private UUID flowMapping() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {"status": {"todo": "OPEN", "doing": "IN_PROGRESS"}},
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
                    "B": {"enumMap": {"status": {"open": "OPEN", "in-progress": "IN_PROGRESS"}},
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
                          }}}}}}"""), 0);
        // The backfill has read side B through: steady-state polling begins where
        // the load leaves off (F17), so a flow still being backfilled is not
        // polled at all.
        new LoadProgressRepository().commit(dsl(), flowId, TASK, SideLabel.B,
                PollMergeCycle.DEFAULT_SCOPE, ScopeDescriptor.everything(), java.util.Optional.empty());
        return flowId;
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
