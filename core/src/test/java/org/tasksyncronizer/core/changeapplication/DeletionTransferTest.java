package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.TargetMissingException;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests 8.5–8.9, 8.15 and 8.16: what happens when one side of a paired record
 * is confirmed gone (DEL-7, DEL-11, APL-3.3 as amended).
 *
 * <p>Driven through the ordinary applying path rather than through a separate
 * one, because that is where the deletion is met: a counterpart read that comes
 * back empty <em>is</em> the addressed form of reconciliation (DEL-1), and the
 * three-way comparison it feeds is the same one every field goes through, with
 * "absent" taking part as a value (D14, D15).
 */
class DeletionTransferTest extends AbstractChangeApplicationPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    // The real store behind a deferral rather than the unavailable stand-in: one
    // of the tests below defers a pair, and what a deferred pair does here is
    // the subject (APL-10.3, D143).
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), new PendingOperations());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("DEL-7.1: the opposite side matches the snapshot and was not observed changed")
    void anUndisputedDeletionIsCarriedToTheOppositeSide() {
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(false));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(isGone(fixture.own, ownId))
                .as("the deletion travels by the receiving connector's own deletion mechanism (F9)")
                .isTrue();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DELETED);
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("DEL-7.2: the opposite side matches the snapshot but a tick saw it change")
    void aDeletionRacingAnUndoneEditIsPresentedRatherThanCarried() {
        // The net effect came back to the snapshot while somebody was working in
        // the record. Snapshot equality alone cannot see that; the observed-change
        // mark can, which is why the two conditions are a conjunction.
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(true));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(isGone(fixture.own, ownId))
                .as("an irrecoverable write is not made on one of two conditions")
                .isFalse();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident -> assertThat(
                incident.detail().classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED));
    }

    @Test
    @DisplayName("DEL-7.3: the opposite side moved away from the snapshot, unobserved")
    void aDeletionMeetingAnUnobservedEditIsPresentedRatherThanCarried() {
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(false));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.own.seed(ownId, NOON.plusSeconds(60), read("""
                {"name": "edited here", "phase": "open", "module": ""}"""));
        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(isGone(fixture.own, ownId)).isFalse();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident -> assertThat(
                incident.detail().classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED));
    }

    @Test
    @DisplayName("DEL-7, PAIR-16.1: both sides gone is a tombstone and not a conflict")
    void aRecordGoneFromBothSidesBecomesATombstoneWithoutAnIncident() {
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(true));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.own.delete(ownId);
        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("there is nothing left to dispute, whatever either side was observed doing")
                .isEqualTo(PairState.DELETED);
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("DEL-11.2: a side the flow writes nothing to receives no deletion")
    void aSideTheFlowNeverWritesToDoesNotReceiveDeletions() {
        // A flow configured for a one-way export would otherwise acquire the
        // right to erase records in a system it has never written a value to,
        // and `delete` would be the first and immediately destructive write it
        // ever made there.
        Fixture fixture = fixture(READ_ONLY_EXTERNAL_SIDE_DOCUMENT, new StandingTransfer(false));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        // The deletion happens in the own system, so the receiving side is the
        // external one — the side this flow has never written a value to.
        fixture.own.delete(ownId);
        fixture.applyDeletionOf(SideLabel.A, ownId);

        assertThat(isGone(fixture.external, "EXT-1")).isFalse();
        assertThat(fixture.pairOf("EXT-1").state())
                .as("the deletion was found and recorded; the surviving record is alive, so the"
                        + " pair is not a tombstone")
                .isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("DEL-11.4: удаление, найденное на неопрашиваемой стороне, не переносится, а после возврата опроса — переносится")
    void aDeletionFoundOnAnUnpolledSideTravelsOnlyOncePollingIsBack() {
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(false));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        long version = configs.versionOf(dsl(), fixture.flowId).orElseThrow();
        configs.save(dsl(), fixture.flowId, read(FLOW_DOCUMENT
                .replace("\"own\": true}", "\"own\": true, \"polled\": false}")), version);

        // The reconciliation pass still enumerates the unpolled side (DEL-12.5),
        // so the deletion is found there and handed over like any other.
        fixture.own.delete(ownId);
        fixture.applyDeletionOf(SideLabel.A, ownId);

        assertThat(isGone(fixture.external, "EXT-1"))
                .as("удаление — самая разрушительная из записей, и нести его по закрытому"
                        + " направлению значило бы стирать записи по правке, все прочие следствия"
                        + " которой поток сознательно не переносит (D139)")
                .isFalse();
        assertThat(fixture.pairOf("EXT-1").state())
                .as("обнаружено и записано, как DEL-11.2: запись на выжившей стороне жива")
                .isEqualTo(PairState.SYNCED);
        assertThat(raised).isEmpty();

        configs.save(dsl(), fixture.flowId, read(FLOW_DOCUMENT), version + 1);
        fixture.applyDeletionOf(SideLabel.A, ownId);

        assertThat(isGone(fixture.external, "EXT-1"))
                .as("ближайшая сверка после возврата признака переносит его, как всякое другое")
                .isTrue();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DELETED);
    }

    @Test
    @DisplayName("APL-13.6, DEL-7.3: правка поля, которое несёт только закрытое признаком направление, оспаривает удаление")
    void anEditOnlyTheClosedDirectionWouldCarryContestsTheDeletion() {
        // The shape MAP-22.5 admits in so many words: the own side unpolled, and
        // a dormant write on the external side for a field only the own side
        // reads. The edit to it is outstanding, not absent — it travels when the
        // flag comes back (D139) — so a deletion found on the external side must
        // not be carried over it, although the comparison leaves the field out
        // while the direction is closed (APL-13.4).
        Fixture fixture = fixture(UNPOLLED_OWN_SIDE_WITH_A_DORMANT_WRITE_DOCUMENT, new StandingTransfer(false));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.own.seed(ownId, NOON.plusSeconds(60), read("""
                {"name": "an issue", "remark": "edited here"}"""));
        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(isGone(fixture.own, ownId))
                .as("сравнение со снапшотом ловит расхождение и на стороне, которую не опрашивают"
                        + " (DEL-7): признак не даёт права стереть правку, которую сам держит"
                        + " непереносённой")
                .isFalse();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident -> assertThat(
                incident.detail().classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED));
    }

    @Test
    @DisplayName("DEL-11.3: a receiving system that serves no deletion is consulted before the write")
    void aSystemDeclaringNoDeletionIsNeverAskedToDelete() {
        InMemoryConnector own = InMemoryConnector.builder()
                .capabilities(ConnectorCapabilities.builder().supportsDeletion(false).build())
                .build();
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(false), own);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(isGone(fixture.own, ownId))
                .as("the declaration is read before the attempt, rather than the limitation being"
                        + " learnt from a refusal")
                .isFalse();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(raised).singleElement().satisfies(incident -> assertThat(
                incident.detail().classifier()).isEqualTo(IncidentClassifier.DELETE_NOT_SUPPORTED));
    }

    @Test
    @DisplayName("DEL-13.1: a flow that declares nothing carries no deletion at all")
    void aFlowThatDeclaresNoTransferLeavesTheFieldsOutstanding() {
        Fixture fixture = fixture(FLOW_DOCUMENT, DeletionTransfer.none());
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(isGone(fixture.own, ownId)).isFalse();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("DEL-13.1: a flow that declares nothing reconciles nothing, signal included")
    void aFlowThatDeclaresNoTransferDoesNotReconcileOnASignalEither() {
        // An addressed read is reconciliation (DEL-1), so a flow that has asked
        // for none does not perform one — the refusal is filed as every
        // permanent refusal on this path is (APL-9.3), and nothing about a
        // deletion is concluded.
        Fixture fixture = fixture(FLOW_DOCUMENT, DeletionTransfer.none());
        fixture.load("EXT-1");
        fixture.own.vanishAfterTheNextRead(fixture.counterpartOf("EXT-1"));
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "edited over there", "state": "open", "component": ""}"""));

        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertTheWriteWasRefusedUnderItsOwnCause(fixture);
    }

    @Test
    @DisplayName("DEL-8.2: a write with no target is reconciled in the same tick, and confirmed")
    void aWriteRefusedForWantOfATargetIsReconciledAtOnce() {
        // The signal exists for one thing only — not waiting out a whole
        // reconciliation interval — so the confirming read happens in this tick,
        // for this one pair, and the verdict comes from its answer rather than
        // from the refusal.
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(false));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        // The record is there when the tick reads the counterpart and gone by
        // the time the patch goes out — the race no contract can close, and the
        // only thing that puts the deletion signal on the write path at all.
        fixture.own.vanishAfterTheNextRead(ownId);

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "edited over there", "state": "open", "component": ""}"""));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("one side deleted and the other edited is a genuine conflict, and the signal"
                        + " is what makes it visible now rather than at the next pass (APL-5.2)")
                .isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident -> assertThat(
                incident.detail().classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED));
    }

    @Test
    @DisplayName("DEL-8.3: a signal the addressed read does not confirm leaves no deletion incident")
    void anUnconfirmedSignalRaisesNoDeletionIncident() {
        // "There is no target" and "the target was deleted" are not the same
        // statement, and this is the case that separates them: the system
        // refused the write and serves the record all the same.
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(false));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        fixture.own.refuseWriteAsIfTargetWereMissing(ownId);
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "edited over there", "state": "open", "component": ""}"""));

        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(raised)
                .as("the record is alive and no deletion happened; an incident about one would"
                        + " name an operator neither a cause nor an action")
                .noneSatisfy(incident -> assertThat(incident.detail().classifier())
                        .isEqualTo(IncidentClassifier.DELETE_CONTESTED));
        assertTheWriteWasRefusedUnderItsOwnCause(fixture);
    }

    @Test
    @DisplayName("DEL-8.5: a confirming read that itself refuses concludes nothing")
    void aConfirmingReadThatRefusesConcludesNothing() {
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(false));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        fixture.own.refuseWriteAsIfTargetWereMissing(ownId).refuseReadsOnceAWriteIsAttempted(
                new org.tasksyncronizer.core.connector.PermissionDeniedException(
                        "the integration account may not read this record"));
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "edited over there", "state": "open", "component": ""}"""));

        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(raised)
                .as("a refusal is neither 'the record is alive' nor 'the record is gone', and read"
                        + " as the second it would erase a whole selection behind one revoked right")
                .noneSatisfy(incident -> assertThat(incident.detail().classifier())
                        .isEqualTo(IncidentClassifier.DELETE_CONTESTED));
        assertTheWriteWasRefusedUnderItsOwnCause(fixture);
    }

    /**
     * DEL-8: an unconfirmed signal cancels the verdict about a deletion, never
     * the failure of the write — which is filed as every permanent refusal on
     * this path is (APL-9.3). Let go instead, it raised no incident at all and
     * failed the whole tick on every interval (#90).
     */
    private void assertTheWriteWasRefusedUnderItsOwnCause(Fixture fixture) {
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.ERROR);
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.detail().classifier()).isEqualTo(IncidentClassifier.WRITE_REFUSED);
            assertThat(incident.detail().fields()).containsEntry("errorType", "TargetMissingException");
        });
    }

    @Test
    @DisplayName("APL-10.3, PAIR-10: a contested deletion on a deferred pair raises and does not move it")
    void aContestedDeletionLeavesADeferredPairWhereItIs() {
        // CarriedPair lets DEFERRED through — a deferral holds an operation and
        // not the record (D143) — so a deferred pair reaches the deletion path
        // like any other. The way out of DEFERRED is closed to a plain
        // transition, and one written here does not park the pair: it raises out
        // of PairLifecycle and unwinds the whole reconciliation tick, taking
        // every candidate behind this one with it, on every pass.
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(true));
        fixture.load("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();
        lifecycle.defer(dsl(), pairId, "a link target that has not arrived");

        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("presented and not moved, exactly as a two-sided divergence is (APL-10.3)")
                .isEqualTo(PairState.DEFERRED);
        assertThat(raised).singleElement().satisfies(incident -> assertThat(
                incident.detail().classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED));
    }

    @Test
    @DisplayName("OPS-2: a contested deletion names each side's record in its own column")
    void aContestedDeletionLaysTheTwoIdentifiersOutFromTheSurvivingSide() {
        // RaisedIncident.onPair fills external_id_a / external_id_b from the
        // `side` it is given, so `externalId` has to be the record on that side.
        // The side a deletion is about is the *surviving* one while the record
        // the tick was handed is the vanished one — handed over unchanged, the
        // columns swap, pair-inspection's search by identifier (V24) misses the
        // incident and the console shows the address of the other system.
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(true));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.side()).isEqualTo(SideLabel.A);
            assertThat(incident.externalIdA())
                    .as("the surviving side is A, so A's column holds A's record")
                    .isEqualTo(ownId);
            assertThat(incident.externalIdB()).isEqualTo("EXT-1");
        });
    }

    @Test
    @DisplayName("DEL-12.5, APL-1.4: a vanished side that reads no field is still a deletion")
    void aDeletionOnASideWhoseMappingDeclaresNoReadIsStillSettled() {
        // A side the flow only writes to reads no canonical field at all, so
        // every field of the snapshot is *unknown* there rather than absent
        // (APL-1.4) and the cheap "has this side moved" gate answers no. That is
        // exactly the side DEL-12.5 has the pass enumerate, because the poll
        // never reads it — so the gate must not be what decides whether an
        // absent side is looked at.
        Fixture fixture = fixture(WRITE_ONLY_OWN_SIDE_DOCUMENT, new StandingTransfer(false));
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.own.delete(ownId);
        fixture.applyDeletionOf(SideLabel.A, ownId);

        assertThat(isGone(fixture.external, "EXT-1"))
                .as("the deletion travels to the side the flow writes to, as it would for a side"
                        + " whose mapping happens to declare a read")
                .isTrue();
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.DELETED);
    }

    @Test
    @DisplayName("DEL-8.2: the refused side is the side the write was made to, not the one that matches by id")
    void theSignalIsConfirmedAgainstTheSideTheWriteWasRefusedBy() {
        // Two systems numbering one record alike is the ordinary case, not a
        // corner (AGENTS.md, on revision_replay_progress). Recovered by matching
        // the refusal's identifier against the pair's two sides, the answer is
        // then always the counterpart — so the confirming read questions the
        // system that still holds the record, concludes nothing, and a real
        // deletion leaves as an unclassified permanent refusal that reaches the
        // job's flow-level boundary and stops the flow at its threshold.
        Fixture fixture = fixture(FLOW_DOCUMENT, new StandingTransfer(false));
        // The own connector names its first creation NEW-1, so seeding the
        // external side under that name makes both sides carry one identifier.
        fixture.external.seed("NEW-1", NOON, read("""
                {"summary": "an issue", "state": "open", "component": ""}"""));
        fixture.load("NEW-1");
        assertThat(fixture.counterpartOf("NEW-1")).isEqualTo("NEW-1");

        // Each side moved on a field of its own, so the plan writes to both.
        fixture.own.seed("NEW-1", NOON.plusSeconds(60), read("""
                {"name": "an issue", "phase": "closed", "module": ""}"""));
        fixture.external.seed("NEW-1", NOON.plusSeconds(60), read("""
                {"summary": "edited over there", "state": "open", "component": ""}"""));
        ExternalEntity asThePollReadIt = fixture.external.get("NEW-1").orElseThrow();
        // ... and the side the tick was handed is the one that loses the record
        // between the read and the write.
        fixture.external.refuseWriteAsIfTargetWereMissing("NEW-1");
        fixture.external.delete("NEW-1");

        fixture.applyRecordFrom(SideLabel.B, asThePollReadIt);

        assertThat(fixture.pairOf("NEW-1").state())
                .as("the confirming read questions side B, finds nothing, and one side deleted"
                        + " against the other edited is the conflict APL-5.2 presents")
                .isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident -> assertThat(
                incident.detail().classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED));
    }

    /**
     * Whether this system still serves the record — either answer the contract
     * admits for a record that is gone: no entity at all, or a tombstone the
     * system keeps and flags.
     */
    private static boolean isGone(Connector connector, String id) {
        return connector.get(id).map(ExternalEntity::deleted).orElse(true);
    }

    /** A transfer that is on for every flow and answers D76's second condition as told. */
    private record StandingTransfer(boolean observed) implements DeletionTransfer {

        @Override
        public boolean enabledFor(JsonNode document) {
            return true;
        }

        @Override
        public boolean observedChangedSinceLastReconciliation(
                DSLContext dsl, UUID flowId, String selection, SideLabel side, UUID pairId) {
            return observed;
        }
    }

    private Fixture fixture(String document, DeletionTransfer transfer) {
        return fixture(document, transfer, InMemoryConnector.builder().build());
    }

    private Fixture fixture(String document, DeletionTransfer transfer, InMemoryConnector own) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(document), 0);
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, read("""
                        {"summary": "an issue", "state": "open", "component": ""}"""));
        return new Fixture(flowId, own, external, transfer);
    }

    private final class Fixture {

        private final UUID flowId;
        private final InMemoryConnector own;
        private final InMemoryConnector external;
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;

        Fixture(UUID flowId, InMemoryConnector own, InMemoryConnector external,
                DeletionTransfer transfer) {
            this.flowId = flowId;
            this.own = own;
            this.external = external;
            Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
            this.sink = new LoadMatcher(configs, lifecycle, pairs,
                    new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                            EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                            new RevisionReplayProgressRepository(),
                            (ctx, incident) -> raised.add(incident)),
                    (ctx, incident) -> raised.add(incident));
            this.applier = new DetectedChangeApplier(connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(),
                    (ctx, incident) -> raised.add(incident),
                    new LinkAttachmentRepository(), new LinkResolver(pairs),
                    new PendingOperations(), transfer, Clock.fixed(NOON, ZoneOffset.UTC));
        }

        void load(String externalId) {
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
            raised.clear();
        }

        /** The record as the poll tick read it, handed to the applier. */
        void applyFrom(SideLabel side, String id) {
            InMemoryConnector source = side == SideLabel.A ? own : external;
            applier.apply(
                    new LoadedRecord(flowId, TASK, side, source.get(id).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        /**
         * What reconciliation hands the applier: the record as a tombstone — an
         * identifier, and the statement that the system no longer serves it.
         */
        void applyDeletionOf(SideLabel side, String id) {
            applier.apply(
                    new LoadedRecord(flowId, TASK, side,
                            new ExternalEntity(id, NOON, true, MAPPER.createObjectNode())),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        /**
         * The record as the poll tick read it, handed on after the system has
         * moved underneath — which is the only way a write meets a missing
         * target at all.
         */
        void applyRecordFrom(SideLabel side, ExternalEntity entity) {
            applier.apply(
                    new LoadedRecord(flowId, TASK, side, entity),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        String counterpartOf(String externalId) {
            return pairOf(externalId).identity().idOn(SideLabel.A);
        }

        EntityPair pairOf(String externalId) {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, externalId).orElseThrow();
        }
    }

    private static final String FLOW_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"},
                                      "product": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "status": [{"nativeField": "phase", "expression": "phase"}],
                               "product": [{"nativeField": "module", "expression": "module"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                "status": [{"nativeField": "phase", "expression": "$"}],
                                "product": [{"nativeField": "module", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"},
                                      "product": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "status": [{"nativeField": "state", "expression": "state"}],
                               "product": [{"nativeField": "component", "expression": "component"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "status": [{"nativeField": "state", "expression": "$"}],
                                "product": [{"nativeField": "component", "expression": "$"}]}}}}}}""";

    /**
     * The external side is read and never written to — the shape every flow in
     * this repository has, and the one DEL-11.2 exists for: {@code delete} would
     * otherwise be the first and immediately destructive write the flow ever
     * made in that system.
     */
    private static final String READ_ONLY_EXTERNAL_SIDE_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}]}}}}}}""";

    /**
     * The own side is written to and never read from — the mirror of the
     * document above, and the shape that makes {@code SideState.reads} empty.
     * The external side keeps its writes, because a deletion found on the own
     * side can only travel to a side this flow writes to (DEL-11.2).
     */
    private static final String WRITE_ONLY_OWN_SIDE_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"}},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}""";

    /**
     * The own side declared unpolled, with a {@code remark} only it reads and
     * only the external side writes — a direction the flag keeps dormant
     * (MAP-22.5). {@code title} travels from the external side as usual.
     */
    private static final String UNPOLLED_OWN_SIDE_WITH_A_DORMANT_WRITE_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true, "polled": false},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"}, "remark": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "remark": [{"nativeField": "remark", "expression": "remark"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"}, "remark": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "remark": [{"nativeField": "note", "expression": "$"}]}}}}}}""";

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
