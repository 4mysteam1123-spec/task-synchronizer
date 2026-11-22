package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LinkAttachmentPhase;
import org.tasksyncronizer.core.conflictconsole.ComparisonRegistries;
import org.tasksyncronizer.core.conflictconsole.PairComparison;
import org.tasksyncronizer.core.conflictconsole.PairComparisons;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.initialload.LinkBookkeeping;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkOrigin;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.LinkWriteConfirmations;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRows;
import org.tasksyncronizer.core.conflictresolution.MasterTieBreak;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.tasksyncronizer.core.jooq.tables.LinkAttachment.LINK_ATTACHMENT;

/**
 * Carrying a change to a <em>link</em> of a record that already has a pair
 * (LINK-20 … LINK-22), against the real mapping, real connectors and a real
 * snapshot.
 *
 * <p>Until this capability a link travelled exactly once, when its pair was
 * created: the snapshot held no links, so there was nothing to compare a later
 * set against, and the applying half excluded link fields by name. What is
 * exercised here is the whole of the replacement — the baseline (CANON-10), the
 * comparison by set of pair identifiers, the carrier the change travels in
 * (LINK-24) and the pass that writes it as a step of the poll tick (LINK-25).
 */
class LinkChangePropagationTest extends AbstractChangeApplicationPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-11T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PendingOperations operations = new PendingOperations();
    private final Clock clock = Clock.fixed(NOON, ZoneOffset.UTC);
    private final PairLifecycle lifecycle = new PairLifecycle(clock, operations);
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("LINK-20.1: a record re-parented on one side is re-parented on the other")
    void aRecordHungUnderAnotherParentCarriesTheNewParentTranslatedThroughThePair() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.reparent("EXT-1", "EXT-8");

        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId"))
                .as("the link names the new parent as the *own* system knows it (D121, LINK-2)")
                .isEqualTo(fixture.counterpartOf("EXT-8"));
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent"))
                .as("and the baseline moved with it, so the next tick finds nothing")
                .containsExactly(fixture.pairOf("EXT-8").id());
    }

    @Test
    @DisplayName("LINK-20.2: the same targets in another order are not a change")
    void theSameTargetsInAnotherOrderWriteNothing() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8", "EXT-9");
        fixture.pollTick("EXT-1");
        int writesSoFar = fixture.own.patchesReceived().size();

        fixture.blocks("EXT-1", "EXT-9", "EXT-8");
        fixture.pollTick("EXT-1");

        assertThat(fixture.own.patchesReceived())
                .as("order is not composition, and a comparison that read it would write on every"
                        + " tick for ever")
                .hasSize(writesSoFar);
    }

    @Test
    @DisplayName("LINK-20.3: a link out of the flow is not a divergence on either tick")
    void aTargetOutsideTheFlowNeverReadsAsSomethingTheOtherSideRemoved() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.blocksVerbatim("EXT-1", fixture.id("EXT-8"), "NEIGHBOURING-PROJECT-42");
        fixture.pollTick("EXT-1");
        raised.clear();

        fixture.pollTick("EXT-1");
        fixture.pollTickFrom(SideLabel.A, fixture.counterpartOf("EXT-1"));

        assertThat(raised.stream().map(RaisedIncident::detail).map(detail -> detail.classifier()))
                .as("the platform neither carries a link out of the flow nor removes it nor calls it"
                        + " a divergence — for the comparison it does not exist (D141)")
                .doesNotContain(IncidentClassifier.BOTH_SIDES_DIVERGED);
    }

    @Test
    @DisplayName("LINK-22.1: a link taken away at the source is taken away on the other side")
    void aLinkRemovedAtTheSourceIsRemovedOnTheCounterpart() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.reparent("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");

        fixture.reparent("EXT-1", null);
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId"))
                .as("a cleared `cardinality: one` link is the same removal as any other (LINK-22)")
                .isNull();
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent")).isEmpty();
    }

    @Test
    @DisplayName("CANON-10.2: the first link on a record that had none travels")
    void theFirstLinkAddedToARecordWithNoneIsCarried() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        assertThat(fixture.snapshotOf("EXT-1").links().written())
                .as("a record the load found no target for has an empty baseline, not a missing one")
                .isTrue();

        fixture.reparent("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId")).isEqualTo(fixture.counterpartOf("EXT-9"));
    }

    @Test
    @DisplayName("LINK-21.1: one unpaired target of three holds back all three")
    void aTargetWithNoPairAnywhereDefersTheWholeFieldAndCompletesWhenItArrives() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8", "EXT-9", "EXT-LATER");

        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .as("a `many` field written half way reads to every later comparison as members the"
                        + " other side removed, which is indistinguishable from a real removal")
                .isEmpty();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DEFERRED);

        fixture.arrive("EXT-LATER");
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLinks("EXT-1", "blocks")).containsExactlyInAnyOrder(
                fixture.counterpartOf("EXT-8"),
                fixture.counterpartOf("EXT-9"),
                fixture.counterpartOf("EXT-LATER"));
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("LINK-23.1: a target another flow pairs is reported, and the pair is not deferred")
    void aTargetPairedByAnotherFlowIsAFixedImpossibilityRatherThanAWait() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        String elsewhere = pairedByAnotherFlow();
        // Beside a target this flow does pair, because a field whose *only*
        // target resolves to nothing here is not a change this flow can see at
        // all: the canonical set is pairs, and that target contributes none
        // (D141). What LINK-23 is about is the field being carried and one of
        // its targets turning out to belong elsewhere.
        fixture.blocksVerbatim("EXT-1", fixture.id("EXT-8"), elsewhere);
        // And a second link field of the same record, which resolves perfectly
        // well: "minus one link" has to mean minus that one.
        fixture.reparent("EXT-1", "EXT-9");

        fixture.pollTick("EXT-1");

        assertThat(raised).extracting(incident -> incident.detail().classifier())
                .contains(IncidentClassifier.LINK_TARGET_IN_ANOTHER_FLOW);
        assertThat(raised).filteredOn(incident ->
                        incident.detail().classifier() == IncidentClassifier.LINK_TARGET_IN_ANOTHER_FLOW)
                .singleElement()
                .satisfies(incident -> {
                    assertThat(incident.detail().fields())
                            .as("the identifier goes in the key the classifier declares for it, or"
                                    + " the console has nothing to filter on")
                            .containsEntry("identifier", elsewhere);
                    assertThat(incident.detail().fields().get("message"))
                            .as("and the message names the class of fault and no instance of it:"
                                    + " the detail is hashed into the fingerprint the threshold"
                                    + " groups by, so a per-pair list of flows gives every pair a"
                                    + " cause of its own (OPS-4)")
                            .doesNotContain(elsewhere);
                });
        assertThat(fixture.pairOf("EXT-1").state())
                .as("a wait here would be a wait for a pair that already exists, ending at the TTL"
                        + " with the record in ERROR over a link this flow does not carry")
                .isEqualTo(PairState.SYNCED);
        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .as("the field is dropped whole: written without the target that belongs"
                        + " elsewhere, a `many` field reads as a set the source never had")
                .isEmpty();
        assertThat(fixture.ownLink("EXT-1", "parentId"))
                .as("its companion resolved, and holding it back would lose the record's parent"
                        + " over a link nobody carries")
                .isEqualTo(fixture.counterpartOf("EXT-9"));
        assertThat(fixture.owedLinkRowsOf("EXT-1"))
                .as("and the row is closed rather than left for a pass that can never complete it:"
                        + " the window is ordered by pair id, so a row that is never finished and"
                        + " never parked fills every batch for ever")
                .isEmpty();
    }

    @Test
    @DisplayName("LINK-26.1: a wait whose subject the source dropped is closed, and the pair resumes")
    void aWaitThatLostItsSubjectIsClosedAsWithdrawnAndThePairResumes() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8", "EXT-LATER");
        fixture.pollTick("EXT-1");
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DEFERRED);

        // The link nobody is waiting for any more: the source no longer names it.
        fixture.blocks("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("left standing, the wait would hold the pair to the deferred-work TTL and take"
                        + " it to ERROR over a link nobody asks to write any more")
                .isEqualTo(PairState.SYNCED);
        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .containsExactly(fixture.counterpartOf("EXT-8"));
    }

    @Test
    @DisplayName("APL-10.1/10.2: a field travels while the pair waits on a link, and the link does not")
    void aFieldEditedWhileThePairWaitsOnALinkIsStillCarried() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8", "EXT-LATER");
        fixture.pollTick("EXT-1");
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DEFERRED);

        fixture.retitle("EXT-1", "edited while it waits");
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownField("EXT-1", "name"))
                .as("frozen whole, a deferred pair loses every edit made while it waits: the"
                        + " snapshot never moved for them, but the watermark went past the record")
                .isEqualTo("edited while it waits");
        assertThat(fixture.ownLinks("EXT-1", "blocks")).isEmpty();
    }

    @Test
    @DisplayName("APL-11.1: a link change the receiving side will not take is left outstanding")
    void aLinkChangeWithNoCarryingDirectionIsLeftOutstandingRatherThanCarried() {
        // Both sides are polled and only one of them writes the field, so a
        // change arising on the other has nowhere to go (D142).
        Fixture fixture = loadedUnder(READ_ONLY_PARENT_ON_A, "EXT-1", "EXT-8");
        fixture.reparent("EXT-1", "EXT-8");

        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId")).isNull();
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent"))
                .as("the baseline is one per pair, so advanced by the side that moved it would make"
                        + " the other side read as changed on the next tick — and that direction"
                        + " does have a write")
                .isEmpty();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(raised)
                .as("an incident is about a record, and the threshold would stop the flow over a"
                        + " defect of the document that costs writes rather than correctness")
                .isEmpty();
    }

    @Test
    @DisplayName("APL-11.1: an edit nothing carries is not carried back the other way either")
    void aLinkChangeWithNoCarryingDirectionIsNotRevertedOnTheNextTick() {
        // The half of D142 that had to be corrected. With the baseline advanced
        // "by what was read", the very next poll of the *other* side finds that
        // side standing apart from it — and that direction is the one with a
        // `write`, so the stale set is carried back over the edit and the edit
        // is gone, with nothing anywhere to report it.
        Fixture fixture = loadedUnder(READ_ONLY_PARENT_ON_A, "EXT-1", "EXT-8");
        fixture.reparent("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");

        fixture.pollTickFrom(SideLabel.A, fixture.counterpartOf("EXT-1"));

        assertThat(fixture.externalLink("EXT-1", "parentId"))
                .as("the edit stays where it was made: not carried is not the same as reverted")
                .isEqualTo(fixture.id("EXT-8"));
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("D106/CD-7: a divergence over links alone, every direction suppressed, is held")
    void aLinkDivergenceEveryDirectionIsSuppressedForLeavesThePairSynced() {
        // The plan holds values and nothing else, so a record whose only change
        // is a link had no direction evaluated at all: the rules were not
        // consulted, and the pair went to NEEDS_ATTENTION over a divergence
        // every direction of it is suppressed for — exactly what CD-7 excludes.
        Fixture fixture = loadedUnder(FROZEN_RECORDS_ARE_SKIPPED, "EXT-1", "EXT-8", "EXT-9");
        fixture.reparent("EXT-1", "EXT-8");
        fixture.reparentOwn("EXT-1", "EXT-9");
        fixture.freeze("EXT-1");

        fixture.pollTick("EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("what an operator would be shown is a choice between two values neither of"
                        + " which this flow may write anywhere")
                .isEqualTo(PairState.SYNCED);
        assertThat(raised).extracting(incident -> incident.detail().classifier())
                .doesNotContain(IncidentClassifier.BOTH_SIDES_DIVERGED);
    }

    @Test
    @DisplayName("D106: a rule that suppresses the direction suppresses the carrier row with it")
    void aLinkChangeIsNotCarriedInADirectionARuleForbids() {
        Fixture fixture = loadedUnder(FROZEN_RECORDS_ARE_SKIPPED_INBOUND, "EXT-1", "EXT-8");
        fixture.freeze("EXT-1");
        fixture.reparent("EXT-1", "EXT-8");

        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId"))
                .as("the row is the operation, and the pass that writes it reads carrier rows"
                        + " rather than skip rules — written, it would be executed")
                .isNull();
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent"))
                .as("nothing advances either, so the change travels on the first tick the rule"
                        + " stops matching")
                .isEmpty();
    }

    @Test
    @DisplayName("D14: a counterpart that is gone is not a side holding no links")
    void aPairWhoseCounterpartIsGoneIsNotStrippedOfItsLinks() {
        Fixture fixture = loaded("EXT-1", "EXT-8");
        fixture.reparent("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent")).isNotEmpty();

        fixture.deleteTheCounterpartOf("EXT-1");
        // Something the surviving side did say, or the tick stops at its own
        // early exit and never reads the counterpart at all.
        fixture.retitle("EXT-1", "edited after its counterpart went");
        fixture.pollTick("EXT-1");

        assertThat(fixture.externalLink("EXT-1", "parentId"))
                .as("read as an empty set, the absent side offers every link the surviving one"
                        + " holds to be stripped — from the side that still has the record")
                .isEqualTo(fixture.id("EXT-8"));
        assertThat(fixture.owedLinkRowsOf("EXT-1"))
                .as("nor is a carrier row written asking for the clearing: the pass reads rows and"
                        + " not the reason one was made, so the link would go the moment an"
                        + " operator returned the pair to SYNCED")
                .isEmpty();
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent"))
                .as("and the baseline is not moved by a side that said nothing at all")
                .containsExactly(fixture.pairOf("EXT-8").id());
        // The record's *title* does produce a divergence here, and correctly:
        // absence is a value of the comparison of values (D14, D15), so a record
        // edited on one side and deleted on the other is presented like any
        // other. This test is about what the links did, which is nothing.
    }

    @Test
    @DisplayName("D14/CANON-10.1: a pair with no baseline and no counterpart is not a divergence")
    void aPairFromBeforeTheBaselineWhoseCounterpartIsGoneIsNotPresented() {
        // The upgrade shape, not a corner of one: every pair that existed before
        // V29 carries no baseline, so the first tick after the upgrade aligns it
        // — and a pair whose counterpart is gone would be aligned by comparing
        // what the surviving side holds against nothing at all.
        Fixture fixture = loaded("EXT-1", "EXT-8");
        fixture.reparent("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");
        fixture.forgetTheBaselineOf("EXT-1");
        fixture.deleteTheCounterpartOf("EXT-1");

        fixture.pollTick("EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("a pack of pairs whose counterpart is gone would go to NEEDS_ATTENTION on the"
                        + " first cycle after the upgrade, and with a threshold declared (OPS-11)"
                        + " stop the flow")
                .isEqualTo(PairState.SYNCED);
        assertThat(raised).extracting(incident -> incident.detail().classifier())
                .doesNotContain(IncidentClassifier.BOTH_SIDES_DIVERGED);
    }

    @Test
    @DisplayName("LINK-26/D30: a wait the backfill recorded survives another field's link change")
    void aWaitRecordedForAnotherFieldIsNotWithdrawnByAnUnrelatedLinkChange() {
        // A `pending_operation` key names a side and an identifier and nothing
        // else (D-U4), so a wait recorded by the load's own row cannot be told
        // from one this tick recorded. Withdrawn against this verdict alone, it
        // went with every link change to any other field — the pair resumed,
        // recorded the same wait afresh, and the deferred-work TTL, which counts
        // from the oldest open wait, started over.
        Fixture fixture = loaded("EXT-8");
        // Deferred by the backfill, on a target that has no pair anywhere: the
        // wait and the open row it belongs to are the load's, not a tick's.
        fixture.arriveLinkingTo("EXT-1", "EXT-NEVER");
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DEFERRED);
        // The tick that aligns the baseline carries nothing, so nothing is
        // withdrawn by it either (CANON-9).
        fixture.pollTick("EXT-1");

        // And now a change to another field entirely.
        fixture.reparent("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");

        assertThat(fixture.waitsOf("EXT-1"))
                .as("the wait's subject has not appeared and nobody stopped asking for it")
                .isNotEmpty();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DEFERRED);
    }

    @Test
    @DisplayName("APL-6.5: a receiving side that will not read back leaves the row open, not closed")
    void aWriteTheReceivingSideWillNotConfirmDoesNotCloseTheRowThatOwedIt() {
        // The baseline may not move on a `get` that answers nothing straight
        // after an accepted write — a replica catching up, or a refusal misread
        // as absence (CONN-21). What must not happen with it is the row being
        // closed all the same: the pass would count the entity attached and
        // spend a slot of its budget, while the unchanged baseline has the very
        // next comparison find the same change, write a fresh carrier row and
        // send the identical update again — for as long as that side keeps
        // answering nothing.
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build();
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(FLOW_DOCUMENT), 0);
        ForgetfulOnRead forgetful = new ForgetfulOnRead(own);
        Fixture fixture = new Fixture(flowId, own, external, forgetful);
        for (String label : List.of("EXT-1", "EXT-8")) {
            external.seed(fixture.id(label), NOON, payload(fixture.id(label)));
        }
        for (String label : List.of("EXT-1", "EXT-8")) {
            fixture.load(fixture.id(label));
        }
        fixture.attachWhatTheLoadOwes();
        raised.clear();

        fixture.reparent("EXT-1", "EXT-8");
        fixture.detect(SideLabel.B, fixture.id("EXT-1"));
        forgetful.stopAnswering();

        assertThat(fixture.carryOwedLinks())
                .as("nothing was settled, so nothing was attached")
                .isZero();
        assertThat(fixture.owedLinkRowsOf("EXT-1"))
                .as("the row stays open and the next pass retries it — one repeat is the price of"
                        + " a side that will not read back, two is a defect")
                .hasSize(1);
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent")).isEmpty();
    }

    @Test
    @DisplayName("APL-13.7: связь, заведённая к переносу до выключения опроса, по закрытому направлению не едет")
    void aLinkOwedBeforeTheSourceStoppedBeingPolledWaitsForTheDirectionToOpen() {
        Fixture fixture = loaded("EXT-1", "EXT-8");
        fixture.reparentOwn("EXT-1", "EXT-8");
        fixture.detect(SideLabel.A, fixture.counterpartOf("EXT-1"));
        assertThat(fixture.owedLinkRowsOf("EXT-1"))
                .as("предпосылка: изменение связи на своей стороне заведено к переносу и не записано")
                .hasSize(1);
        long version = configs.versionOf(dsl(), fixture.flowId).orElseThrow();
        configs.save(dsl(), fixture.flowId, read(FLOW_DOCUMENT
                .replace("\"own\": true}", "\"own\": true, \"polled\": false}")), version);

        assertThat(fixture.carryOwedLinks()).isZero();
        assertThat(fixture.externalLink("EXT-1", "parentId"))
                .as("направление из стороны закрыто, и связь, заведённая до этого, не уезжает по нему"
                        + " (D139): APL-13.5 запрещает заводить такую строку, и уже заведённая"
                        + " ждёт так же")
                .isNull();
        assertThat(fixture.owedLinkRowsOf("EXT-1"))
                .as("строка остаётся открытой, а не закрывается")
                .hasSize(1);

        configs.save(dsl(), fixture.flowId, read(FLOW_DOCUMENT), version + 1);

        assertThat(fixture.carryOwedLinks()).isEqualTo(1);
        assertThat(fixture.externalLink("EXT-1", "parentId"))
                .as("когда признак вернули, она уехала")
                .isEqualTo(fixture.id("EXT-8"));
    }

    @Test
    @DisplayName("CANON-10.1/LINK-20.4: a pair from before the baseline existed loses nothing")
    void aPairWhoseLinksWereNeverWrittenIsAlignedRatherThanStripped() {
        Fixture fixture = loaded("EXT-1", "EXT-8");
        fixture.reparent("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");
        assertThat(fixture.ownLink("EXT-1", "parentId")).isEqualTo(fixture.counterpartOf("EXT-8"));

        // Exactly what the migration leaves behind on every pair that already
        // existed: links agreed on both sides, and no baseline recording it.
        fixture.forgetTheBaselineOf("EXT-1");
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId"))
                .as("read as 'this record has no links', the first tick would strip on the other"
                        + " side everything the load's link phase wrote — across the whole volume")
                .isEqualTo(fixture.counterpartOf("EXT-8"));
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent"))
                .as("the sides agreed, so the baseline is written down and nothing is carried"
                        + " (CANON-9)")
                .containsExactly(fixture.pairOf("EXT-8").id());
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("LINK-20.4: with no baseline and the two sides disagreeing, nothing is written")
    void aPairWithNoBaselineWhoseSidesDisagreeIsPresentedRatherThanGuessedAt() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.reparent("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");
        fixture.forgetTheBaselineOf("EXT-1");
        // The own side is edited to name a different parent, so neither reading
        // can be called the pair's own.
        fixture.reparentOwn("EXT-1", "EXT-9");

        fixture.pollTick("EXT-1");

        assertThat(fixture.snapshotOf("EXT-1").links().written())
                .as("writing either side's answer as the baseline would produce, on the other"
                        + " side's own tick, a divergence the platform made itself")
                .isFalse();
        assertThat(raised).extracting(incident -> incident.detail().classifier())
                .contains(IncidentClassifier.BOTH_SIDES_DIVERGED);
    }

    @Test
    @DisplayName("SFERA-15: a mirrored link the source system writes itself is not a conflict")
    void bothSidesArrivingAtTheSameTargetIsConvergenceAndNotDivergence() {
        // «Сфера» answers a link write by writing the inverse link onto the
        // other entity, which the next poll reads as that entity having changed.
        // In pair identifiers the link it wrote and the link the other system
        // holds are the same value, so the two sides have converged.
        Fixture fixture = loaded("EXT-1", "EXT-8");
        fixture.reparent("EXT-1", "EXT-8");
        fixture.reparentOwn("EXT-1", "EXT-8");

        fixture.pollTick("EXT-1");

        assertThat(raised).extracting(incident -> incident.detail().classifier())
                .doesNotContain(IncidentClassifier.BOTH_SIDES_DIVERGED);
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent"))
                .as("only the baseline was behind, and it catches up without a write")
                .containsExactly(fixture.pairOf("EXT-8").id());
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("LINK-20.5/D151: an edit on the receiving side between comparison and write is not swallowed")
    void anEditMadeOnTheReceivingSideWhileTheWriteWasOwedTravelsBackRatherThanBeingRemoved() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8");
        fixture.detect(SideLabel.B, fixture.id("EXT-1"));
        // A person on the own side adds a link after the tick compared and
        // before the pass wrote: the receiving side's set now holds something
        // this transfer did not bring.
        fixture.blocksOwn("EXT-1", "EXT-9");

        fixture.carryOwedLinks();

        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("blocks"))
                .as("the baseline moves by what the transfer carried, confirmed by the read-back,"
                        + " and not by the whole set read back (D151)")
                .containsExactly(fixture.pairOf("EXT-8").id());
        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .containsExactlyInAnyOrder(fixture.counterpartOf("EXT-8"), fixture.counterpartOf("EXT-9"));

        fixture.pollTickFrom(SideLabel.A, fixture.counterpartOf("EXT-1"));
        fixture.pollTick("EXT-1");

        assertThat(fixture.externalLinks("EXT-1", "blocks"))
                .as("the next tick carries the own side's addition across rather than reading the"
                        + " external side as having removed it")
                .containsExactlyInAnyOrder(fixture.id("EXT-8"), fixture.id("EXT-9"));
        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .containsExactlyInAnyOrder(fixture.counterpartOf("EXT-8"), fixture.counterpartOf("EXT-9"));
    }

    @Test
    @DisplayName("LINK-15.1/LINK-16.1: independent additions on both sides end on both, with nothing raised")
    void independentAdditionsOnBothSidesAreMergedElementwise() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8");
        fixture.blocksOwn("EXT-1", "EXT-9");

        fixture.pollTick("EXT-1");
        fixture.pollTick("EXT-1");

        assertThat(fixture.externalLinks("EXT-1", "blocks"))
                .containsExactlyInAnyOrder(fixture.id("EXT-8"), fixture.id("EXT-9"));
        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .containsExactlyInAnyOrder(fixture.counterpartOf("EXT-8"), fixture.counterpartOf("EXT-9"));
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("blocks"))
                .containsExactlyInAnyOrder(fixture.pairOf("EXT-8").id(), fixture.pairOf("EXT-9").id());
        assertThat(raised).as("both sides were right; nothing is a conflict (D107)").isEmpty();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("LINK-15.2: one side removed X and the other added Z — X does not come back")
    void aRemovalOnOneSideSurvivesAnAdditionOnTheOther() {
        Fixture fixture = loaded("EXT-1", "EXT-7", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-7", "EXT-8");
        fixture.pollTick("EXT-1");
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("blocks")).hasSize(2);

        fixture.blocks("EXT-1", "EXT-8");
        fixture.blocksOwn("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");
        fixture.pollTick("EXT-1");

        assertThat(fixture.externalLinks("EXT-1", "blocks"))
                .containsExactlyInAnyOrder(fixture.id("EXT-8"), fixture.id("EXT-9"));
        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .as("a union of additions would have brought EXT-7 back here")
                .containsExactlyInAnyOrder(fixture.counterpartOf("EXT-8"), fixture.counterpartOf("EXT-9"));
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("LINK-15.3: a target both sides added joins the baseline and is not written again")
    void aTargetBothSidesAddedIsNotCarriedAndOnlyTheRestTravels() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8", "EXT-9");
        fixture.blocksOwn("EXT-1", "EXT-8");
        int patchesSoFar = fixture.own.patchesReceived().size();

        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .containsExactlyInAnyOrder(fixture.counterpartOf("EXT-8"), fixture.counterpartOf("EXT-9"));
        assertThat(fixture.own.patchesReceived().subList(patchesSoFar, fixture.own.patchesReceived().size()))
                .as("only EXT-9 travelled — a repeat of EXT-8 is what «Сфера» refuses with the whole"
                        + " patch (SFERA-22)")
                .singleElement()
                .satisfies(patch -> assertThat(patch.changes()).singleElement()
                        .isInstanceOfSatisfying(
                                org.tasksyncronizer.core.connector.CanonFieldChange.LinkSetChange.class,
                                change -> {
                                    assertThat(change.added()).hasSize(1);
                                    assertThat(change.removed()).isEmpty();
                                }));
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("LINK-15.4: with the own side unpolled, the external delta travels and the own one waits")
    void withTheOwnSideUnpolledTheExternalDeltaTravelsAndThePairStaysSynced() {
        Fixture fixture = loadedUnder(OWN_SIDE_UNPOLLED, "EXT-1", "EXT-7", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-7");
        fixture.pollTick("EXT-1");

        fixture.blocks("EXT-1", "EXT-7", "EXT-8");
        fixture.blocksOwn("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .containsExactlyInAnyOrder(fixture.counterpartOf("EXT-7"), fixture.counterpartOf("EXT-8"),
                        fixture.counterpartOf("EXT-9"));
        assertThat(fixture.externalLinks("EXT-1", "blocks"))
                .as("the own side's delta stays outstanding, as any change of a closed side does"
                        + " (APL-13.5)")
                .containsExactlyInAnyOrder(fixture.id("EXT-7"), fixture.id("EXT-8"));
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("LINK-20.6: a many-link with no baseline and different sets is presented as NoLinkBaseline")
    void aSetWithNoBaselineWhoseSidesDifferIsPresentedUnderNoLinkBaseline() {
        Fixture fixture = loaded("EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");
        fixture.forgetTheBaselineOf("EXT-1");
        fixture.blocksOwnExactly("EXT-1", "EXT-9");

        fixture.pollTick("EXT-1");

        assertThat(fixture.snapshotOf("EXT-1").links().written()).isFalse();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised)
                .filteredOn(incident -> incident.detail().classifier()
                        == IncidentClassifier.BOTH_SIDES_DIVERGED)
                .singleElement()
                .satisfies(incident -> assertThat(incident.detail().fields())
                        .containsEntry("canonField", "blocks")
                        .containsEntry("errorType", "NoLinkBaseline"));
    }

    @Test
    @DisplayName("DEC-2: a side taken on a link with no baseline — that side's set stands whole, journalled apart")
    void aSideTakenOnALinkWithNoBaselineStandsWhole() {
        ResolutionRepository resolutions = new ResolutionRepository();
        DiscardedValueRepository journal = new DiscardedValueRepository(clock);
        Fixture fixture = loadedUnder(FLOW_DOCUMENT, true,
                new org.tasksyncronizer.core.conflictdecisions.StoredOperatorDecisions(resolutions, journal, clock),
                "EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8");
        fixture.pollTick("EXT-1");
        fixture.forgetTheBaselineOf("EXT-1");
        fixture.blocksOwnExactly("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        // What an operator does: the incident on the console, the comparison
        // block's hashes, the decision accepted and taken by the tick.
        SyncIncidentRepository incidents = new SyncIncidentRepository();
        incidents.raise(dsl(), raised.stream()
                .filter(incident -> incident.classifier() == IncidentClassifier.BOTH_SIDES_DIVERGED)
                .findFirst().orElseThrow(), NOON);
        UUID incidentId = incidents.open(dsl(), fixture.flowId).get(0).id();
        PairComparison.Row shown = new PairComparisons(dsl(), new LinkResolver(pairs),
                ComparisonRegistries.empty(), CrossFlowValueSource.noSubscriptions())
                .of(pairId, Map.of(
                        SideLabel.A, fixture.own.get(fixture.counterpartOf("EXT-1")).orElseThrow(),
                        SideLabel.B, fixture.external.get(fixture.id("EXT-1")).orElseThrow()), Map.of())
                .fields().stream().filter(row -> row.canonField().equals("blocks")).findFirst().orElseThrow();
        UUID decision = resolutions.accept(dsl(), Resolution.takeSide(incidentId, pairId, fixture.flowId,
                "operator", "blocks", SideLabel.A,
                new Resolution.ShownField(shown.snapshotHash(), shown.hashA(), shown.hashB()),
                "the own team's set is the real one"), NOON);
        resolutions.markApplied(dsl(), decision, NOON);
        lifecycle.retry(dsl(), pairId);
        fixture.pollTick("EXT-1");

        assertThat(fixture.externalLinks("EXT-1", "blocks"))
                .as("A's set is written whole over B's, not merged elementwise")
                .containsExactly(fixture.id("EXT-9"));
        assertThat(fixture.snapshotOf("EXT-1").links().written())
                .as("the baseline is established for every link field at once (CANON-10)")
                .isTrue();
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome())
                .isEqualTo(org.tasksyncronizer.core.operatorconsole.DecisionOutcome.APPLIED);
        assertThat(org.tasksyncronizer.core.conflictresolution.DiscardedValueRows.of(dsl(), pairId))
                .singleElement().satisfies(row -> {
                    assertThat(row.kind()).isEqualTo(DiscardedValue.Kind.OPERATOR_CHOICE);
                    assertThat(row.canonField()).isEqualTo("blocks");
                    assertThat(row.confirmed()).as("confirmed by the pass that wrote the set").isTrue();
                });
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("DEC-2.3: sides taken in opposite directions — the second waits for its own carry, owed a re-read")
    void sidesTakenInOppositeDirectionsAreEachAppliedOnlyOnceCarried() {
        ResolutionRepository resolutions = new ResolutionRepository();
        DiscardedValueRepository journal = new DiscardedValueRepository(clock);
        Fixture fixture = loadedUnder(FLOW_DOCUMENT, true,
                new org.tasksyncronizer.core.conflictdecisions.StoredOperatorDecisions(resolutions, journal, clock),
                "EXT-1", "EXT-7", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8");
        fixture.reparent("EXT-1", "EXT-7");
        fixture.pollTick("EXT-1");
        fixture.forgetTheBaselineOf("EXT-1");
        fixture.blocksOwnExactly("EXT-1", "EXT-9");
        fixture.reparentOwn("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        SyncIncidentRepository incidents = new SyncIncidentRepository();
        raised.stream()
                .filter(incident -> incident.classifier() == IncidentClassifier.BOTH_SIDES_DIVERGED)
                .forEach(incident -> incidents.raise(dsl(), incident, NOON));
        Map<String, PairComparison.Row> shown = new LinkedHashMap<>();
        new PairComparisons(dsl(), new LinkResolver(pairs),
                ComparisonRegistries.empty(), CrossFlowValueSource.noSubscriptions())
                .of(pairId, Map.of(
                        SideLabel.A, fixture.own.get(fixture.counterpartOf("EXT-1")).orElseThrow(),
                        SideLabel.B, fixture.external.get(fixture.id("EXT-1")).orElseThrow()), Map.of())
                .fields().forEach(row -> shown.put(row.canonField(), row));
        Map<String, UUID> decided = new LinkedHashMap<>();
        Map<String, SideLabel> sides = Map.of("blocks", SideLabel.A, "parent", SideLabel.B);
        sides.forEach((field, side) -> {
            UUID incidentId = incidents.open(dsl(), fixture.flowId).stream()
                    .filter(incident -> field.equals(incident.detail().fields().get("canonField")))
                    .findFirst().orElseThrow().id();
            PairComparison.Row row = shown.get(field);
            UUID decision = resolutions.accept(dsl(), Resolution.takeSide(incidentId, pairId, fixture.flowId,
                    "operator", field, side,
                    new Resolution.ShownField(row.snapshotHash(), row.hashA(), row.hashB()),
                    "each team owns one of the two"), NOON);
            resolutions.markApplied(dsl(), decision, NOON);
            decided.put(field, decision);
        });
        lifecycle.retry(dsl(), pairId);

        fixture.pollTick("EXT-1");

        assertThat(fixture.externalLinks("EXT-1", "blocks")).containsExactly(fixture.id("EXT-9"));
        assertThat(resolutions.find(dsl(), decided.get("blocks")).orElseThrow().outcome())
                .isEqualTo(org.tasksyncronizer.core.operatorconsole.DecisionOutcome.APPLIED);
        assertThat(resolutions.find(dsl(), decided.get("parent")).orElseThrow().outcome())
                .as("one carrier row has one source: B's set has not been sent, so it is not carried out")
                .isNull();
        assertThat(pairs.allOwedRereads(dsl(), fixture.flowId))
                .as("and nothing else would ever deliver the record again (D150)")
                .filteredOn(debt -> debt.pair().id().equals(pairId))
                .extracting(org.tasksyncronizer.core.pair.OwedReread::side)
                .contains(SideLabel.B);

        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId")).isEqualTo(fixture.counterpartOf("EXT-7"));
        assertThat(resolutions.find(dsl(), decided.get("parent")).orElseThrow().outcome())
                .isEqualTo(org.tasksyncronizer.core.operatorconsole.DecisionOutcome.APPLIED);
        assertThat(org.tasksyncronizer.core.conflictresolution.DiscardedValueRows.of(dsl(), pairId))
                .hasSize(2)
                .allSatisfy(row -> assertThat(row.confirmed()).isTrue());
    }

    @Test
    @DisplayName("LINK-14.1/CR-17.2: both sides re-parented — master's parent is written, the slave's journalled")
    void aSingleLinkBothSidesMovedIsSettledByMasterAndTheLosingSetJournalled() {
        Fixture fixture = loadedWithMaster(EXTERNAL_IS_MASTER, "EXT-1", "EXT-7", "EXT-8", "EXT-9");
        fixture.reparent("EXT-1", "EXT-7");
        fixture.pollTick("EXT-1");

        fixture.reparent("EXT-1", "EXT-8");
        fixture.reparentOwn("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId")).isEqualTo(fixture.counterpartOf("EXT-8"));
        assertThat(fixture.snapshotOf("EXT-1").links().targetsOf("parent"))
                .containsExactly(fixture.pairOf("EXT-8").id());
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).singleElement()
                .satisfies(row -> {
                    assertThat(row.canonField()).isEqualTo("parent");
                    assertThat(row.value())
                            .as("the slave's set, as pairs — its canonical value (CANON-10)")
                            .isEqualTo(MAPPER.createArrayNode()
                                    .add(fixture.pairOf("EXT-9").id().toString()));
                    assertThat(row.confirmed())
                            .as("confirmed by the pass that wrote master's parent and read it back")
                            .isTrue();
                });
        assertThat(raised).isEmpty();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("LINK-14.2: master cleared the parent, the slave re-parented — the link is taken off the slave")
    void aClearedLinkOnMastersSideWinsByRemovalRatherThanBeingAnAbsence() {
        Fixture fixture = loadedWithMaster(EXTERNAL_IS_MASTER, "EXT-1", "EXT-7", "EXT-9");
        fixture.reparent("EXT-1", "EXT-7");
        fixture.pollTick("EXT-1");

        fixture.reparent("EXT-1", null);
        fixture.reparentOwn("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId"))
                .as("clearing a link is a removal the platform writes, not a field disappearing")
                .isNull();
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).singleElement()
                .satisfies(row -> assertThat(row.value()).isEqualTo(MAPPER.createArrayNode()
                        .add(fixture.pairOf("EXT-9").id().toString())));
        assertThat(raised).as("not MasterWinsByAbsence (CR-16 does not reach a link)").isEmpty();
    }

    @Test
    @DisplayName("LINK-14.3: master's parent has no pair yet — nothing decided, the pair waits, then decides")
    void masterWhoseTargetHasNoPairDecidesNothingUntilItHasOne() {
        Fixture fixture = loadedWithMaster(EXTERNAL_IS_MASTER, "EXT-1", "EXT-7", "EXT-9");
        fixture.reparent("EXT-1", "EXT-7");
        fixture.pollTick("EXT-1");

        fixture.reparent("EXT-1", "EXT-LATER");
        fixture.reparentOwn("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");

        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id()))
                .as("a row is written only where the write will be attempted (CR-8)")
                .isEmpty();
        assertThat(fixture.ownLink("EXT-1", "parentId")).isEqualTo(fixture.counterpartOf("EXT-9"));
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DEFERRED);
        assertThat(raised).isEmpty();
        assertThat(pairs.rereadOwed(dsl(), fixture.pairOf("EXT-1").id(), SideLabel.B))
                .as("the record is behind the watermark, so the tick that can decide has to read it"
                        + " again rather than wait for it to be edited")
                .isPresent();

        fixture.arrive("EXT-LATER");
        lifecycle.resumeReadyPairs(dsl(), fixture.flowId);
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLink("EXT-1", "parentId"))
                .as("the resumed tick compares the field afresh and decides")
                .isEqualTo(fixture.counterpartOf("EXT-LATER"));
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).singleElement()
                .satisfies(row -> assertThat(row.confirmed()).isTrue());
    }

    @Test
    @DisplayName("LINK-14.3/APL-10.3: a pair this tick defers on master's target is presented, not moved,"
            + " when another field of the record stays contested")
    void aPairDeferredOnMastersTargetInTheSameTickIsPresentedRatherThanMoved() {
        Fixture fixture = loadedWithMaster(EXTERNAL_IS_MASTER, "EXT-1", "EXT-7", "EXT-9");
        fixture.reparent("EXT-1", "EXT-7");
        fixture.pollTick("EXT-1");

        fixture.reparent("EXT-1", "EXT-LATER");
        fixture.clearTitle("EXT-1");
        fixture.reparentOwn("EXT-1", "EXT-9");
        fixture.retitleOwn("EXT-1", "edited on the slave");

        assertThatCode(() -> fixture.pollTick("EXT-1"))
                .as("the pair left SYNCED in this unit of work, so NEEDS_ATTENTION is no longer a"
                        + " transition it can take; attempted, the whole tick rolls back on every"
                        + " delivery the owed re-read makes")
                .doesNotThrowAnyException();

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DEFERRED);
        assertThat(fixture.waitsOf("EXT-1")).hasSize(1);
        assertThat(raised)
                .filteredOn(incident -> incident.detail().classifier()
                        == IncidentClassifier.BOTH_SIDES_DIVERGED)
                .singleElement()
                .satisfies(incident -> assertThat(incident.detail().fields())
                        .containsEntry("canonField", "title")
                        .containsEntry("errorType", "MasterWinsByAbsence"));
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id()))
                .as("nothing was decided, so nothing is journalled (CR-8)")
                .isEmpty();
    }

    @Test
    @DisplayName("LINK-17.1: a strict set both sides moved is settled whole by master")
    void aStrictSetIsSettledWholeByMaster() {
        Fixture fixture = loadedWithMaster(EXTERNAL_IS_MASTER_OVER_A_STRICT_SET,
                "EXT-1", "EXT-7", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-7");
        fixture.pollTick("EXT-1");

        fixture.blocks("EXT-1", "EXT-7", "EXT-8");
        fixture.blocksOwn("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .as("no elementwise merge: master's whole set replaces the slave's")
                .containsExactlyInAnyOrder(fixture.counterpartOf("EXT-7"), fixture.counterpartOf("EXT-8"));
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).singleElement()
                .satisfies(row -> assertThat(row.canonField()).isEqualTo("blocks"));
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("CR-17.1/LINK-16.1: with master declared, an elementwise merge journals nothing")
    void anElementwiseMergeIsNotAMasterResolution() {
        Fixture fixture = loadedWithMaster(EXTERNAL_IS_MASTER, "EXT-1", "EXT-8", "EXT-9");
        fixture.blocks("EXT-1", "EXT-8");
        fixture.blocksOwn("EXT-1", "EXT-9");

        fixture.pollTick("EXT-1");
        fixture.pollTick("EXT-1");

        assertThat(fixture.ownLinks("EXT-1", "blocks"))
                .containsExactlyInAnyOrder(fixture.counterpartOf("EXT-8"), fixture.counterpartOf("EXT-9"));
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).isEmpty();
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("LINK-14.4: a single link both sides moved, with no master — NoMasterDeclared")
    void aSingleLinkWithNoMasterIsPresentedAsNoMasterDeclared() {
        Fixture fixture = loaded("EXT-1", "EXT-7", "EXT-8", "EXT-9");
        fixture.reparent("EXT-1", "EXT-7");
        fixture.pollTick("EXT-1");

        fixture.reparent("EXT-1", "EXT-8");
        fixture.reparentOwn("EXT-1", "EXT-9");
        fixture.pollTick("EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement()
                .satisfies(incident -> assertThat(incident.detail().fields())
                        .containsEntry("canonField", "parent")
                        .containsEntry("errorType", "NoMasterDeclared"));
    }

    /** Everything one of these tests runs against, wired as the tick wires it. */
    private final class Fixture {

        private final InMemoryConnector own;
        private final InMemoryConnector external;
        private final Connectors connectors;
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;
        private final LinkAttachmentPhase pass;
        private final UUID flowId;
        /**
         * This test's own corner of the identifier space.
         *
         * <p>Every test in this class shares one Postgres, and one of the
         * questions under test — "is this target paired by another flow of the
         * deployment" (LINK-23) — is asked across flows by identifier. Plain
         * names would have a record loaded by one test answer that question for
         * the next, so a test would pass or fail by the order it ran in.
         */
        private final String namespace;

        Fixture(UUID flowId, InMemoryConnector own, InMemoryConnector external) {
            this(flowId, own, external, own);
        }

        Fixture(UUID flowId, InMemoryConnector own, InMemoryConnector external,
                Connector ownAsTheFlowSeesIt) {
            this(flowId, own, external, ownAsTheFlowSeesIt, MasterRule.none(),
                    LinkWriteConfirmations.none());
        }

        Fixture(UUID flowId, InMemoryConnector own, InMemoryConnector external,
                Connector ownAsTheFlowSeesIt, MasterRule master, LinkWriteConfirmations confirmations) {
            this(flowId, own, external, ownAsTheFlowSeesIt, master, confirmations, OperatorDecisions.none());
        }

        Fixture(UUID flowId, InMemoryConnector own, InMemoryConnector external,
                Connector ownAsTheFlowSeesIt, MasterRule master, LinkWriteConfirmations confirmations,
                OperatorDecisions decisions) {
            this.flowId = flowId;
            this.namespace = flowId.toString().substring(0, 8) + "-";
            this.own = own;
            this.external = external;
            this.connectors = Connectors.of(
                    Map.of("own-system", ownAsTheFlowSeesIt, "jira", external));
            LinkAttachmentRepository attachments = new LinkAttachmentRepository();
            this.sink = new LoadMatcher(configs, lifecycle, pairs,
                    new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                            EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                            new RevisionReplayProgressRepository(),
                            (ctx, incident) -> raised.add(incident)),
                    (ctx, incident) -> raised.add(incident),
                    new LinkBookkeeping(attachments, operations, clock));
            this.applier = new DetectedChangeApplier(connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(),
                    (ctx, incident) -> raised.add(incident),
                    attachments, new LinkResolver(pairs), operations, DeletionTransfer.none(),
                    org.tasksyncronizer.core.attachments.AttachmentIntake.none(), master,
                    Restoration.none(), decisions, clock);
            this.pass = new LinkAttachmentPhase(configs, connectors, attachments,
                    new LinkResolver(pairs), lifecycle,
                    (ctx, incident) -> raised.add(incident), UserIdentityResolvers.empty(),
                    EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(), clock,
                    org.tasksyncronizer.core.initialload.LoadMetrics.none(), confirmations);
        }

        /** One poll tick over one record of the external side: detect, then carry. */
        void pollTick(String label) {
            pollTickFrom(SideLabel.B, id(label));
        }

        void pollTickFrom(SideLabel side, String id) {
            detect(side, id);
            carryOwedLinks();
        }

        /** The detecting half of a tick, on its own. */
        void detect(SideLabel side, String id) {
            Connector source = side == SideLabel.A ? own : external;
            applier.apply(new LoadedRecord(flowId, TASK, side, source.get(id).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        /** The pass that writes what the detecting half recorded (LINK-25). */
        int carryOwedLinks() {
            return pass.attach(
                    flowId, TASK, LinkOrigin.APPLICATION, 100, NOON.plusSeconds(600), dsl());
        }

        /** This test's own identifier for a record it names by a short label. */
        String id(String label) {
            return namespace + label;
        }

        /** The same, for a record whose links name targets the load has not seen. */
        void arriveLinkingTo(String label, String... blocked) {
            String externalId = id(label);
            ObjectNode payload = ((ObjectNode) payload(externalId)).deepCopy();
            payload.putArray("blocks").addAll(List.of(blocked).stream()
                    .map(this::id).map(MAPPER::valueToTree).map(JsonNode.class::cast).toList());
            external.seed(externalId, NOON, payload);
            load(externalId);
            pass.attach(flowId, TASK, LinkOrigin.LOAD, 100, NOON.plusSeconds(600), dsl());
            raised.clear();
        }

        /** A record that turns up in the source later, as a backfill's do. */
        void arrive(String label) {
            String externalId = id(label);
            external.seed(externalId, NOON.plusSeconds(600), payload(externalId));
            load(externalId);
            pass.attach(flowId, TASK, LinkOrigin.LOAD, 100, NOON.plusSeconds(600), dsl());
        }

        /** The own system edited directly, as a person there would. */
        void reparentOwn(String label, String parent) {
            String ownId = counterpartOf(label);
            ObjectNode payload = ((ObjectNode) own.get(ownId).orElseThrow()
                    .nativePayload()).deepCopy();
            payload.put("parentId", counterpartOf(parent));
            own.seed(ownId, NOON.plusSeconds(600), payload);
        }

        /** Adds targets to the own record's many-link set, as a person there would. */
        void blocksOwn(String label, String... targets) {
            String ownId = counterpartOf(label);
            ObjectNode payload = ((ObjectNode) own.get(ownId).orElseThrow()
                    .nativePayload()).deepCopy();
            com.fasterxml.jackson.databind.node.ArrayNode blocks = payload.get("blocks")
                    instanceof com.fasterxml.jackson.databind.node.ArrayNode array
                    ? array : payload.putArray("blocks");
            for (String target : targets) {
                blocks.add(counterpartOf(target));
            }
            own.seed(ownId, NOON.plusSeconds(600), payload);
        }

        /** Sets the own record's many-link set outright. */
        void blocksOwnExactly(String label, String... targets) {
            String ownId = counterpartOf(label);
            ObjectNode payload = ((ObjectNode) own.get(ownId).orElseThrow()
                    .nativePayload()).deepCopy();
            com.fasterxml.jackson.databind.node.ArrayNode blocks = payload.putArray("blocks");
            for (String target : targets) {
                blocks.add(counterpartOf(target));
            }
            own.seed(ownId, NOON.plusSeconds(600), payload);
        }

        /** What the external system holds in a native many-link field. */
        List<String> externalLinks(String label, String nativeField) {
            JsonNode value = external.get(id(label)).orElseThrow().nativePayload().get(nativeField);
            if (value == null || value.isNull()) {
                return List.of();
            }
            List<String> targets = new ArrayList<>();
            value.forEach(element -> targets.add(element.asText()));
            return targets;
        }

        /** The state every pair was left in by the migration that added the baseline. */
        void forgetTheBaselineOf(String label) {
            dsl().update(org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR)
                    .setNull(org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR.LINKS)
                    .where(org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR.ID
                            .eq(pairOf(label).id()))
                    .execute();
            raised.clear();
        }

        /** The own record's title edited directly, as a person there would. */
        void retitleOwn(String label, String title) {
            String ownId = counterpartOf(label);
            ObjectNode payload = ((ObjectNode) own.get(ownId).orElseThrow()
                    .nativePayload()).deepCopy();
            payload.put("name", title);
            own.seed(ownId, NOON.plusSeconds(600), payload);
        }

        /** The external record no longer carries a title at all (CR-16.2). */
        void clearTitle(String label) {
            ObjectNode payload = payloadOf(id(label));
            payload.remove("summary");
            external.seed(id(label), NOON.plusSeconds(600), payload);
        }

        void retitle(String label, String title) {
            ObjectNode payload = payloadOf(id(label));
            payload.put("summary", title);
            external.seed(id(label), NOON.plusSeconds(900), payload);
        }

        void load(String externalId) {
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
        }

        void attachWhatTheLoadOwes() {
            pass.attach(flowId, TASK, LinkOrigin.LOAD, 100, NOON.plusSeconds(600), dsl());
        }

        /** Points the external record's parent at another record, or at none. */
        void reparent(String label, String parent) {
            ObjectNode payload = payloadOf(id(label));
            if (parent == null) {
                payload.putNull("parentId");
            } else {
                payload.put("parentId", id(parent));
            }
            external.seed(id(label), NOON.plusSeconds(600), payload);
        }

        /** Sets the whole many-link set, in this test's own identifiers. */
        void blocks(String label, String... targets) {
            ObjectNode payload = payloadOf(id(label));
            payload.putArray("blocks").addAll(List.of(targets).stream()
                    .map(this::id).map(MAPPER::valueToTree).map(JsonNode.class::cast).toList());
            external.seed(id(label), NOON.plusSeconds(600), payload);
        }

        /** The same, for a target that is not this test's to name. */
        void blocksVerbatim(String label, String... targets) {
            ObjectNode payload = payloadOf(id(label));
            payload.putArray("blocks").addAll(List.of(targets).stream()
                    .map(MAPPER::valueToTree).map(JsonNode.class::cast).toList());
            external.seed(id(label), NOON.plusSeconds(600), payload);
        }

        private ObjectNode payloadOf(String externalId) {
            return ((ObjectNode) external.get(externalId).orElseThrow().nativePayload()).deepCopy();
        }

        String counterpartOf(String label) {
            return pairOf(label).identity().idOn(SideLabel.A);
        }

        EntityPair pairOf(String label) {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, id(label)).orElseThrow();
        }

        EntityPairSnapshot snapshotOf(String label) {
            return new EntityPairSnapshotRepository(dsl())
                    .findById(pairOf(label).id()).orElseThrow();
        }

        /** What the own system holds in a native many-link field. */
        List<String> ownLinks(String label, String nativeField) {
            JsonNode value = own.get(counterpartOf(label)).orElseThrow()
                    .nativePayload().get(nativeField);
            if (value == null || value.isNull()) {
                return List.of();
            }
            List<String> targets = new ArrayList<>();
            value.forEach(element -> targets.add(element.asText()));
            return targets;
        }

        String ownField(String label, String nativeField) {
            JsonNode value = own.get(counterpartOf(label)).orElseThrow()
                    .nativePayload().get(nativeField);
            return value == null || value.isNull() ? null : value.asText();
        }

        /** What the external system holds in a native link field, or null. */
        String externalLink(String label, String nativeField) {
            JsonNode value = external.get(id(label)).orElseThrow()
                    .nativePayload().get(nativeField);
            return value == null || value.isNull() ? null : value.asText();
        }

        /** The record's counterpart deleted outright, as `deletions` will find one. */
        void deleteTheCounterpartOf(String label) {
            own.delete(counterpartOf(label));
            raised.clear();
        }

        /** Marks both sides' records as the ones a skip rule is written against. */
        void freeze(String label) {
            ObjectNode externalPayload = payloadOf(id(label));
            externalPayload.put("frozen", true);
            external.seed(id(label), NOON.plusSeconds(600), externalPayload);
            String ownId = counterpartOf(label);
            ObjectNode ownPayload = ((ObjectNode) own.get(ownId).orElseThrow()
                    .nativePayload()).deepCopy();
            ownPayload.put("frozen", true);
            own.seed(ownId, NOON.plusSeconds(600), ownPayload);
        }

        /** The carrier rows this pair still owes, whatever put them there. */
        List<String> owedLinkRowsOf(String label) {
            return dsl().select(LINK_ATTACHMENT.ORIGIN, LINK_ATTACHMENT.LINKS)
                    .from(LINK_ATTACHMENT)
                    .where(LINK_ATTACHMENT.PAIR_ID.eq(pairOf(label).id()))
                    .and(LINK_ATTACHMENT.ATTACHED_AT.isNull())
                    .fetch(row -> row.get(LINK_ATTACHMENT.ORIGIN)
                            + " " + row.get(LINK_ATTACHMENT.LINKS).data());
        }

        /** The pair's waits that nothing has resolved, abandoned or withdrawn. */
        List<org.tasksyncronizer.core.pair.DeferredOperation> waitsOf(String label) {
            return operations.unresolvedFor(dsl(), pairOf(label).id());
        }

        /** What the own system holds in a native link field, or null. */
        String ownLink(String label, String nativeField) {
            JsonNode value = own.get(counterpartOf(label)).orElseThrow()
                    .nativePayload().get(nativeField);
            return value == null || value.isNull() ? null : value.asText();
        }
    }

    /**
     * A receiving system that accepts a write and then serves nothing for the
     * record — a replica catching up, or a refusal read as an absence
     * (CONN-21, APL-6.5).
     */
    private static final class ForgetfulOnRead implements Connector {

        private final InMemoryConnector delegate;
        private boolean answering = true;

        ForgetfulOnRead(InMemoryConnector delegate) {
            this.delegate = delegate;
        }

        void stopAnswering() {
            answering = false;
        }

        @Override
        public java.util.Optional<org.tasksyncronizer.core.connector.ExternalEntity> get(String id) {
            return answering ? delegate.get(id) : java.util.Optional.empty();
        }

        @Override
        public org.tasksyncronizer.core.connector.ConnectorCapabilities capabilities() {
            return delegate.capabilities();
        }

        @Override
        public void checkAccess() {
            delegate.checkAccess();
        }

        @Override
        public org.tasksyncronizer.core.connector.Page<
                org.tasksyncronizer.core.connector.ExternalEntity> listChanged(
                org.tasksyncronizer.core.connector.ScopeDescriptor scope, Instant since,
                java.util.Optional<org.tasksyncronizer.core.connector.PageCursor> cursor) {
            return delegate.listChanged(scope, since, cursor);
        }

        @Override
        public org.tasksyncronizer.core.connector.Page<String> listIds(
                org.tasksyncronizer.core.connector.ScopeDescriptor scope,
                java.util.Optional<org.tasksyncronizer.core.connector.PageCursor> cursor) {
            return delegate.listIds(scope, cursor);
        }

        @Override
        public String create(org.tasksyncronizer.core.connector.EntityDraft draft) {
            return delegate.create(draft);
        }

        @Override
        public void update(String id, org.tasksyncronizer.core.connector.EntityPatch patch) {
            delegate.update(id, patch);
        }

        @Override
        public void delete(String id) {
            delegate.delete(id);
        }

        @Override
        public org.tasksyncronizer.core.connector.AttachmentContent downloadAttachment(String attachmentId) {
            return delegate.downloadAttachment(attachmentId);
        }

        @Override
        public org.tasksyncronizer.core.connector.AttachmentRef uploadAttachment(
                String entityId, org.tasksyncronizer.core.connector.AttachmentUpload upload) {
            return delegate.uploadAttachment(entityId, upload);
        }

        @Override
        public org.tasksyncronizer.core.connector.CommentPresence commentPresence(org.tasksyncronizer.core.connector.ExternalEntity entity) {
            return delegate.commentPresence(entity);
        }

        @Override
        public java.util.List<org.tasksyncronizer.core.connector.ExternalComment> listComments(String entityId) {
            return delegate.listComments(entityId);
        }

        @Override
        public org.tasksyncronizer.core.connector.ExternalComment addComment(String entityId, org.tasksyncronizer.core.connector.CommentDraft draft) {
            return delegate.addComment(entityId, draft);
        }

    }

    /** A flow whose records are loaded, linked, and left in a steady state. */
    private Fixture loaded(String... labels) {
        return loadedUnder(FLOW_DOCUMENT, labels);
    }

    private Fixture loadedUnder(String document, String... labels) {
        return loadedUnder(document, false, labels);
    }

    /** The same, with the conflict-resolution half wired as the deployment wires it. */
    private Fixture loadedWithMaster(String document, String... labels) {
        return loadedUnder(document, true, labels);
    }

    private Fixture loadedUnder(String document, boolean resolvesConflicts, String... labels) {
        return loadedUnder(document, resolvesConflicts, OperatorDecisions.none(), labels);
    }

    private Fixture loadedUnder(
            String document, boolean resolvesConflicts, OperatorDecisions decisions, String... labels) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(document), 0);
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build();
        MasterTieBreak master = new MasterTieBreak(new DiscardedValueRepository(clock));
        Fixture fixture = resolvesConflicts
                ? new Fixture(flowId, own, external, own, master, master, decisions)
                : new Fixture(flowId, own, external);
        for (String label : labels) {
            external.seed(fixture.id(label), NOON, payload(fixture.id(label)));
        }
        for (String label : labels) {
            fixture.load(fixture.id(label));
        }
        fixture.attachWhatTheLoadOwes();
        assertThat(fixture.pairOf(labels[0]).state()).isEqualTo(PairState.SYNCED);
        raised.clear();
        return fixture;
    }

    /** An identifier that a neighbouring flow of this deployment pairs, and this one does not. */
    private String pairedByAnotherFlow() {
        UUID neighbour = newFlow();
        pairs.createPending(dsl(), new org.tasksyncronizer.core.pair.EntityPairIdentity(
                neighbour, TASK, "OTHER-1", "ELSEWHERE-1"), NOON);
        return "ELSEWHERE-1";
    }

    private static JsonNode payload(String externalId) {
        return read("""
                {"summary": "record %s", "parentId": null, "blocks": []}""".formatted(externalId));
    }

    /** The same flow, except that the own side reads {@code parent} and never writes it. */
    private static final String READ_ONLY_PARENT_ON_A = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"},
                                      "parent": {"kind": "link", "cardinality": "one"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "parent": [{"nativeField": "parentId", "expression": "parentId"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"},
                                      "parent": {"kind": "link", "cardinality": "one"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "parent": [{"nativeField": "parentId", "expression": "parentId"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "parent": [{"nativeField": "parentId", "expression": "$"}]}}}}}}""";

    private static final String FLOW_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"},
                                      "parent": {"kind": "link", "cardinality": "one"},
                                      "blocks": {"kind": "link", "cardinality": "many"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "parent": [{"nativeField": "parentId", "expression": "parentId"}],
                               "blocks": [{"nativeField": "blocks", "expression": "blocks"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                "parent": [{"nativeField": "parentId", "expression": "$"}],
                                "blocks": [{"nativeField": "blocks", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"},
                                      "parent": {"kind": "link", "cardinality": "one"},
                                      "blocks": {"kind": "link", "cardinality": "many"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "parent": [{"nativeField": "parentId", "expression": "parentId"}],
                               "blocks": [{"nativeField": "blocks", "expression": "blocks"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "parent": [{"nativeField": "parentId", "expression": "$"}],
                                "blocks": [{"nativeField": "blocks", "expression": "$"}]}}}}}}""";

    /** The same flow, with the own side declared unpolled (FC-10, D139). */
    private static final String OWN_SIDE_UNPOLLED = FLOW_DOCUMENT.replace(
            "\"own\": true}", "\"own\": true, \"polled\": false}");

    /** The same flow, with side B — the external one — declared master (CR-10). */
    private static final String EXTERNAL_IS_MASTER = FLOW_DOCUMENT.replace(
            "{\"sides\":", "{\"master\": {\"side\": \"B\"}, \"sides\":");

    /** The same, with {@code blocks} declared a strict set on both sides (LINK-17). */
    private static final String EXTERNAL_IS_MASTER_OVER_A_STRICT_SET = EXTERNAL_IS_MASTER.replace(
            "\"blocks\": {\"kind\": \"link\", \"cardinality\": \"many\"}",
            "\"blocks\": {\"kind\": \"link\", \"cardinality\": \"many\","
                    + " \"mergeStrategy\": \"strict\"}");

    /** The same flow, with every direction of a frozen record suppressed (D106). */
    private static final String FROZEN_RECORDS_ARE_SKIPPED =
            withSkipRules("[{\"condition\": \"frozen = true\"}]");

    /** The same, suppressing only what would be written to the own system. */
    private static final String FROZEN_RECORDS_ARE_SKIPPED_INBOUND = withSkipRules(
            "[{\"condition\": \"frozen = true\", \"appliesTo\": \"toOwn\"}]");

    /**
     * The flow's own document with a {@code skipRules} section over its one
     * selection — spliced in rather than written out a third time, so a change
     * to the mapping cannot leave these two documents saying something else.
     */
    private static String withSkipRules(String rules) {
        return FLOW_DOCUMENT.replace(
                "\"selections\": {\"task\": {\"mappings\": {",
                "\"selections\": {\"task\": {\"skipRules\": " + rules + ", \"mappings\": {");
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}