package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.comments.CommentIntake;
import org.tasksyncronizer.core.comments.CommentScanRepository;
import org.tasksyncronizer.core.comments.CommentWork;
import org.tasksyncronizer.core.comments.StoredCommentIntake;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LinkAttacher;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentReview;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where the applying half runs (APL-8): in the body of {@code POLL_MERGE_TICK},
 * on the connection holding the flow's advisory lock, out of the same record
 * budget the poll spends — and not as a job of its own, which would take that
 * lock in order to do nothing in the ordinary case.
 *
 * <p>The whole cycle here rather than the applier alone, because the claim is
 * about where it runs and what it costs.
 */
class PollCycleAppliesDetectedChangesTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-09T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final WatermarkRepository watermarks = new WatermarkRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("APL-8: the tick carries an uncontested change without a job of its own")
    void theTickAppliesWhatItDetects() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        cycle(flowId, own, external).run(flowId, dsl());

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        cycle(flowId, own, external).run(flowId, dsl());

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        assertThat(own.get(pair.identity().idOn(SideLabel.A)))
                .hasValueSatisfying(record -> assertThat(record.nativePayload().get("name").asText())
                        .isEqualTo("an issue, edited"));
        assertThat(pair.state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("APL-6: what the tick applied is what the pair's snapshot now carries")
    void theSnapshotFollowsTheTick() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        cycle(flowId, own, external).run(flowId, dsl());
        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));

        cycle(flowId, own, external).run(flowId, dsl());
        int writtenByTheChange = own.patchesReceived().size();
        cycle(flowId, own, external).run(flowId, dsl());

        assertThat(own.patchesReceived())
                .as("the next cycle re-reads the record in the overlap window and finds nothing "
                        + "outstanding, because the snapshot moved with the write (CD-4, APL-6.3)")
                .hasSize(writtenByTheChange);
    }

    @Test
    @DisplayName("APL-8.2: divergences ride the record budget rather than a budget of their own")
    void divergencesDoNotStarveThePoll() {
        UUID flowId = flow();
        // A page at a time, because the budget is checked between pages and
        // never inside one: a page already read is a page already paid for.
        InMemoryConnector own = InMemoryConnector.builder().pageSize(1).build();
        InMemoryConnector external = InMemoryConnector.builder().pageSize(1).build()
                .seed("EXT-1", NOON, payload("an issue", "open"))
                .seed("EXT-2", NOON, payload("another", "open"))
                .seed("EXT-3", NOON, payload("a third", "open"));
        cycle(flowId, own, external).run(flowId, dsl());
        for (String id : List.of("EXT-1", "EXT-2", "EXT-3")) {
            EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, id).orElseThrow();
            external.seed(id, NOON.plusSeconds(600), payload("edited over there", "open"));
            own.seed(pair.identity().idOn(SideLabel.A), NOON.plusSeconds(600),
                    read("""
                            {"name": "edited over here", "phase": "open"}"""));
        }

        cycle(flowId, own, external, PollBudget.of(1, Duration.ofHours(1))).run(flowId, dsl());

        assertThat(pairs.findByState(dsl(), flowId, PairState.NEEDS_ATTENTION))
                .as("one record per (selection, side) unit and no more — a divergence costs the "
                        + "tick exactly what any other record costs it, so a flow full of them "
                        + "still polls")
                .hasSizeLessThanOrEqualTo(2);
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE))
                .as("and the cycle still commits how far it got")
                .isPresent();
    }

    @Test
    @DisplayName("APL-5: a divergence found by the tick stops the pair and raises one incident")
    void aDivergenceFoundByTheTickIsPresented() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        cycle(flowId, own, external).run(flowId, dsl());
        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        own.seed(pair.identity().idOn(SideLabel.A), NOON.plusSeconds(600),
                read("""
                        {"name": "edited over here", "phase": "open"}"""));
        raised.clear();

        cycle(flowId, own, external).run(flowId, dsl());

        assertThat(pairs.find(dsl(), pair.id()))
                .hasValueSatisfying(after ->
                        assertThat(after.state()).isEqualTo(PairState.NEEDS_ATTENTION));
        assertThat(raised).extracting(RaisedIncident::classifier)
                .containsOnly(IncidentClassifier.BOTH_SIDES_DIVERGED);
        assertThat(new EntityPairSnapshotRepository(dsl()).findById(pair.id()))
                .hasValueSatisfying(snapshot -> assertThat(snapshot.fields().get("title").asText())
                        .as("a contested field does not advance in the snapshot (APL-6.2)")
                        .isEqualTo("an issue"));
    }

    /**
     * The tick that read a record is what says its comments may want a look
     * (CMT-7) — and it says so for a pair the applier passes over, too.
     *
     * <p>Asked behind the applier's gate, a pair a divergence holds would be
     * marked by nobody: the record is delivered, nothing is carried, the
     * watermark moves past it, and once an operator settles the divergence the
     * comment written meanwhile travels only if somebody edits the record again.
     */
    @Test
    @DisplayName("CMT-8: a record whose pair a divergence holds is still marked for its comments")
    void aPairTheApplierPassesOverIsStillMarkedForComments() {
        UUID flowId = flow();
        carryComments(flowId);
        CommentScanRepository scans = new CommentScanRepository();
        CommentIntake comments = new StoredCommentIntake(scans, Clock.fixed(NOON.plusSeconds(20_000), ZoneOffset.UTC));
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        cycle(flowId, own, external, comments).run(flowId, dsl());
        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        own.seed(pair.identity().idOn(SideLabel.A), NOON.plusSeconds(600),
                read("""
                        {"name": "edited over here", "phase": "open"}"""));
        cycle(flowId, own, external, comments).run(flowId, dsl());
        assertThat(pairs.find(dsl(), pair.id())).hasValueSatisfying(held ->
                assertThat(held.state()).isEqualTo(PairState.NEEDS_ATTENTION));
        scans.scanned(dsl(), flowId, pair.id(), SideLabel.A, NOON.plusSeconds(10_000));
        scans.scanned(dsl(), flowId, pair.id(), SideLabel.B, NOON.plusSeconds(10_000));

        ObjectNode commented = (ObjectNode) payload("edited over there", "open");
        commented.put(InMemoryConnector.COMMENT_COUNT_FIELD, 1);
        external.seed("EXT-1", NOON.plusSeconds(1200), commented);
        cycle(flowId, own, external, comments).run(flowId, dsl());

        assertThat(scans.due(dsl(), flowId, new CommentScanRepository.Filter(Set.of(), Map.of(),
                        Map.of(SideLabel.A, Set.of(TASK), SideLabel.B, Set.of(TASK))), 10, null))
                .as("the external record said it has a comment; the own side's fake says nothing about"
                        + " comments either way, so it may be marked as well")
                .extracting(CommentWork::pairId, CommentWork::side)
                .contains(org.assertj.core.api.Assertions.tuple(pair.id(), SideLabel.B));
    }

    // --- wiring -----------------------------------------------------------

    private PollMergeCycle cycle(UUID flowId, InMemoryConnector own, InMemoryConnector external) {
        return cycle(flowId, own, external, PollBudget.of(100, Duration.ofHours(1)));
    }

    private PollMergeCycle cycle(
            UUID flowId, InMemoryConnector own, InMemoryConnector external, PollBudget budget) {
        return cycle(flowId, own, external, budget, CommentIntake.none());
    }

    private PollMergeCycle cycle(
            UUID flowId, InMemoryConnector own, InMemoryConnector external, CommentIntake comments) {
        return cycle(flowId, own, external, PollBudget.of(100, Duration.ofHours(1)), comments);
    }

    private PollMergeCycle cycle(
            UUID flowId, InMemoryConnector own, InMemoryConnector external, PollBudget budget,
            CommentIntake comments) {

        Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
        IncidentIntake intake = (ctx, incident) -> raised.add(incident);
        LoadedRecordSink sink = new LoadMatcher(configs, lifecycle, pairs,
                new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                        EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                        new RevisionReplayProgressRepository(), intake),
                intake);

        return new PollMergeCycle(
                configs,
                connectors,
                watermarks,
                new LoadProgressRepository(),
                pairs,
                sink,
                new DetectedChangeApplier(connectors, pairs, lifecycle,
                        UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                        CrossFlowValueSource.noSubscriptions(), intake,
                        new LinkAttachmentRepository(), new LinkResolver(pairs),
                    new PendingOperations(), Clock.fixed(NOON, ZoneOffset.UTC)),
                LinkAttacher.none(),
                comments,
                budget,
                new SkippedPairSweep(connectors, lifecycle, IncidentIntake.logging(),
                        Clock.fixed(NOON.plusSeconds(10_000), ZoneOffset.UTC)),
                IncidentReview.none(),
                IncidentClosing.none(),
                IncidentThreshold.none(),
                ChangeDetectionMetrics.none(),
                Clock.fixed(NOON.plusSeconds(10_000), ZoneOffset.UTC));
    }

    private static JsonNode payload(String summary, String state) {
        return read("""
                {"summary": "%s", "state": "%s"}""".formatted(summary, state));
    }

    private UUID flow() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"},
                                          "status": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}],
                                   "status": [{"nativeField": "phase", "expression": "phase"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                    "status": [{"nativeField": "phase", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"},
                                          "status": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                                   "status": [{"nativeField": "state", "expression": "state"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                    "status": [{"nativeField": "state", "expression": "$"}]}}}}}}"""), 0);
        new LoadProgressRepository().commit(dsl(), flowId, TASK, SideLabel.B,
                PollMergeCycle.DEFAULT_SCOPE, ScopeDescriptor.everything(), Optional.empty());
        return flowId;
    }

    /** Declares the comment transfer on an already saved document, as an edit through the surface would. */
    private void carryComments(UUID flowId) {
        ObjectNode document = (ObjectNode) configs.find(dsl(), flowId).orElseThrow().document().deepCopy();
        document.set("comments", MAPPER.createObjectNode()
                .put("transferComments", true)
                .put("attribution", "none"));
        configs.save(dsl(), flowId, document, 1);
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
