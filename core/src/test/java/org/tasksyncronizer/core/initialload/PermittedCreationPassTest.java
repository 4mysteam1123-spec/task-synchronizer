package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * IL-21: a pair carrying the permit to create is created by the load — a
 * refusal once a retry has put it back to work, a pair released from
 * {@code SKIPPED} whose creation did not happen where it was released, a
 * reservation interrupted before its {@code create} — and a pair without the
 * permit never is.
 *
 * <p>Without this pass such a pair was created by nothing once its record lay
 * behind the watermark: the source cursor is drained, and the poll tick reads
 * only its overlap window.
 */
class PermittedCreationPassTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-25T12:00:00Z");
    private static final Instant LONG_AFTER = NOON.plusSeconds(3600);

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final List<RaisedIncident> incidents = new ArrayList<>();

    private final InMemoryConnector own = InMemoryConnector.builder().build();
    private final InMemoryConnector external = InMemoryConnector.builder().build();
    private final Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));

    @Test
    @DisplayName("IL-21.1: the cause fixed and a retry applied, the next batch creates the counterpart")
    void aRetriedRefusalIsCreated() {
        UUID flowId = flowMapping();
        EntityPair pair = refusedAndRetried(flowId, "3558");

        int spent = retry().create(flowId, TASK, 10, LONG_AFTER, dsl());

        assertThat(spent).isEqualTo(1);
        EntityPair after = pairs.find(dsl(), pair.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(PairState.SYNCED);
        assertThat(after.identity().idOn(SideLabel.A)).isNotNull();
        assertThat(pairs.createPermittedAt(dsl(), pair.id())).isEmpty();
        assertThat(recordsIn(own)).hasSize(1);
    }

    @Test
    @DisplayName("IL-21.2: refused again, the pair is back in ERROR with the same cause")
    void aRefusalAgainParksItAgain() {
        UUID flowId = flowMapping();
        EntityPair pair = refusedAndRetried(flowId, "3558");
        incidents.clear();
        own.refuseNextCreations(1);

        retry().create(flowId, TASK, 10, LONG_AFTER, dsl());

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.ERROR);
        assertThat(pairs.createPermittedAt(dsl(), pair.id())).isPresent();
        assertThat(incidents).extracting(RaisedIncident::classifier)
                .containsExactly(IncidentClassifier.CREATE_REFUSED);
        assertThat(recordsIn(own)).isEmpty();
    }

    @Test
    @DisplayName("IL-21.3: a source record gone while the pair waited releases the reservation")
    void aVanishedSourceReleasesTheReservation() {
        UUID flowId = flowMapping();
        EntityPair pair = refusedAndRetried(flowId, "3558");
        external.forget("3558");

        retry().create(flowId, TASK, 10, LONG_AFTER, dsl());

        assertThat(pairs.find(dsl(), pair.id())).isEmpty();
        assertThat(recordsIn(own)).isEmpty();
    }

    @Test
    @DisplayName("IL-21.4: a reservation without the permit is the uncertainty of IL-8.2 and is not taken")
    void anUnpermittedReservationIsNotTaken() {
        UUID flowId = flowMapping();
        external.seed("3558", NOON, payload("an issue"));
        EntityPair issued = lifecycle.createPending(dsl(), new org.tasksyncronizer.core.pair.EntityPairIdentity(
                flowId, TASK, null, "3558"));
        lifecycle.consumeCreatePermit(dsl(), issued.id());

        int spent = retry().create(flowId, TASK, 10, LONG_AFTER, dsl());

        assertThat(spent).isZero();
        assertThat(recordsIn(own)).isEmpty();
    }

    @Test
    @DisplayName("PAIR-25.4: an unnamed outcome of the repeated create leaves no permit and says so")
    void anUnnamedOutcomeLeavesNoPermit() {
        UUID flowId = flowMapping();
        EntityPair pair = refusedAndRetried(flowId, "3558");
        incidents.clear();
        own.answerNextCreationWithoutAnId();

        retry().create(flowId, TASK, 10, LONG_AFTER, dsl());

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.PENDING);
        assertThat(pairs.createPermittedAt(dsl(), pair.id()))
                .as("the second create may have written; a third would be a duplicate")
                .isEmpty();
        assertThat(incidents).extracting(RaisedIncident::classifier)
                .containsExactly(IncidentClassifier.CREATE_UNCONFIRMED);
    }

    @Test
    @DisplayName("IL-21: a counterpart created by the pass ends the waits that named its record")
    void theCreatedPairEndsTheWaitsOnIt() {
        UUID flowId = flowMapping();
        refusedAndRetried(flowId, "3558");
        List<String> announced = new ArrayList<>();
        LoadedLinks recording = new LoadedLinks() {
            @Override
            public void recordPending(org.jooq.DSLContext lockedContext, org.tasksyncronizer.core.links.PendingLinks pending) {
            }

            @Override
            public void recordLoaded(org.jooq.DSLContext lockedContext, UUID flow, SideLabel side, String externalId) {
                announced.add(side + ":" + externalId);
            }
        };
        LoadMatcher matcher = new LoadMatcher(configs, lifecycle, pairs,
                new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                        EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                        new RevisionReplayProgressRepository(),
                        (ctx, incident) -> incidents.add(incident)),
                (ctx, incident) -> incidents.add(incident), recording);

        new PermittedCreationPass(configs, connectors, pairs, lifecycle, matcher, Clock.fixed(NOON, ZoneOffset.UTC))
                .create(flowId, TASK, 10, LONG_AFTER, dsl());

        assertThat(announced)
                .as("a child deferred on this record resumes through the same path as for any created pair (IL-9)")
                .contains("B:3558");
    }

    @Test
    @DisplayName("IL-6.4: the pass spends at most the batch's remaining budget")
    void thePassKeepsToTheBudget() {
        UUID flowId = flowMapping();
        refusedAndRetried(flowId, "1");
        refusedAndRetried(flowId, "2");
        refusedAndRetried(flowId, "3");

        int spent = retry().create(flowId, TASK, 2, LONG_AFTER, dsl());

        assertThat(spent).isEqualTo(2);
        assertThat(recordsIn(own)).hasSize(2);
    }

    @Test
    @DisplayName("IL-21: an unreadable source record is not charged to the budget and waits behind the rest")
    void unreadablePairsNeitherSpendTheBudgetNorBlockThePairsBehindThem() {
        UUID flowId = flowMapping();
        EntityPair first = refusedAndRetried(flowId, "1");
        EntityPair second = refusedAndRetried(flowId, "2");
        EntityPair third = refusedAndRetried(flowId, "3");
        // The youngest permit, so that ordered by the permit alone it would never
        // be reached while the two in front of it stay unreadable.
        dsl().update(ENTITY_PAIR)
                .set(ENTITY_PAIR.CREATE_PERMITTED_AT,
                        NOON.plusSeconds(60).atOffset(ZoneOffset.UTC))
                .where(ENTITY_PAIR.ID.eq(third.id()))
                .execute();
        external.refuseReadOf("1", new org.tasksyncronizer.core.connector.TargetMissingException("1", "404"));
        external.refuseReadOf("2", new org.tasksyncronizer.core.connector.TargetMissingException("2", "404"));

        int spentFirst = retry().create(flowId, TASK, 2, LONG_AFTER, dsl());
        int spentSecond = retry().create(flowId, TASK, 1, LONG_AFTER, dsl());

        assertThat(spentFirst)
                .as("a read that concludes nothing is no work done: charged, a budget's worth of such pairs"
                        + " would starve the rest of the load for good")
                .isZero();
        assertThat(spentSecond).isEqualTo(1);
        assertThat(recordsIn(own))
                .as("the pair behind the unreadable ones is reached by the next batch, not never")
                .hasSize(1);
        assertThat(List.of(first, second)).allSatisfy(pair -> {
            EntityPair now = pairs.find(dsl(), pair.id()).orElseThrow();
            assertThat(now.state()).isEqualTo(PairState.PENDING);
            assertThat(pairs.createPermittedAt(dsl(), pair.id()))
                    .as("a refused read is a signal, never a verdict (CONN-23)")
                    .isPresent();
        });
    }

    @Test
    @DisplayName("IL-21: a pair waiting for the pass is not reported unconfirmed when its page is re-read")
    void aPairWaitingForThePassIsNotUnconfirmed() {
        UUID flowId = flowMapping();
        refusedAndRetried(flowId, "3558");
        incidents.clear();

        matcher(connectors).accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                external.get("3558").orElseThrow()), dsl());

        assertThat(incidents)
                .as("the permit says nothing was written; CREATE_UNCONFIRMED would send an operator to look for"
                        + " a record that does not exist, and no retry would ever close it (OPS-26)")
                .noneMatch(incident -> incident.classifier() == IncidentClassifier.CREATE_UNCONFIRMED);
    }

    @Test
    @DisplayName("IL-21.6: a pair released from SKIPPED whose record is behind the watermark is created, not reported")
    void aReleasedPairBehindTheWatermarkIsCreated() {
        UUID flowId = flowMapping();
        external.seed("3558", NOON, payload("an issue"));
        EntityPair reserved = lifecycle.createPending(dsl(), new org.tasksyncronizer.core.pair.EntityPairIdentity(
                flowId, TASK, null, "3558"));
        lifecycle.skip(dsl(), reserved.id(), 1L);
        // Released by the D69 sweep, whose creation then did not happen — a
        // transient failure, the tick's deadline. The record changes no more,
        // so no poll window will bring it back.
        lifecycle.releaseFromSkip(dsl(), reserved.id());

        int spent = retry().create(flowId, TASK, 10, LONG_AFTER, dsl());

        assertThat(spent).isEqualTo(1);
        EntityPair after = pairs.find(dsl(), reserved.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(PairState.SYNCED);
        assertThat(recordsIn(own)).hasSize(1);
        assertThat(incidents).noneMatch(incident -> incident.classifier() == IncidentClassifier.CREATE_UNCONFIRMED);
    }

    @Test
    @DisplayName("PAIR-25.7: a reservation interrupted before its create is created by the pass")
    void aReservationInterruptedBeforeItsCreateIsCreated() {
        UUID flowId = flowMapping();
        external.seed("3558", NOON, payload("an issue"));
        // The process died after the reservation committed and before the
        // creation path took the permit away.
        EntityPair reserved = lifecycle.createPending(dsl(), new org.tasksyncronizer.core.pair.EntityPairIdentity(
                flowId, TASK, null, "3558"));

        retry().create(flowId, TASK, 10, LONG_AFTER, dsl());

        assertThat(pairs.find(dsl(), reserved.id()).orElseThrow().state()).isEqualTo(PairState.SYNCED);
        assertThat(recordsIn(own)).hasSize(1);
        assertThat(incidents).isEmpty();
    }

    @Test
    @DisplayName("IL-21.7: a pass that consumed the permit and died leaves a pair no later pass takes")
    void aConsumedPermitIsNotTakenAgain() {
        UUID flowId = flowMapping();
        EntityPair pair = refusedAndRetried(flowId, "3558");
        // What the process leaves if it dies between taking the permit away
        // and the create's answer.
        lifecycle.consumeCreatePermit(dsl(), pair.id());

        int spent = retry().create(flowId, TASK, 10, LONG_AFTER, dsl());

        assertThat(spent).isZero();
        assertThat(recordsIn(own)).isEmpty();
    }

    /** What the boundary leaves and an operator's retry turns back to work. */
    private EntityPair refusedAndRetried(UUID flowId, String sourceId) {
        external.seed(sourceId, NOON, payload("an issue " + sourceId));
        own.refuseNextCreations(1);
        matcher(connectors).accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                external.get(sourceId).orElseThrow()), dsl());
        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, sourceId).orElseThrow();
        assertThat(pair.state()).isEqualTo(PairState.ERROR);
        return lifecycle.retry(dsl(), pair.id());
    }

    private PermittedCreationPass retry() {
        return retry(connectors);
    }

    private PermittedCreationPass retry(Connectors with) {
        return new PermittedCreationPass(configs, with, pairs, lifecycle, matcher(with),
                Clock.fixed(NOON, ZoneOffset.UTC));
    }

    private LoadMatcher matcher(Connectors with) {
        return new LoadMatcher(configs, lifecycle, pairs,
                new LoadCounterpartCreator(configs, with, UserIdentityResolvers.empty(),
                        EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                        new RevisionReplayProgressRepository(),
                        (ctx, incident) -> incidents.add(incident)),
                (ctx, incident) -> incidents.add(incident));
    }

    private static List<String> recordsIn(InMemoryConnector target) {
        return target.listIds(ScopeDescriptor.everything(), java.util.Optional.empty()).items();
    }

    private static JsonNode payload(String summary) {
        return read("{\"summary\": \"" + summary + "\"}");
    }

    /** Side B (jira) is the source; side A (the own system) is written. */
    private UUID flowMapping() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}"""), 0);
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
