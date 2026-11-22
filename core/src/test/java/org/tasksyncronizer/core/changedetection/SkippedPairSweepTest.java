package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.CounterpartCreator;
import org.tasksyncronizer.core.initialload.CounterpartNotAttemptedException;
import org.tasksyncronizer.core.initialload.CreatedCounterpart;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;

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

/**
 * Tasks 8.1a and 8.1b: the D69 re-evaluation sweep the cycle owes
 * {@code entity-pair-lifecycle} (CD-5).
 *
 * <p>Both halves of the sweep ship there and neither has ever been called:
 * deciding which pairs are due is a query over pair state, applying the outcome
 * is a transition, and neither can happen without the pair's <em>record</em> —
 * which only this capability reads. The sweep is therefore the cycle's, and the
 * two halves are what it runs it with.
 */
class SkippedPairSweepTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-04T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final List<RaisedIncident> raised = new ArrayList<>();

    /** CD-5.1: a rule edit releases a pair whose record never changed. */
    @Test
    void aRuleEditReleasesASuppressedPairWhoseRecordNeverAppearsInAChangeSet() {
        UUID flowId = flowSkipping("draft");
        EntityPair suppressed = suppressedPair(flowId, "EXT-1", 1L);
        replaceRules(flowId, "archived");

        sweep(connectorHolding("EXT-1", "draft")).run(flowId, runningDocumentOf(flowId), versionOf(flowId), 100, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.find(dsl(), suppressed.id()))
                .as("the record still says 'draft'; what changed is that no rule now matches it, "
                        + "and the pair must not wait for an edit to its record to learn that")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.PENDING));
    }

    /** CD-5.2. */
    @Test
    void aStillSuppressedPairIsRestampedRatherThanOfferedAgainEveryCycle() {
        UUID flowId = flowSkipping("draft");
        EntityPair suppressed = suppressedPair(flowId, "EXT-1", 1L);
        replaceRules(flowId, "draft");
        long running = versionOf(flowId);

        sweep(connectorHolding("EXT-1", "draft")).run(flowId, runningDocumentOf(flowId), running, 100, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.find(dsl(), suppressed.id()))
                .hasValueSatisfying(pair -> {
                    assertThat(pair.state()).isEqualTo(PairState.SKIPPED);
                    assertThat(pair.skipConfigVersion()).isEqualTo(running);
                });
        assertThat(lifecycle.skippedPairsToReevaluate(dsl(), flowId, running, 100))
                .as("the sweep exists to catch a rule edit once, not to re-evaluate the whole "
                        + "suppressed population for ever")
                .isEmpty();
    }

    /** The version a tick <em>runs under</em> — never one observed from a save event. */
    @Test
    void aPairSuppressedUnderTheRunningVersionIsNotReconsidered() {
        UUID flowId = flowSkipping("draft");
        long running = versionOf(flowId);
        EntityPair suppressed = suppressedPair(flowId, "EXT-1", running);

        sweep(connectorHolding("EXT-1", "shipped")).run(flowId, runningDocumentOf(flowId), running, 100, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.find(dsl(), suppressed.id()))
                .as("nothing has been edited, so re-reading every suppressed record every cycle "
                        + "would be a full scan of the source for no news")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.SKIPPED));
    }

    /**
     * A rule that could not be evaluated at all suppresses nothing, so it
     * releases every {@code SKIPPED} pair of the flow at once. That is correct,
     * and it is exactly the moment an operator needs to be told the analyst's
     * rule is not in force.
     */
    @Test
    void aRuleThatCannotBeEvaluatedReleasesThePairAndIsReported() {
        UUID flowId = flowWithRawRules(
                """
                [{"condition": "$notAFunction(status)", "appliesTo": "toOwn"}]""");
        EntityPair suppressed = suppressedPair(flowId, "EXT-1", 0L);

        sweep(connectorHolding("EXT-1", "draft")).run(flowId, runningDocumentOf(flowId), versionOf(flowId), 100, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.find(dsl(), suppressed.id()))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.PENDING));
        assertThat(raised)
                .as("released silently, this reads to an operator as an ordinary rule edit")
                .isNotEmpty();
    }

    /**
     * The record is gone from the source. Detecting and acting on a physical
     * deletion belongs to {@code deletions} (D14, CD-14.2), so the sweep leaves
     * the pair exactly as it is rather than inventing an answer.
     */
    @Test
    void aSuppressedPairWhoseRecordHasVanishedIsLeftAloneAndReported() {
        UUID flowId = flowSkipping("draft");
        EntityPair suppressed = suppressedPair(flowId, "EXT-GONE", 1L);
        replaceRules(flowId, "archived");

        sweep(connectorHolding("EXT-1", "draft")).run(flowId, runningDocumentOf(flowId), versionOf(flowId), 100, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.find(dsl(), suppressed.id()))
                .as("absence from a read is not a confirmed deletion, and releasing the pair on it "
                        + "would create a counterpart for a record that is not there")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.SKIPPED));
        assertThat(raised).isNotEmpty();
    }

    /**
     * The other half of the claim above: a pair the sweep could not reach a
     * verdict on still leaves the queue, or the queue never drains.
     *
     * <p>The convergence the class javadoc promises — "the backlog shrinks tick
     * by tick rather than being re-read for ever" — is a property of every
     * outcome, not of the two happy ones. A flow whose suppressed records have
     * since been deleted from the source would otherwise hand every tick the
     * same pairs, spend the sweep's whole bound on them, and raise the same
     * incidents once a minute for ever.
     */
    @Test
    void aPairWhoseRecordHasVanishedStopsBeingOfferedOnEveryLaterTick() {
        UUID flowId = flowSkipping("draft");
        suppressedPair(flowId, "EXT-GONE", 1L);
        replaceRules(flowId, "archived");
        long running = versionOf(flowId);

        sweep(connectorHolding("EXT-1", "draft"))
                .run(flowId, runningDocumentOf(flowId), running, 100, NOON.plusSeconds(3600), dsl());

        assertThat(lifecycle.skippedPairsToReevaluate(dsl(), flowId, running, 100))
                .as("re-stamped rather than left: it was considered under this version and the "
                        + "incident says consideration reached no verdict — but a pair offered again "
                        + "every tick spends the sweep's whole bound and stops the flow polling")
                .isEmpty();
    }

    /**
     * The pair's selection is not in the document any more — dropped by the very
     * edit that bumped the version this sweep runs under.
     */
    @Test
    void aPairOfASelectionTheFlowNoLongerSynchronizesIsReportedRatherThanFatal() {
        UUID flowId = flowSkipping("draft");
        suppressedPair(flowId, "EXT-1", 1L);
        EntityPair stillJudged = lifecycle.skip(dsl(), lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, "defect", null, "EXT-2")).id(), 1L);
        replaceRules(flowId, "archived");
        long running = versionOf(flowId);

        sweep(connectorHolding("EXT-1", "draft").holdingWithStatus("EXT-2", NOON, "draft"))
                .run(flowId, runningDocumentOf(flowId), running, 100, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.findByState(dsl(), flowId, PairState.PENDING))
                .as("the pair whose selection the flow still carries is judged; a sibling belonging to "
                        + "a selection that was dropped must not take the whole sweep down with it")
                .hasSize(1);
        assertThat(pairs.find(dsl(), stillJudged.id()))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.SKIPPED));
        assertThat(raised).extracting(RaisedIncident::classifier)
                .contains(IncidentClassifier.SKIP_REEVALUATION_SELECTION_ABSENT);
        assertThat(lifecycle.skippedPairsToReevaluate(dsl(), flowId, running, 100)).isEmpty();
    }

    /**
     * One pair the sweep cannot judge must cost one pair, and nothing else.
     *
     * <p>The sweep runs first in the tick, so an exception escaping it abandons
     * the poll that follows and the resumption of deferred pairs that follows
     * that — every tick, for as long as the pair is there, with a stack trace as
     * the only trace. {@code SkipGate.reevaluate}'s own javadoc asks its caller
     * to tolerate a raise on one pair without abandoning the tick; this is that
     * toleration.
     */
    @Test
    void aPairWhoseRecordCannotBeReadIsReportedAndTheSweepCarriesOn() {
        UUID flowId = flowSkipping("draft");
        suppressedPair(flowId, "EXT-1", 1L);
        replaceRules(flowId, "archived");
        long running = versionOf(flowId);

        int evaluated = sweep(PollingFakeConnector.empty().refusingReads())
                .run(flowId, runningDocumentOf(flowId), running, 100, NOON.plusSeconds(3600), dsl());

        assertThat(evaluated).isEqualTo(1);
        assertThat(raised).extracting(RaisedIncident::classifier).contains(IncidentClassifier.SKIP_REEVALUATION_FAILED);
        assertThat(lifecycle.skippedPairsToReevaluate(dsl(), flowId, running, 100))
                .as("not re-stamped: the rule was never applied, so the edit is still owed to this "
                        + "pair and the next tick offers it again")
                .hasSize(1);
    }

    /** The bound reaches the query, so a tick hydrates what it can get through and no more. */
    @Test
    void theSweepSelectsNoMorePairsThanItsBound() {
        UUID flowId = flowSkipping("draft");
        for (int i = 0; i < 5; i++) {
            suppressedPair(flowId, "EXT-" + i, 1L);
        }
        replaceRules(flowId, "archived");

        PollingFakeConnector source = PollingFakeConnector.empty();
        for (int i = 0; i < 5; i++) {
            source.holdingWithStatus("EXT-" + i, NOON, "draft");
        }
        int evaluated = sweep(source)
                .run(flowId, runningDocumentOf(flowId), versionOf(flowId), 2, NOON.plusSeconds(3600), dsl());

        assertThat(evaluated)
                .as("a rule can hold back a whole category, and every pair costs a read of the "
                        + "external system under the flow's advisory lock")
                .isEqualTo(2);
        assertThat(pairs.findByState(dsl(), flowId, PairState.PENDING)).hasSize(2);
    }

    @Test
    @DisplayName("CD-21.1: пара неопрашиваемой стороны остаётся подавленной и штампуется без чтения и инцидента")
    void aPairOfAnUnpolledSideStaysSuppressedAndIsStampedWithoutARead() {
        UUID flowId = flowWithTheOwnSideUnpolled();
        EntityPair suppressed = suppressedPairOfTheOwnSide(flowId, "OWN-1", 1L);
        PollingFakeConnector own = PollingFakeConnector.empty().holdingWithStatus("OWN-1", NOON, "shipped");
        long running = versionOf(flowId);

        sweepOver(own).run(flowId, runningDocumentOf(flowId), running, 100, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.find(dsl(), suppressed.id()))
                .as("отпущенная в ожидание создания, такая пара не дождётся никого: запись больше не"
                        + " читают, и никакой такт к ней не вернётся (F13)")
                .hasValueSatisfying(pair -> {
                    assertThat(pair.state()).isEqualTo(PairState.SKIPPED);
                    assertThat(pair.skipConfigVersion()).isEqualTo(running);
                });
        assertThat(own.readsIssued())
                .as("решение принимается до внешнего чтения — иначе остаётся ровно та цена, ради"
                        + " снятия которой признак вводится")
                .isZero();
        assertThat(raised)
                .as("причина — свойство документа, а инцидент на пару остановил бы поток по порогу"
                        + " в момент переключения, и закрыть его было бы нечем (OPS-11)")
                .isEmpty();
    }

    @Test
    @DisplayName("CD-21.2: отштампованная пара на той же версии в очередь прохода не попадает")
    void aStampedPairIsNotOfferedAgainUnderTheSameVersion() {
        UUID flowId = flowWithTheOwnSideUnpolled();
        suppressedPairOfTheOwnSide(flowId, "OWN-1", 1L);
        long running = versionOf(flowId);

        sweepOver(PollingFakeConnector.empty())
                .run(flowId, runningDocumentOf(flowId), running, 100, NOON.plusSeconds(3600), dsl());

        assertThat(lifecycle.skippedPairsToReevaluate(dsl(), flowId, running, 100)).isEmpty();
    }

    @Test
    @DisplayName("CD-21.3: возврат опроса возвращает пару в проход, и правило вычисляется по ней заново")
    void turningPollingBackOnPutsThePairBackIntoTheSweep() {
        UUID flowId = flowWithTheOwnSideUnpolled();
        EntityPair suppressed = suppressedPairOfTheOwnSide(flowId, "OWN-1", 1L);
        PollingFakeConnector own = PollingFakeConnector.empty().holdingWithStatus("OWN-1", NOON, "shipped");
        sweepOver(own).run(flowId, runningDocumentOf(flowId), versionOf(flowId), 100,
                NOON.plusSeconds(3600), dsl());

        configs.save(dsl(), flowId, ownSideRules(false), versionOf(flowId));
        long returned = versionOf(flowId);
        assertThat(lifecycle.skippedPairsToReevaluate(dsl(), flowId, returned, 100))
                .extracting(EntityPair::id)
                .containsExactly(suppressed.id());

        sweepOver(own).run(flowId, runningDocumentOf(flowId), returned, 100, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.find(dsl(), suppressed.id()))
                .as("запись больше не черновик, и правило, вычисленное заново, её отпускает")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.PENDING));
    }

    @Test
    @DisplayName("CD-21.4: вся популяция штампуется одним проходом, не тратя его предела")
    void theWholePopulationIsStampedInOnePassWithoutSpendingItsBound() {
        UUID flowId = flowWithTheOwnSideUnpolled();
        for (int i = 0; i < 10; i++) {
            suppressedPairOfTheOwnSide(flowId, "OWN-" + i, 1L);
        }
        EntityPair external = lifecycle.skip(dsl(), lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-1")).id(), 1L);
        long running = versionOf(flowId);
        PollingFakeConnector source = PollingFakeConnector.empty().holdingWithStatus("EXT-1", NOON, "shipped");

        int evaluated = sweepOver(PollingFakeConnector.empty(), source)
                .run(flowId, runningDocumentOf(flowId), running, 1, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.findByState(dsl(), flowId, PairState.SKIPPED))
                .as("все десять подавленных пар своей стороны отштампованы одним проходом")
                .filteredOn(pair -> pair.identity().externalIdA() != null)
                .hasSize(10)
                .allSatisfy(pair -> assertThat(pair.skipConfigVersion()).isEqualTo(running));
        assertThat(evaluated)
                .as("предел прохода — одна пара, и достался он паре противоположной стороны")
                .isEqualTo(1);
        assertThat(pairs.find(dsl(), external.id()))
                .as("законно подавленная пара внешней стороны переоценена в том же такте")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.PENDING));
    }

    // --- CD-5 as amended by create-permit: a released pair is created -------

    @Test
    @DisplayName("CD-5.1 / CD-5.5: the rule is gone and the record behind the watermark — the pair is created in the same tick")
    void aReleasedPairIsCreatedInTheSameTick() {
        UUID flowId = flowSkipping("draft");
        EntityPair suppressed = suppressedPair(flowId, "EXT-1", 1L);
        replaceRules(flowId, "archived");
        List<String> created = new ArrayList<>();

        sweepCreating(connectorHolding("EXT-1", "draft"), (record, pairId, recorder, context) -> {
            created.add(record.entity().id());
            recorder.created("own-" + record.entity().id());
            return CreatedCounterpart.complete("own-" + record.entity().id(), canonOf(record));
        }).run(flowId, runningDocumentOf(flowId), versionOf(flowId), 100, NOON.plusSeconds(3600), dsl());

        assertThat(created)
                .as("no poll window will bring this record back, so the sweep that released it creates it")
                .containsExactly("EXT-1");
        EntityPair after = pairs.find(dsl(), suppressed.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(PairState.SYNCED);
        assertThat(after.identity().externalIdA()).isEqualTo("own-EXT-1");
        assertThat(raised)
                .as("no create was ever issued for it, so nothing about it is unconfirmed")
                .noneMatch(incident -> incident.classifier() == IncidentClassifier.CREATE_UNCONFIRMED);
    }

    /**
     * A tombstone is not a record to release. Since the sweep hands a released
     * pair to the door that issues {@code create}, a record the source says is
     * deleted would get a counterpart in the target that nothing ever removes
     * (F13) — so it is met as the absent record is, before any rule is judged.
     */
    @Test
    @DisplayName("CD-5.1 / CD-5.5: a record the source reports deleted is neither released nor created")
    void aSuppressedPairWhoseRecordIsATombstoneIsNotCreated() {
        UUID flowId = flowSkipping("draft");
        EntityPair suppressed = suppressedPair(flowId, "EXT-1", 1L);
        replaceRules(flowId, "archived");
        long running = versionOf(flowId);
        List<String> created = new ArrayList<>();

        sweepCreating(PollingFakeConnector.empty().holdingTombstone("EXT-1", NOON),
                (record, pairId, recorder, context) -> {
                    created.add(record.entity().id());
                    recorder.created("own-" + record.entity().id());
                    return CreatedCounterpart.complete("own-" + record.entity().id(), canonOf(record));
                }).run(flowId, runningDocumentOf(flowId), running, 100, NOON.plusSeconds(3600), dsl());

        assertThat(created)
                .as("a counterpart created for a deleted record is one nothing will ever delete")
                .isEmpty();
        assertThat(pairs.find(dsl(), suppressed.id()).orElseThrow().state()).isEqualTo(PairState.SKIPPED);
        assertThat(raised)
                .extracting(RaisedIncident::classifier)
                .containsExactly(IncidentClassifier.SKIP_REEVALUATION_RECORD_ABSENT);
        assertThat(lifecycle.skippedPairsToReevaluate(dsl(), flowId, running, 100))
                .as("stamped like an absent record, or it is read again on every tick")
                .isEmpty();
    }

    @Test
    @DisplayName("CD-5.6: a creation that never reached the target leaves the pair permitted, and the tick goes on")
    void aCreationThatWasNotIssuedIsHeldBackAndLeftToThePass() {
        UUID flowId = flowSkipping("draft");
        EntityPair suppressed = suppressedPair(flowId, "EXT-1", 1L);
        replaceRules(flowId, "archived");

        int evaluated = sweepCreating(connectorHolding("EXT-1", "draft"), (record, pairId, recorder, context) -> {
            throw new CounterpartNotAttemptedException("rate limited",
                    new org.tasksyncronizer.core.connector.TransientConnectorException("429"));
        }).run(flowId, runningDocumentOf(flowId), versionOf(flowId), 100, NOON.plusSeconds(3600), dsl());

        assertThat(evaluated).isEqualTo(1);
        assertThat(pairs.find(dsl(), suppressed.id()).orElseThrow().state()).isEqualTo(PairState.PENDING);
        assertThat(pairs.createPermittedAt(dsl(), suppressed.id()))
                .as("the pass creating permitted pairs picks it up (IL-21)")
                .isPresent();
        assertThat(raised)
                .as("the rule was applied to the pair; a re-evaluation failure would name the wrong cause")
                .noneMatch(incident -> incident.classifier() == IncidentClassifier.SKIP_REEVALUATION_FAILED);
    }

    @Test
    @DisplayName("CD-5.7: a named refusal parks the released pair in ERROR, and the sweep goes on to the next")
    void aNamedRefusalParksTheReleasedPair() {
        UUID flowId = flowSkipping("draft");
        EntityPair first = suppressedPair(flowId, "EXT-1", 1L);
        EntityPair second = suppressedPair(flowId, "EXT-2", 1L);
        replaceRules(flowId, "archived");
        PollingFakeConnector external = connectorHolding("EXT-1", "draft").holdingWithStatus("EXT-2", NOON, "draft");
        List<String> created = new ArrayList<>();

        sweepCreating(external, (record, pairId, recorder, context) -> {
            if (record.entity().id().equals("EXT-1")) {
                throw new org.tasksyncronizer.core.connector.CreateRefusedException("400");
            }
            created.add(record.entity().id());
            recorder.created("own-" + record.entity().id());
            return CreatedCounterpart.complete("own-" + record.entity().id(), canonOf(record));
        }).run(flowId, runningDocumentOf(flowId), versionOf(flowId), 100, NOON.plusSeconds(3600), dsl());

        assertThat(pairs.find(dsl(), first.id()).orElseThrow().state()).isEqualTo(PairState.ERROR);
        assertThat(pairs.createPermittedAt(dsl(), first.id())).isPresent();
        assertThat(raised).extracting(RaisedIncident::classifier).contains(IncidentClassifier.CREATE_REFUSED);
        assertThat(created).containsExactly("EXT-2");
        assertThat(pairs.find(dsl(), second.id()).orElseThrow().state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("CD-5 / IL-8.6: a credential refusal on the creation is the account's, and travels to the job's boundary")
    void aCredentialRefusalTravelsOn() {
        UUID flowId = flowSkipping("draft");
        EntityPair suppressed = suppressedPair(flowId, "EXT-1", 1L);
        replaceRules(flowId, "archived");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sweepCreating(connectorHolding("EXT-1", "draft"),
                        (record, pairId, recorder, context) -> {
                            throw new org.tasksyncronizer.core.connector.CredentialRefusedException("401");
                        })
                        .run(flowId, runningDocumentOf(flowId), versionOf(flowId), 100,
                                NOON.plusSeconds(3600), dsl()))
                .isInstanceOf(org.tasksyncronizer.core.connector.CredentialRefusedException.class);

        assertThat(pairs.find(dsl(), suppressed.id()).orElseThrow().state()).isEqualTo(PairState.PENDING);
        assertThat(pairs.createPermittedAt(dsl(), suppressed.id()))
                .as("nothing was written: the permit goes back (PAIR-25.8)")
                .isPresent();
    }

    @Test
    @DisplayName("CD-5: the counterparts the sweep created are counted at INFO once per tick")
    void theSweepCountsWhatItCreatedAtInfo() {
        UUID flowId = flowSkipping("draft");
        suppressedPair(flowId, "EXT-1", 1L);
        suppressedPair(flowId, "EXT-2", 1L);
        replaceRules(flowId, "archived");
        PollingFakeConnector external = connectorHolding("EXT-1", "draft").holdingWithStatus("EXT-2", NOON, "draft");
        SkippedPairSweep sweep = sweepCreating(external, (record, pairId, recorder, context) -> {
            recorder.created("own-" + record.entity().id());
            return CreatedCounterpart.complete("own-" + record.entity().id(), canonOf(record));
        });

        List<ch.qos.logback.classic.spi.ILoggingEvent> lines = org.tasksyncronizer.core.CapturedLogs.of(
                SkippedPairSweep.class,
                () -> sweep.run(flowId, runningDocumentOf(flowId), versionOf(flowId), 100,
                        NOON.plusSeconds(3600), dsl()));

        assertThat(lines)
                .filteredOn(line -> line.getLevel() == ch.qos.logback.classic.Level.INFO)
                .extracting(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                .singleElement()
                .satisfies(message -> assertThat(message).contains("2 counterpart(s)").doesNotContain("EXT-"));
    }

    private SkippedPairSweep sweepCreating(PollingFakeConnector external, CounterpartCreator creator) {
        Connectors connectors = Connectors.of(Map.of("own-system", PollingFakeConnector.empty(), "jira", external));
        LoadMatcher door = new LoadMatcher(configs, lifecycle, pairs, creator, (ctx, incident) -> raised.add(incident));
        return new SkippedPairSweep(connectors, lifecycle, (ctx, incident) -> raised.add(incident),
                Clock.fixed(NOON, ZoneOffset.UTC), door);
    }

    private static org.tasksyncronizer.core.canon.CanonEntity canonOf(LoadedRecord record) {
        return new org.tasksyncronizer.core.canon.CanonEntity(
                record.entity().id(), record.selection(), record.entity().updatedAt(), false,
                Map.of(), Map.of("title", MAPPER.getNodeFactory().textNode("an issue")), 1);
    }

    // --- wiring -----------------------------------------------------------

    private SkippedPairSweep sweep(PollingFakeConnector external) {
        return new SkippedPairSweep(
                Connectors.of(Map.of("own-system", PollingFakeConnector.empty(), "jira", external)),
                lifecycle,
                (ctx, incident) -> raised.add(incident),
                Clock.fixed(NOON, ZoneOffset.UTC));
    }

    private SkippedPairSweep sweepOver(PollingFakeConnector own) {
        return sweepOver(own, PollingFakeConnector.empty());
    }

    private SkippedPairSweep sweepOver(PollingFakeConnector own, PollingFakeConnector external) {
        return new SkippedPairSweep(
                Connectors.of(Map.of("own-system", own, "jira", external)),
                lifecycle,
                (ctx, incident) -> raised.add(incident),
                Clock.fixed(NOON, ZoneOffset.UTC));
    }

    /** A pair reserved for an own-side record and then suppressed under {@code version}. */
    private EntityPair suppressedPairOfTheOwnSide(UUID flowId, String externalId, long version) {
        EntityPair reserved = lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, externalId, null));
        return lifecycle.skip(dsl(), reserved.id(), version);
    }

    /**
     * A flow suppressing drafts in both directions whose own side is declared
     * unpolled, saved twice so that pairs suppressed under version 1 are behind.
     */
    private UUID flowWithTheOwnSideUnpolled() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, ownSideRules(true), 0);
        configs.save(dsl(), flowId, ownSideRules(true), 1);
        return flowId;
    }

    private static JsonNode ownSideRules(boolean ownUnpolled) {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true%s},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"skipRules": [{"condition": "status = 'draft'"}]}}}"""
                .formatted(ownUnpolled ? ", \"polled\": false" : ""));
    }

    private PollingFakeConnector connectorHolding(String id, String status) {
        return PollingFakeConnector.empty().holdingWithStatus(id, NOON, status);
    }

    /** A pair reserved for a source record and then suppressed under {@code version}. */
    private EntityPair suppressedPair(UUID flowId, String externalId, long version) {
        EntityPair reserved = lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, null, externalId));
        return lifecycle.skip(dsl(), reserved.id(), version);
    }

    /** The document the tick is running, as the cycle hands it to the sweep. */
    private FlowConfigEnvelope runningDocumentOf(UUID flowId) {
        return FlowConfigEnvelope.of(configs.find(dsl(), flowId).orElseThrow().document());
    }

    private long versionOf(UUID flowId) {
        return configs.versionOf(dsl(), flowId).orElseThrow();
    }

    private UUID flowSkipping(String status) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, skipping(status), 0);
        // A second save, so the pairs suppressed under version 1 below are
        // genuinely behind the version a tick runs under.
        configs.save(dsl(), flowId, skipping(status), 1);
        return flowId;
    }

    private UUID flowWithRawRules(String rules) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, documentWithRules(rules), 0);
        return flowId;
    }

    private void replaceRules(UUID flowId, String status) {
        configs.save(dsl(), flowId, skipping(status), versionOf(flowId));
    }

    private static JsonNode skipping(String status) {
        return documentWithRules(
                """
                [{"condition": "status = '%s'", "appliesTo": "toOwn"}]""".formatted(status));
    }

    private static JsonNode documentWithRules(String rules) {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"skipRules": %s}}}""".formatted(rules));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
