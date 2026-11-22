package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkDependency;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.tasksyncronizer.core.jooq.tables.PendingOperation.PENDING_OPERATION;
import static org.assertj.core.api.Assertions.entry;

/**
 * Tasks 6.11 and 6.12: an entity is created without its links (D29) and given
 * them by a phase of its own once the records they name have counterparts
 * (D31) — deferred while one has not (F11), and carried to completion by the
 * same load rather than left to a steady-state cycle.
 */
class LinkPhaseTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final String PROJECT = "project";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final LoadProgressRepository progress = new LoadProgressRepository();
    private final LinkAttachmentRepository attachments = new LinkAttachmentRepository();
    private final PendingOperations operations = new PendingOperations();
    private final Clock clock = Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC);
    private final PairLifecycle lifecycle = new PairLifecycle(clock, operations);
    private final RecordingTarget target = new RecordingTarget();

    @Test
    void aChildLoadedBeforeItsParentIsLinkedToTheParentsCounterpart() {
        UUID flowId = flowLinkingWithin(TASK);
        // The child comes first, which during a backfill is the normal case:
        // records arrive in the source's order, not in dependency order.
        ScriptedSource source = ScriptedSource.serving(List.of(
                record("EXT-2", "child", "EXT-1"),
                record("EXT-1", "parent", null)));

        batch(flowId, source, List.of(TASK)).run(flowId, dsl());

        assertThat(target.drafts())
                .as("D29: neither entity is created carrying a link — the first of them has nothing"
                        + " to point at yet, and the id it would carry is the source system's")
                .allSatisfy(draft -> assertThat(canonFields(draft)).doesNotContain("parent"));
        assertThat(target.updates()).singleElement().satisfies(update -> {
            assertThat(update.id()).isEqualTo(counterpartOf(flowId, TASK, "EXT-2"));
            assertThat(linkTargetsIn(update.patch(), "parent"))
                    .as("the link names the parent as the *target* system knows it, never as the source does")
                    .containsExactly(counterpartOf(flowId, TASK, "EXT-1"));
        });
        assertThat(pairOf(flowId, TASK, "EXT-2").state()).isEqualTo(PairState.SYNCED);
        assertThat(attachments.outstanding(dsl(), flowId, TASK))
                .as("nothing is left to attach for this selection")
                .isZero();
    }

    @Test
    void twoEntitiesLinkingToEachOtherAreBothCreatedAndBothLinked() {
        UUID flowId = flowLinkingWithin(TASK);
        ScriptedSource source = ScriptedSource.serving(List.of(
                record("EXT-1", "one", "EXT-2"),
                record("EXT-2", "two", "EXT-1")));

        batch(flowId, source, List.of(TASK)).run(flowId, dsl());

        assertThat(target.drafts()).hasSize(2);
        assertThat(target.updates())
                .as("D29's whole point: with links out of creation, a cycle is not a deadlock —"
                        + " neither entity has to exist before the other")
                .hasSize(2);
        assertThat(linkTargetsWritten("parent"))
                .as("each points at the other, as the target system names it")
                .containsOnly(
                        entry(counterpartOf(flowId, TASK, "EXT-1"), counterpartOf(flowId, TASK, "EXT-2")),
                        entry(counterpartOf(flowId, TASK, "EXT-2"), counterpartOf(flowId, TASK, "EXT-1")));
    }

    @Test
    void aLinkToASelectionLoadedLaterIsWrittenWithinTheSameLoad() {
        UUID flowId = flowLinkingAcross();
        // The tasks are read before the projects they name — the ordinary case
        // during a backfill, where records arrive in the source's order.
        ScriptedSource source = ScriptedSource.script(
                page(record("EXT-1", "a task", "PRJ-1")),
                page(record("PRJ-1", "a project", null)));

        InitialLoadBatchHandler batch = batch(flowId, source, List.of(TASK, PROJECT));
        batch.run(flowId, dsl());

        assertThat(waitsOf(flowId))
                .as("the link is not resolved at all while `project` is still unread: with no"
                        + " target type declared, one claimant would not yet mean one record"
                        + " (D121, D-U3), so there is nothing to resolve and nothing to wait on")
                .isEmpty();
        assertThat(pairOf(flowId, TASK, "EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(target.updates()).as("nothing is written before the flow's source is read").isEmpty();
        assertThat(completion().complete(dsl(), flowId, TASK, SideLabel.B))
                .as("a selection whose entities are still missing their links is not backfilled")
                .isFalse();

        // The next batch of the same load, which is what "finished by the load"
        // means: not handed to a steady-state cycle scheduled who knows when.
        batch.run(flowId, dsl());

        assertThat(target.updates()).singleElement().satisfies(update -> {
            assertThat(update.id()).isEqualTo(counterpartOf(flowId, TASK, "EXT-1"));
            assertThat(linkTargetsIn(update.patch(), "project"))
                    .containsExactly(counterpartOf(flowId, PROJECT, "PRJ-1"));
        });
        assertThat(completion().complete(dsl(), flowId, TASK, SideLabel.B)).isTrue();
    }

    @Test
    void aPairWaitingOnARecordTheLoadNeverBringsStaysDeferredAndItsTypeUnfinished() {
        UUID flowId = flowLinkingAcross();
        ScriptedSource source = ScriptedSource.script(
                page(record("EXT-1", "a task", "PRJ-9")),
                page());

        InitialLoadBatchHandler batch = batch(flowId, source, List.of(TASK, PROJECT));
        // Two batches: the first reads both selections, the second attaches — links
        // are held back until every selection of the flow has been read.
        batch.run(flowId, dsl());
        batch.run(flowId, dsl());

        EntityPair deferred = pairOf(flowId, TASK, "EXT-1");
        assertThat(deferred.state()).isEqualTo(PairState.DEFERRED);
        assertThat(operations.unresolvedFor(dsl(), deferred.id())).singleElement().satisfies(operation ->
                assertThat(operation.dependency()).contains("PRJ-9"));
        assertThat(target.updates())
                .as("a link to a record that has no counterpart is the broken link F11 exists to avoid")
                .isEmpty();
        assertThat(completion().complete(dsl(), flowId, TASK, SideLabel.B))
                .as("D30 decides how long such a pair waits; until then its selection is not backfilled")
                .isFalse();
    }

    @Test
    void anEntityWithNoLinksIsNeverQueuedForAttachment() {
        UUID flowId = flowLinkingWithin(TASK);
        ScriptedSource source = ScriptedSource.serving(List.of(record("EXT-1", "alone", null)));

        batch(flowId, source, List.of(TASK)).run(flowId, dsl());

        assertThat(target.updates()).isEmpty();
        assertThat(attachments.outstanding(dsl(), flowId, TASK))
                .as("a row for an entity with no links is a row the phase reads and skips on every batch")
                .isZero();
    }

    @Test
    void aLinkFieldNamingNothingIsAttachedWithoutAWriteToTheTargetSystem() {
        UUID flowId = flowLinkingWithin(TASK);
        // The link is present and empty, not absent: a record that explicitly
        // carries no parent, which on a real backfill is most of them.
        ScriptedSource source = ScriptedSource.serving(List.of(recordWithNullLink("EXT-1")));

        batch(flowId, source, List.of(TASK)).run(flowId, dsl());

        assertThat(target.updates())
                .as("clearing a link an entity created moments ago never had is a write that says"
                        + " nothing, and on a backfill it is one such write per record")
                .isEmpty();
        assertThat(attachments.outstanding(dsl(), flowId, TASK))
                .as("the entity has the links it is meant to have — none — so its row is closed")
                .isZero();
    }

    @Test
    void aLinkWriteThatFailsLeavesTheWholeEntityUnattachedAndReports() {
        UUID flowId = flowWhoseLinkWriteCannotResolve();
        ScriptedSource source = ScriptedSource.serving(List.of(
                record("EXT-2", "child", "EXT-1"),
                record("EXT-1", "parent", null)));
        RecordingIncidents incidents = new RecordingIncidents();

        batch(flowId, source, List.of(TASK), incidents).run(flowId, dsl());

        assertThat(target.updates())
                .as("a `one` link written as an explicit null over a target that did resolve is"
                        + " worse than not writing at all")
                .isEmpty();
        assertThat(attachments.outstanding(dsl(), flowId, TASK))
                .as("the row stays open for the pass that follows the correction; closing it would"
                        + " lose the entity's links with the load still reporting success")
                .isEqualTo(1);
        assertThat(incidents.classifiers())
                .as("the write channel's own classifier, carried to the operator rather than logged"
                        + " and dropped")
                .contains(IncidentClassifier.VALUE_NOT_MAPPED);
    }

    @Test
    void aParentOfAnotherSelectionIsLinkedByTheSameFieldAsOneOfItsOwn() {
        UUID flowId = flowWhoseParentMayBeEitherSelection();
        // One `parent` field, two kinds of parent: a task whose parent is a
        // project, and a task whose parent is a task. Declaring a target entity
        // type would have meant one field per kind of parent, and a document
        // edit for every new one (D-U1).
        ScriptedSource source = ScriptedSource.script(
                page(record("EXT-1", "a task under a project", "PRJ-1"),
                     record("EXT-2", "a subtask", "EXT-1")),
                page(record("PRJ-1", "a project", null)));

        InitialLoadBatchHandler batch = batch(flowId, source, List.of(TASK, PROJECT));
        batch.run(flowId, dsl());
        // The second batch of the same load, where the waits ended by the first
        // one are attached — as `aLinkToASelectionLoadedLaterIs...` shows.
        batch.run(flowId, dsl());

        assertThat(linkTargetsWritten("parent"))
                .as("each link names its parent as the target system knows it, whatever entity"
                        + " type that parent belongs to (LINK-2.3)")
                .containsOnly(
                        entry(counterpartOf(flowId, TASK, "EXT-1"), counterpartOf(flowId, PROJECT, "PRJ-1")),
                        entry(counterpartOf(flowId, TASK, "EXT-2"), counterpartOf(flowId, TASK, "EXT-1")));
        assertThat(pairOf(flowId, TASK, "EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(attachments.outstanding(dsl(), flowId, TASK)).isZero();
    }

    @Test
    void aTargetIdentifierTwoPairsClaimIsReportedAndLeftUnattached() {
        UUID flowId = flowLinkingWithin(TASK);
        // A second pair of this flow already names EXT-1 on the side the link
        // was read from — so the assumption that an identifier selects one
        // record does not hold for this system.
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "epic", "own-decoy", "EXT-1"),
                clock.instant());
        ScriptedSource source = ScriptedSource.serving(List.of(
                record("EXT-2", "child", "EXT-1"),
                record("EXT-1", "parent", null)));
        RecordingIncidents incidents = new RecordingIncidents();

        InitialLoadBatchHandler batch = batch(flowId, source, List.of(TASK), incidents);
        assertThatCode(() -> batch.run(flowId, dsl()))
                .as("attachable() offers its rows ordered by pair id, so a throw here is a poison"
                        + " pill: the same row comes first on every batch and the type never moves")
                .doesNotThrowAnyException();

        assertThat(incidents.classifiers())
                .as("the violated assumption is named, rather than used by writing the link to"
                        + " whichever of the two pairs came back first")
                .contains(IncidentClassifier.MATCH_AMBIGUOUS);
        assertThat(target.updates())
                .as("LINK-3.4: nothing is written for this entity")
                .isEmpty();
        assertThat(pairOf(flowId, TASK, "EXT-2").state())
                .as("not a wait — both counterparts already exist, so no amount of loading resolves"
                        + " it — and not left where a batch keeps finding it either: the pair is"
                        + " parked where an operator is meant to look (D12)")
                .isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(attachments.outstanding(dsl(), flowId, TASK))
                .as("the row stays open for the pass that follows the flow being split, so the"
                        + " selection does not report itself backfilled")
                .isEqualTo(1);

        assertThatCode(() -> batch.run(flowId, dsl()))
                .as("and the next batch is not blocked by it either")
                .doesNotThrowAnyException();

        assertThat(incidents.classifiers().stream()
                .filter(IncidentClassifier.MATCH_AMBIGUOUS::equals).toList())
                .as("a parked pair leaves the attachable window, so the incident is raised once —"
                        + " re-raising it every batch is `INITIAL_LOAD`'s minute-by-minute schedule"
                        + " turned into ~1440 copies a day of one unchanged fact")
                .hasSize(1);
    }

    @Test
    void aTargetAnotherFlowPairsClosesTheRowRatherThanBeingOfferedForEver() {
        UUID flowId = flowLinkingWithin(TASK);
        // A neighbouring flow of the same deployment pairs the record this
        // link names, so no wait of *this* flow's can ever end (LINK-23).
        pairs.createPending(dsl(), new EntityPairIdentity(
                flowLinkingWithin(TASK), TASK, "own-elsewhere", "EXT-9"), clock.instant());
        ScriptedSource source = ScriptedSource.serving(List.of(record("EXT-2", "child", "EXT-9")));
        RecordingIncidents incidents = new RecordingIncidents();

        InitialLoadBatchHandler batch = batch(flowId, source, List.of(TASK), incidents);
        batch.run(flowId, dsl());

        assertThat(incidents.classifiers())
                .contains(IncidentClassifier.LINK_TARGET_IN_ANOTHER_FLOW);
        assertThat(pairOf(flowId, TASK, "EXT-2").state())
                .as("the record synchronizes perfectly well, minus this one link, so the pair is"
                        + " not the thing to move")
                .isEqualTo(PairState.SYNCED);
        assertThat(target.updates()).isEmpty();
        assertThat(attachments.outstanding(dsl(), flowId, TASK))
                .as("the row is closed instead: never complete and never parked, it would stay in"
                        + " the attachable window for ever — offered first on every batch, since"
                        + " that window is ordered by pair id — and `InitialLoadCompletion` would"
                        + " never call the selection loaded")
                .isZero();
    }

    @Test
    void aLinkIsNotResolvedWhileAnotherSelectionOfTheFlowIsStillUnread() {
        UUID flowId = flowLinkingAcross();
        // Numbering is per type in this source, so a task and a project may
        // both be "7". The tasks are read first: at the moment that pass
        // drains, the only pair claiming "7" is the task's, and a link
        // resolved then would quietly name it.
        ScriptedSource source = ScriptedSource.script(
                page(record("EXT-1", "a task under project 7", "7"),
                     record("7", "task number seven", null)),
                page(record("7", "project number seven", null)));
        RecordingIncidents incidents = new RecordingIncidents();

        InitialLoadBatchHandler batch = batch(flowId, source, List.of(TASK, PROJECT), incidents);
        batch.run(flowId, dsl());
        batch.run(flowId, dsl());

        assertThat(target.updates())
                .as("with the target's type undeclared, one claimant only means 'unique' once every"
                        + " type of the flow has a pair for every record it holds — attaching at the"
                        + " draining of the *first* type writes the link to whatever carried the id"
                        + " over there, and nothing afterwards can tell")
                .isEmpty();
        assertThat(incidents.classifiers())
                .as("D-U3 promises the violated assumption is named rather than silently used;"
                        + " that promise cannot depend on which type drained first")
                .contains(IncidentClassifier.MATCH_AMBIGUOUS);
    }

    @Test
    void aLinkToARecordASkipRuleSuppressedIsReportedRatherThanLeftToTheTtl() {
        UUID flowId = flowSkippingTheParent();
        ScriptedSource source = ScriptedSource.serving(List.of(
                record("EXT-2", "child", "EXT-1"),
                record("EXT-1", "skip me", null)));
        RecordingIncidents incidents = new RecordingIncidents();

        batch(flowId, source, List.of(TASK), incidents).run(flowId, dsl());

        assertThat(pairOf(flowId, TASK, "EXT-1").state())
                .as("the parent's creation is suppressed, so it never gains a counterpart")
                .isEqualTo(PairState.SKIPPED);
        assertThat(pairOf(flowId, TASK, "EXT-2").state())
                .as("the child still waits — only a configuration edit ends this wait (D69)")
                .isEqualTo(PairState.DEFERRED);
        assertThat(incidents.classifiers())
                .as("left unreported, the first signal an operator gets is the D30 alert on a TTL"
                        + " that expired hours later, naming the waiting pair and not the rule")
                .contains(IncidentClassifier.LINK_TARGET_SUPPRESSED);
    }

    @Test
    void aRecordReadAgainAfterAnInterruptionEndsTheWaitsItsFirstPassLeftOpen() {
        UUID flowId = flowLinkingWithin(TASK);
        LoadMatcher matcher = matcher(flowId, ScriptedSource.serving(List.of()), IncidentIntake.logging());
        LoadedRecord parent = new LoadedRecord(flowId, TASK, SideLabel.B, record("EXT-1", "parent", null));

        matcher.accept(parent, dsl());

        // A pair that started waiting on EXT-1 after it had been loaded — which
        // is what an interruption between recording the pair and ending the
        // waits leaves behind, since those are two commits on the plain
        // connection FlowLock hands out.
        EntityPair waiting = lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, "own-waiting", "EXT-9"));
        lifecycle.defer(dsl(), waiting.id(),
                LinkDependency.on(SideLabel.B, "EXT-1").key());

        // The page is re-read, because its cursor was never committed.
        matcher.accept(parent, dsl());

        assertThat(operations.unresolvedFor(dsl(), waiting.id()))
                .as("D28 forbids re-probing, so a wait on a record that has in fact arrived is one"
                        + " nothing would ever notice — it would sit until the TTL moved the pair"
                        + " to ERROR with an alert about a dependency that is there")
                .isEmpty();
    }

    @Test
    void aSelectionWithAReplayStillMidHistoryIsNotBackfilled() {
        UUID flowId = flowLinkingWithin(TASK);
        ScriptedSource source = ScriptedSource.serving(List.of(record("EXT-1", "alone", null)));
        batch(flowId, source, List.of(TASK)).run(flowId, dsl());
        assertThat(completion().complete(dsl(), flowId, TASK, SideLabel.B)).isTrue();

        // A replay that yielded at the batch's revision budget: the cursor has
        // drained, the pair names its counterpart, and only this row says the
        // entity's creation is not over (D84, D86).
        new RevisionReplayProgressRepository()
                .applied(dsl(), flowId, TASK, "EXT-1", "rev-3");

        assertThat(completion().complete(dsl(), flowId, TASK, SideLabel.B))
                .as("reported complete, flow activation stops scheduling batches — and the resume"
                        + " pass only ever runs inside one, so the entity is never finished")
                .isFalse();
    }

    /** Every wait this flow recorded, resolved or not — the history {@code unresolvedFor} cannot show. */
    private List<Wait> waitsOf(UUID flowId) {
        return dsl().select(PENDING_OPERATION.DEPENDENCY, PENDING_OPERATION.RESOLVED_AT)
                .from(PENDING_OPERATION)
                .where(PENDING_OPERATION.FLOW_ID.eq(flowId))
                .fetch(row -> new Wait(
                        row.get(PENDING_OPERATION.DEPENDENCY),
                        row.get(PENDING_OPERATION.RESOLVED_AT) != null));
    }

    private record Wait(String dependency, boolean resolved) {
    }

    /** Every link write the target system saw: which entity it was made on, and what it names. */
    private Map<String, String> linkTargetsWritten(String canonField) {
        Map<String, String> written = new LinkedHashMap<>();
        for (RecordingTarget.Update update : target.updates()) {
            List<String> targets = linkTargetsIn(update.patch(), canonField);
            if (!targets.isEmpty()) {
                written.put(update.id(), targets.get(0));
            }
        }
        return written;
    }

    private InitialLoadCompletion completion() {
        return new InitialLoadCompletion(
                progress, new RevisionReplayProgressRepository(), attachments, pairs);
    }

    private InitialLoadBatchHandler batch(UUID flowId, ScriptedSource source, List<String> selections) {
        return batch(flowId, source, selections, IncidentIntake.logging());
    }

    private InitialLoadBatchHandler batch(
            UUID flowId, ScriptedSource source, List<String> selections, IncidentIntake incidents) {

        Connectors connectors = Connectors.of(Map.of("own-system", target, "jira", source));
        return new InitialLoadBatchHandler(
                configs,
                connectors,
                progress,
                matcher(flowId, source, incidents),
                InitialLoadBatchBudget.of(50, Duration.ofHours(1)),
                clock,
                ReplayResumer.none(),
                new LinkAttachmentPhase(configs, connectors, attachments, new LinkResolver(pairs),
                        lifecycle, incidents, UserIdentityResolvers.empty(),
                EnumDictionaries.empty(),
                        CrossFlowValueSource.noSubscriptions(), clock));
    }

    private LoadMatcher matcher(UUID flowId, ScriptedSource source, IncidentIntake incidents) {
        Connectors connectors = Connectors.of(Map.of("own-system", target, "jira", source));
        LoadCounterpartCreator creator = new LoadCounterpartCreator(
                configs, connectors, UserIdentityResolvers.empty(),
                EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                new RevisionReplayProgressRepository(), incidents);
        return new LoadMatcher(configs, lifecycle, pairs, creator,
                incidents, new LinkBookkeeping(attachments, operations, clock));
    }

    private EntityPair pairOf(UUID flowId, String selection, String externalId) {
        return pairs.findBySideId(dsl(), flowId, selection, SideLabel.B, externalId).orElseThrow();
    }

    private String counterpartOf(UUID flowId, String selection, String externalId) {
        return pairOf(flowId, selection, externalId).identity().externalIdA();
    }

    private static List<String> canonFields(EntityDraft draft) {
        return draft.values().stream().map(CanonFieldChange.ResolvedValue::canonField).toList();
    }

    /** The ids a patch writes into one link field, whichever shape D117 gave it. */
    private static List<String> linkTargetsIn(EntityPatch patch, String canonField) {
        List<String> targets = new ArrayList<>();
        for (CanonFieldChange change : patch.changes()) {
            if (!change.canonField().equals(canonField)) {
                continue;
            }
            switch (change) {
                case CanonFieldChange.ResolvedValue value -> targets.add(value.nativeValue().asText());
                case CanonFieldChange.LinkSetChange set ->
                        set.added().forEach(added -> targets.add(added.asText()));
            }
        }
        return targets;
    }

    /** A load's incidents, kept so a test can assert an operator was told. */
    private static final class RecordingIncidents implements IncidentIntake {

        private final List<RaisedIncident> raised = new ArrayList<>();

        @Override
        public void raise(org.jooq.DSLContext lockedContext, RaisedIncident incident) {
            raised.add(incident);
        }

        List<IncidentClassifier> classifiers() {
            return raised.stream().map(RaisedIncident::classifier).toList();
        }
    }

    /** A record whose link field is present and names nothing. */
    private static ExternalEntity recordWithNullLink(String id) {
        var payload = MAPPER.createObjectNode();
        payload.put("summary", "no parent");
        payload.putNull("link");
        return new ExternalEntity(id, Instant.parse("2026-01-01T00:00:00Z"), false, payload);
    }

    /**
     * A flow whose target side cannot write the link it resolved: the write
     * expression resolves a user nothing answers for, which is the incident
     * every write channel can produce (D26, D70).
     */
    private UUID flowWhoseLinkWriteCannotResolve() {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "parent": {"kind": "link", "cardinality": "one"}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}],
                            "parent": [{"nativeField": "parentId", "expression": "parentId"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "parent": [{"nativeField": "parentId", "expression": "$resolveUser($, 'email')"}]
                          }},
                    "B": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "parent": {"kind": "link", "cardinality": "one"}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "parent": [{"nativeField": "link", "expression": "link"}]
                          },
                          "write": {
                            "title": [{"nativeField": "summary", "expression": "$"}],
                            "parent": [{"nativeField": "link", "expression": "$"}]
                          }}}}}}""");
    }

    /** A flow that skips creating the record another record links to (D106). */
    private UUID flowSkippingTheParent() {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {
                   "skipRules": [{"condition": "summary = 'skip me'", "appliesTo": "toOwn"}],
                   "mappings": {
                    "A": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "parent": {"kind": "link", "cardinality": "one"}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}],
                            "parent": [{"nativeField": "parentId", "expression": "parentId"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "parent": [{"nativeField": "parentId", "expression": "$"}]
                          }},
                    "B": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "parent": {"kind": "link", "cardinality": "one"}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "parent": [{"nativeField": "link", "expression": "link"}]
                          },
                          "write": {
                            "title": [{"nativeField": "summary", "expression": "$"}],
                            "parent": [{"nativeField": "link", "expression": "$"}]
                          }}}}}}""");
    }

    /** A pass's last page: no cursor comes back, which is what the load reads as drained. */
    private static Page<ExternalEntity> page(ExternalEntity... records) {
        return new Page<>(List.of(records), Optional.empty());
    }

    /** A pass with nothing to hand out yet, and more to come — so it is not drained. */
    private static Page<ExternalEntity> morePagesToCome() {
        return new Page<>(List.of(), Optional.of(new PageCursor("later")));
    }

    private static ExternalEntity record(String id, String name, String link) {
        var payload = MAPPER.createObjectNode();
        payload.put("summary", name);
        if (link != null) {
            payload.put("link", link);
        }
        return new ExternalEntity(id, Instant.parse("2026-01-01T00:00:00Z"), false, payload);
    }

    /** A flow whose {@code parent} link points inside its own selection. */
    private UUID flowLinkingWithin(String selection) {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"%s": {"mappings": {
                    "A": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "parent": {"kind": "link", "cardinality": "one"}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}],
                            "parent": [{"nativeField": "parentId", "expression": "parentId"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "parent": [{"nativeField": "parentId", "expression": "$"}]
                          }},
                    "B": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "parent": {"kind": "link", "cardinality": "one"}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "parent": [{"nativeField": "link", "expression": "link"}]
                          },
                          "write": {
                            "title": [{"nativeField": "summary", "expression": "$"}],
                            "parent": [{"nativeField": "link", "expression": "$"}]
                          }}}}}}"""
                .formatted(selection));
    }

    /**
     * A flow whose one {@code parent} field names records of either selection
     * it carries — the hierarchy `untyped-link-targets` exists for.
     */
    private UUID flowWhoseParentMayBeEitherSelection() {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {
                   "task": {"mappings": {
                      "A": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "parent": {"kind": "link", "cardinality": "one"}
                            },
                            "read": {
                              "title": [{"nativeField": "name", "expression": "name"}],
                              "parent": [{"nativeField": "parentId", "expression": "parentId"}]
                            },
                            "write": {
                              "title": [{"nativeField": "name", "expression": "$"}],
                              "parent": [{"nativeField": "parentId", "expression": "$"}]
                            }},
                      "B": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "parent": {"kind": "link", "cardinality": "one"}
                            },
                            "read": {
                              "title": [{"nativeField": "summary", "expression": "summary"}],
                              "parent": [{"nativeField": "link", "expression": "link"}]
                            },
                            "write": {
                              "title": [{"nativeField": "summary", "expression": "$"}],
                              "parent": [{"nativeField": "link", "expression": "$"}]
                            }}}},
                   "project": {"mappings": {
                      "A": {"canonFields": {
                              "title": {"kind": "scalar"}
                            },
                            "read": {
                              "title": [{"nativeField": "name", "expression": "name"}]
                            },
                            "write": {
                              "title": [{"nativeField": "name", "expression": "$"}]
                            }},
                      "B": {"canonFields": {
                              "title": {"kind": "scalar"}
                            },
                            "read": {
                              "title": [{"nativeField": "summary", "expression": "summary"}]
                            },
                            "write": {
                              "title": [{"nativeField": "summary", "expression": "$"}]
                            }}}}}}""");
    }

    /** A flow whose task links to a project — a selection of its own, loaded after it. */
    private UUID flowLinkingAcross() {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {
                   "task": {"mappings": {
                      "A": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "project": {"kind": "link", "cardinality": "one"}
                            },
                            "read": {
                              "title": [{"nativeField": "name", "expression": "name"}],
                              "project": [{"nativeField": "projectId", "expression": "projectId"}]
                            },
                            "write": {
                              "title": [{"nativeField": "name", "expression": "$"}],
                              "project": [{"nativeField": "projectId", "expression": "$"}]
                            }},
                      "B": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "project": {"kind": "link", "cardinality": "one"}
                            },
                            "read": {
                              "title": [{"nativeField": "summary", "expression": "summary"}],
                              "project": [{"nativeField": "link", "expression": "link"}]
                            },
                            "write": {
                              "title": [{"nativeField": "summary", "expression": "$"}],
                              "project": [{"nativeField": "link", "expression": "$"}]
                            }}}},
                   "project": {"mappings": {
                      "A": {"canonFields": {
                              "title": {"kind": "scalar"}
                            },
                            "read": {
                              "title": [{"nativeField": "name", "expression": "name"}]
                            },
                            "write": {
                              "title": [{"nativeField": "name", "expression": "$"}]
                            }},
                      "B": {"canonFields": {
                              "title": {"kind": "scalar"}
                            },
                            "read": {
                              "title": [{"nativeField": "summary", "expression": "summary"}]
                            },
                            "write": {
                              "title": [{"nativeField": "summary", "expression": "$"}]
                            }}}}}}""");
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

    /**
     * The source side, handing out one batch of records per selection in the
     * order the flow declares them.
     *
     * <p>{@code listChanged} takes a scope and no selection, and until
     * multi-scope makes scopes configurable the load passes the same empty one
     * for every selection (D98) — so what tells this fake which pass is asking is
     * the order of the calls, exactly as the load makes them.
     */
    private static final class ScriptedSource extends FakeConnectorBase {

        private final List<Page<ExternalEntity>> pages;
        private int calls;

        private ScriptedSource(List<Page<ExternalEntity>> pages) {
            this.pages = pages;
        }

        /** One page per pass, in the order the load asks for them. */
        @SafeVarargs
        static ScriptedSource script(Page<ExternalEntity>... pages) {
            return new ScriptedSource(List.of(pages));
        }

        static ScriptedSource serving(List<ExternalEntity> records) {
            return new ScriptedSource(List.of(new Page<>(records, Optional.empty())));
        }

        @Override
        public Page<ExternalEntity> listChanged(
                ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
            return pages.get(Math.min(calls++, pages.size() - 1));
        }
    }

    /** The target system: records what it was asked to create and to update. */
    private static final class RecordingTarget extends FakeConnectorBase {

        private final List<EntityDraft> drafts = new ArrayList<>();
        private final List<Update> updates = new ArrayList<>();

        List<EntityDraft> drafts() {
            return List.copyOf(drafts);
        }

        List<Update> updates() {
            return List.copyOf(updates);
        }

        @Override
        public String create(EntityDraft draft) {
            drafts.add(draft);
            return "own-" + drafts.size();
        }

        @Override
        public void update(String id, EntityPatch patch) {
            updates.add(new Update(id, patch));
        }

        record Update(String id, EntityPatch patch) {
        }
    }

    @Test
    void theLinkPhaseEstablishesThePairsLinksAsPairIdentifiers() {
        // What the phase applied becomes the pair's baseline, in pair
        // identifiers rather than either side's (CANON-10, D140): the set is
        // the one both sides are compared with, so a side must not appear in
        // it.
        UUID flowId = flowLinkingWithin(TASK);
        ScriptedSource source = ScriptedSource.serving(List.of(
                record("EXT-2", "child", "EXT-1"),
                record("EXT-1", "parent", null)));

        batch(flowId, source, List.of(TASK)).run(flowId, dsl());

        SnapshotLinks child = linksOf(pairOf(flowId, TASK, "EXT-2").id());
        assertThat(child.written()).isTrue();
        assertThat(child.targetsOf("parent"))
                .containsExactly(pairOf(flowId, TASK, "EXT-1").id());
    }

    @Test
    void aRecordNamingNoTargetGetsAnEmptyBaselineRatherThanNone() {
        // CANON-10.2: the load writes no target for such a record, so its
        // links are empty on legitimate grounds. Left NULL, the first link
        // added to it later would be read as a missing baseline and would
        // never travel.
        UUID flowId = flowLinkingWithin(TASK);
        ScriptedSource source = ScriptedSource.serving(List.of(record("EXT-1", "alone", null)));

        batch(flowId, source, List.of(TASK)).run(flowId, dsl());

        SnapshotLinks links = linksOf(pairOf(flowId, TASK, "EXT-1").id());
        assertThat(links.written())
                .as("the record has no links, which is a baseline and not the absence of one")
                .isTrue();
        assertThat(links.targets()).isEmpty();
    }

    @Test
    void aPairWhoseLinksAreStillDeferredHasNoBaselineYet() {
        // Nothing was applied, so there is nothing to establish: a baseline
        // written here would say the pair holds no links while the phase is
        // still waiting to write them.
        UUID flowId = flowLinkingWithin(TASK);
        ScriptedSource source = ScriptedSource.serving(List.of(record("EXT-2", "child", "MISSING")));

        batch(flowId, source, List.of(TASK)).run(flowId, dsl());

        assertThat(pairOf(flowId, TASK, "EXT-2").state()).isEqualTo(PairState.DEFERRED);
        assertThat(linksOf(pairOf(flowId, TASK, "EXT-2").id()).written()).isFalse();
    }

    private SnapshotLinks linksOf(UUID pairId) {
        return new EntityPairSnapshotRepository(dsl()).findById(pairId).orElseThrow().links();
    }
}
