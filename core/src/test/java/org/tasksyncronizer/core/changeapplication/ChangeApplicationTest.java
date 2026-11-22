package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.FieldRefusedException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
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
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * Carrying an uncontested change to a record that already has a pair (APL-3),
 * against the real mapping, real connectors and a real snapshot.
 *
 * <p>The pair is made by the load path rather than by an insert, because what
 * this capability acts on is exactly what that path leaves behind — a
 * {@code SYNCED} pair whose snapshot is the state that was applied (D87). A
 * hand-built row would let a test pass on a snapshot no creation ever produces.
 */
class ChangeApplicationTest extends AbstractChangeApplicationPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-09T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("APL-3.1: the external side moved, the own system had not, and the value travels")
    void anUncontestedChangeOnTheExternalSideReachesTheOwnSystem() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(own.get(fixture.counterpartOf("EXT-1")))
                .hasValueSatisfying(record -> assertThat(record.nativePayload().get("name").asText())
                        .isEqualTo("an issue, edited"));
        assertThat(own.patchesReceived())
                .as("written as a patch of the direction the change travels, not as a raw value")
                .hasSize(1);
    }

    @Test
    @DisplayName("APL-3.2: the own system moved, and the value travels outwards with no master declared")
    void anUncontestedChangeInTheOwnSystemReachesTheExternalSide() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "renamed here"));
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(external.get("EXT-1"))
                .hasValueSatisfying(record -> assertThat(record.nativePayload().get("summary").asText())
                        .isEqualTo("renamed here"));
    }

    @Test
    @DisplayName("APL-2.1: a record neither side touched is not written and raises nothing")
    void aRecordNeitherSideTouchedIsLeftAlone() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        raised.clear();

        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(own.patchesReceived()).isEmpty();
        assertThat(external.patchesReceived()).isEmpty();
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("APL-4.1: one field contested and another not — the second travels all the same")
    void anUncontestedFieldTravelsPastAContestedOne() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        // `title` moved on both sides, to different values; `product` moved on B alone.
        external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open", "kernel"));
        own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(own.get(ownId)).hasValueSatisfying(record -> {
            assertThat(record.nativePayload().get("module").asText())
                    .as("the uncontested field is carried")
                    .isEqualTo("kernel");
            assertThat(record.nativePayload().get("name").asText())
                    .as("and the contested one is left exactly as this side had it")
                    .isEqualTo("edited over here");
        });
        assertThat(external.get("EXT-1")).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("summary").asText())
                        .as("neither side is overwritten on the contested field")
                        .isEqualTo("edited over there"));
    }

    @Test
    @DisplayName("APL-5.1: both sides moved one field differently — neither is written, and it is shown")
    void aContestedFieldStopsThePairAndIsPresented() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.BOTH_SIDES_DIVERGED);
            assertThat(incident.detail().fields()).containsEntry("canonField", "title");
        });
    }

    @Test
    @DisplayName("APL-5.3: three fields diverged on one pair give one incident each, not one naming three")
    void eachDivergedFieldIsItsOwnCause() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open", "core"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), payload("there", "closed", "kernel"));
        own.seed(ownId, NOON.plusSeconds(600), read("""
                {"name": "here", "phase": "resolved", "module": "drivers"}"""));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(raised)
                .as("one row per field, because the detail is hashed into the fingerprint the"
                        + " threshold groups by (OPS-4): a row naming the set would give this pair"
                        + " a cause of its own, holding one pair, and no threshold would be reached")
                .extracting(incident -> incident.detail().fields().get("canonField"))
                .containsExactlyInAnyOrder("product", "status", "title");
        assertThat(raised)
                .extracting(RaisedIncident::classifier)
                .containsOnly(IncidentClassifier.BOTH_SIDES_DIVERGED);
        assertThat(raised)
                .as("and every one of them names the same pair, so the threshold counts it once"
                        + " against each cause rather than three times against one")
                .extracting(RaisedIncident::pairId)
                .containsOnly(fixture.pairOf("EXT-1").id());
    }

    @Test
    @DisplayName("APL-1.4: a field only the external side maps is not a divergence when it moves")
    void aFieldOnlyOneSideMapsIsNotADivergence() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(ONE_SIDED_FIELD_DOCUMENT), 0);
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, read("""
                        {"summary": "an issue", "changedDate": "2026-09-09T12:00:00Z"}"""));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "an issue, edited", "changedDate": "2026-09-09T12:10:00Z"}"""));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("the own side was never asked about `changedDate`, so it has not disagreed"
                        + " about it — read as an absence, the external system's own stamp on"
                        + " every edit would park every record it ever touched")
                .isEqualTo(PairState.SYNCED);
        assertThat(raised).isEmpty();
        assertThat(own.get(fixture.counterpartOf("EXT-1")))
                .hasValueSatisfying(record -> assertThat(record.nativePayload().get("name").asText())
                        .isEqualTo("an issue, edited"));
    }

    @Test
    @DisplayName("APL-6: a field the receiving side cannot be sent does not advance in the snapshot")
    void aFieldThePatchDidNotCarryStaysOutstanding() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(HALF_WRITABLE_DOCUMENT), 0);
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "closed"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.snapshotOf("EXT-1").fields().get("title").asText())
                .as("`title` reached the own side and the snapshot follows it")
                .isEqualTo("an issue, edited");
        assertThat(fixture.snapshotOf("EXT-1").fields().get("status").asText())
                .as("`status` is in no write section of the own side, so the patch never carried"
                        + " it; recorded as applied it would be settled for ever without the"
                        + " receiving system having seen it")
                .isEqualTo("open");
    }

    @Test
    @DisplayName("CD-22.1: a side read apart from the snapshot is marked as observed changed")
    void aSideReadApartFromTheSnapshotIsMarkedObserved() {
        // The one consumer is the evaluation of a deletion (DEL-7, D76), but
        // the mark is written here because only what reads a side can write it,
        // and that is the body of the poll tick (CD-6). A second read of the
        // side purely to answer the question would double the cost of the tick.
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(pairs.observedChangeOn(dsl(), fixture.pairOf("EXT-1").id(), SideLabel.B))
                .as("the moment of observation, not a flag: what quenches it is a comparison"
                        + " against the last successful reconciliation, never a write")
                .contains(NOON);
        assertThat(pairs.observedChangeOn(dsl(), fixture.pairOf("EXT-1").id(), SideLabel.A))
                .as("the own side was read as the counterpart and did not move, so nothing is"
                        + " marked on it")
                .isEmpty();
    }

    @Test
    @DisplayName("CD-22.2: the platform's own echo marks nothing")
    void anEchoOfThePlatformsOwnWriteIsNotAnObservedChange() {
        // The mark follows "differs from the snapshot", which is exactly what an
        // echo does not do by construction (CD-8). A mark keyed on `updated_at`
        // moving would be wider and wrong: every record the flow ever carried
        // something to would falsely block its later deletion.
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");

        // Re-delivered by the overlap window, unchanged: the same values, a
        // later `updated_at`.
        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(pairs.observedChangeOn(dsl(), fixture.pairOf("EXT-1").id(), SideLabel.B))
                .isEmpty();
    }

    @Test
    @DisplayName("CD-22.3: carrying the change and advancing the snapshot does not clear the mark")
    void carryingTheObservedChangeLeavesTheMarkStanding() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.snapshotOf("EXT-1").fields().get("title").asText())
                .as("the change did travel and the snapshot moved with it")
                .isEqualTo("an issue, edited");
        assertThat(pairs.observedChangeOn(dsl(), fixture.pairOf("EXT-1").id(), SideLabel.B))
                .as("quenched by the transfer, the mark would mean 'there is an unsettled observed"
                        + " change' — almost a restatement of the pair's state, and no answer to"
                        + " D76's question about the period between reconciliations")
                .contains(NOON);
    }

    @Test
    @DisplayName("APL-3.3: nothing is written to a side that no longer serves the record")
    void nothingIsWrittenToASideThatNoLongerHasTheRecord() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        own.delete(ownId);
        raised.clear();

        // An ordinary one-sided change: read off the values alone the surviving
        // side simply moved a field, and the update goes to a record that is
        // gone. `SideState` carries presence apart from emptiness for this.
        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue", "open", "kernel"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(own.patchesReceived()).isEmpty();
        assertThat(fixture.snapshotOf("EXT-1").fields().get("product").asText())
                .as("nothing was carried, so nothing is recorded as agreed and the change is"
                        + " still outstanding for the day `deletions` can act on it")
                .isEqualTo("core");
    }

    @Test
    @DisplayName("APL-9: a refusal about one record stops that pair and lets the cycle go on")
    void aPermanentRefusalOnOneRecordStopsThePairAndNotTheCycle() {
        UUID flowId = flow();
        InMemoryConnector delegate = InMemoryConnector.builder().build();
        RefusingConnector own = new RefusingConnector(delegate,
                new FieldRefusedException("name", "no such field on this work item type"));
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        own.startRefusing();
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.ERROR);
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.FIELD_MISSING);
            assertThat(incident.pairId())
                    .as("about this record, not about the flow — a flow-level row names no pair,"
                            + " is counted by no threshold and closed by no pair going through")
                    .isEqualTo(fixture.pairOf("EXT-1").id());
            assertThat(incident.detail().fields()).containsEntry("nativeField", "name");
        });
    }

    /**
     * #90. A permanent refusal the connector could not name used to travel on
     * "to the flow-level boundary" — which catches only the refusals it can
     * name, so it raised no incident at all, failed the whole tick every
     * interval, and one record held the flow still for as long as it stood.
     * Filed under a cause of its own it is counted, closed and visible, and the
     * cycle goes on.
     */
    @Test
    @DisplayName("APL-9.3: a permanent refusal the connector could not name stops that pair under WRITE_REFUSED")
    void anUnclassifiedPermanentRefusalStopsThePairAndNotTheCycle() {
        UUID flowId = flow();
        InMemoryConnector delegate = InMemoryConnector.builder().build();
        RefusingConnector own = new RefusingConnector(delegate, id -> new ConnectorException(
                "PATCH /api/v1/entities/" + id + " returned 400: Validation failed for VmEntity " + id));
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        own.startRefusing();
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.ERROR);
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.WRITE_REFUSED);
            assertThat(incident.pairId()).isEqualTo(fixture.pairOf("EXT-1").id());
            assertThat(incident.detail().fields()).containsEntry("errorType", "ConnectorException");
            assertThat(incident.detail().fields().values())
                    .as("the system's own wording names the record it refused, and a detail is"
                            + " hashed into the fingerprint the threshold groups by: spliced in, one"
                            + " outage would read as a hundred causes of one pair each (RR-7.4)")
                    .noneMatch(value -> value.contains("VmEntity"));
        });
    }

    @Test
    @DisplayName("APL-9.3: the same refusal worded about different records is one cause")
    void anUnclassifiedRefusalOnTwoRecordsIsOneCause() {
        UUID flowId = flow();
        InMemoryConnector delegate = InMemoryConnector.builder().build();
        RefusingConnector own = new RefusingConnector(delegate, id -> new ConnectorException(
                "PATCH /api/v1/entities/" + id + " returned 400: Validation failed for VmEntity " + id));
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"))
                .seed("EXT-2", NOON, payload("another issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        fixture.load("EXT-2");
        own.startRefusing();
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        external.seed("EXT-2", NOON.plusSeconds(600), payload("another issue, edited", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");
        fixture.applyFrom(SideLabel.B, "EXT-2");

        assertThat(raised).hasSize(2);
        assertThat(raised.get(0).detail()).isEqualTo(raised.get(1).detail());
    }

    @Test
    @DisplayName("APL-9.3: a refused credential is about the flow and still travels to its boundary")
    void aRefusedCredentialIsNotFiledAgainstThePair() {
        UUID flowId = flow();
        InMemoryConnector delegate = InMemoryConnector.builder().build();
        RefusingConnector own = new RefusingConnector(delegate,
                new CredentialRefusedException("PATCH was not accepted as authenticated (401)"));
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        own.startRefusing();
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));

        assertThatThrownBy(() -> fixture.applyFrom(SideLabel.B, "EXT-1"))
                .as("an account the system does not recognize refuses every record alike;"
                        + " parked pair by pair it would take the whole flow into ERROR")
                .isInstanceOf(CredentialRefusedException.class);
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("APL-6.1: a receiving side that serves nothing after a write does not advance the snapshot")
    void anEmptyReadBackLeavesTheFieldsOutstanding() {
        UUID flowId = flow();
        InMemoryConnector delegate = InMemoryConnector.builder().build();
        DisappearingConnector own = new DisappearingConnector(delegate);
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        own.hideAfterTheNextWrite();
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.snapshotOf("EXT-1").fields().get("title").asText())
                .as("an empty `get` straight after a write is a replica catching up or a refusal"
                        + " misread as an absence (CONN-21), never an account of what the record"
                        + " now holds — indistinguishable, recorded, from a field with no read")
                .isEqualTo("an issue");
    }

    @Test
    @DisplayName("CD-7: a divergence whose every direction a rule suppresses is held, not presented")
    void aDivergenceNoDirectionMayCarryIsHeld() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        // The rule arrives after the pair exists: it suppresses the creation
        // too, and a pair that was never created is not what this is about.
        configs.save(dsl(), flowId, read(FLOW_DOCUMENT.formatted(
                ", \"skipRules\": [{\"condition\": \"true\", \"appliesTo\": \"bothDirections\"}]")), 1);
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("neither value may be written anywhere, so an operator would be shown a choice"
                        + " between two outcomes the flow may not perform — and the pair would"
                        + " leave SYNCED for good over it")
                .isEqualTo(PairState.SYNCED);
        assertThat(raised).isEmpty();
        assertThat(fixture.snapshotOf("EXT-1").fields().get("title").asText())
                .as("and the divergence stays outstanding, to be found again by the tick the rule"
                        + " no longer matches (CD-7.2)")
                .isEqualTo("an issue");
    }

    @Test
    @DisplayName("APL-8: the counterpart is not read for a record the detected side has not moved")
    void anUnchangedRecordCostsNoReadOfTheCounterpart() {
        UUID flowId = flow();
        InMemoryConnector delegate = InMemoryConnector.builder().build();
        CountingConnector own = new CountingConnector(delegate);
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        own.resetReads();

        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(own.reads())
                .as("the overlap window re-delivers every record edited within it on every cycle;"
                        + " an unconditional read of the counterpart is one external call per such"
                        + " record per cycle, under the flow's advisory lock (F17 has the other"
                        + " side polled in its own right)")
                .isZero();
    }

    @Test
    @DisplayName("APL-6.2: the applied field advances the snapshot and the contested one does not")
    void theSnapshotFollowsWhatWasAppliedAndNothingElse() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open", "core"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open", "kernel"));
        own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.snapshotOf("EXT-1").fields())
                .containsEntry("product", TextNode.valueOf("kernel"))
                .containsEntry("title", TextNode.valueOf("an issue"));
    }

    @Test
    @DisplayName("APL-6.3/CD-4: the same record delivered again by the overlap window writes nothing")
    void aRedeliveredRecordWritesNothingTheSecondTime() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");
        int writtenOnce = own.patchesReceived().size();

        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(own.patchesReceived())
                .as("the snapshot now carries what was applied, so the comparison finds nothing")
                .hasSize(writtenOnce);
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("APL-6.1: the platform's own write, read back on the next poll, is not a new change")
    void theEchoOfThePlatformsOwnWriteIsNotAChange() {
        UUID flowId = flow();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        // A receiving system that stores what it is given in a shape of its own
        // — the ordinary case, and the one a snapshot built from the *source's*
        // state cannot tell from somebody else's edit.
        NormalizingConnector own = new NormalizingConnector(InMemoryConnector.builder().build());
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        external.seed("EXT-1", NOON.plusSeconds(600), payload("  an issue, edited  ", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");
        int writtenByTheChange = external.patchesReceived().size();

        // The next cycle polls the receiving side too (F17), and finds its own
        // normalized value there.
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(external.patchesReceived())
                .as("the snapshot carries what stands in the receiving system, so its own value "
                        + "reads as an echo rather than as somebody's edit (CD-8)")
                .hasSize(writtenByTheChange);
        assertThat(fixture.snapshotOf("EXT-1").fields())
                .containsEntry("title", TextNode.valueOf("an issue, edited"));
    }

    @Test
    @DisplayName("CD-7.1: a rule suppressing the direction leaves the change outstanding, not applied")
    void aSuppressedDirectionCarriesNothingAndMovesNoSnapshot() {
        UUID flowId = flow(
                """
                , "skipRules": [{"condition": "state = 'on-hold'", "appliesTo": "toOwn"}]""");
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "on-hold"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(own.patchesReceived()).isEmpty();
        assertThat(fixture.snapshotOf("EXT-1").fields())
                .as("a suppressed operation must not advance the snapshot of the suppressed "
                        + "direction, or the change stops being outstanding (D106)")
                .containsEntry("title", TextNode.valueOf("an issue"));
    }

    @Test
    @DisplayName("CD-7.2: the change travels on the first tick the rule stops matching")
    void aChangeSuppressedEarlierArrivesWhenTheRuleStopsMatching() {
        UUID flowId = flow(
                """
                , "skipRules": [{"condition": "state = 'on-hold'", "appliesTo": "toOwn"}]""");
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "on-hold"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        external.seed("EXT-1", NOON.plusSeconds(1200), payload("an issue, edited", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(own.get(fixture.counterpartOf("EXT-1")))
                .hasValueSatisfying(record -> assertThat(record.nativePayload().get("name").asText())
                        .as("nothing had to be edited again for it to travel: the snapshot still "
                                + "held it as outstanding")
                        .isEqualTo("an issue, edited"));
    }

    @Test
    @DisplayName("APL-13.1: правка на неопрашиваемой стороне, найденная чтением двойника, не переносится")
    void anEditOnTheUnpolledSideFoundByReadingTheCounterpartStaysOutstanding() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        stopPollingTheOwnSide(flowId);
        raised.clear();

        // Edited in the own system, which nothing polls now; and the external
        // record moved on another field, which is what makes the tick read the
        // counterpart at all — and so see the own-side edit without polling.
        own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "edited here"));
        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue", "open", "kernel"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(external.patchesReceived())
                .as("направление из неопрашиваемой стороны закрыто целиком (D139): иначе поток,"
                        + " объявленный односторонним, нёс бы правки урывками — на тех тактах, на"
                        + " которых изменилась запись противоположной стороны")
                .isEmpty();
        assertThat(fixture.snapshotOf("EXT-1").fields())
                .as("снапшот по закрытому направлению не двигается: изменение остаётся числящимся"
                        + " непереносённым")
                .containsEntry("title", TextNode.valueOf("an issue"))
                .containsEntry("product", TextNode.valueOf("kernel"));
        assertThat(own.get(ownId)).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("module").asText())
                        .as("открытое направление работает как прежде")
                        .isEqualTo("kernel"));
        assertThat(raised).isEmpty();
        assertThat(pairs.observedChangeOn(dsl(), fixture.pairOf("EXT-1").id(), SideLabel.A))
                .as("CD-22.4: неопрашиваемую сторону наблюдают только чтением двойника — и это"
                        + " чтение отметку ставит")
                .contains(NOON);
    }

    @Test
    @DisplayName("APL-13.2: возврат опроса довозит накопленное")
    void turningPollingBackOnCarriesWhatAccumulated() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        stopPollingTheOwnSide(flowId);
        own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "edited here"));
        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue", "open", "kernel"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        configs.save(dsl(), flowId, read(FLOW_DOCUMENT.formatted("")),
                configs.versionOf(dsl(), flowId).orElseThrow());
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(external.get("EXT-1")).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("summary").asText())
                        .as("непереносённое едет как всякое одностороннее изменение (APL-3)")
                        .isEqualTo("edited here"));
    }

    @Test
    @DisplayName("APL-13.3: при одном закрытом направлении расхождение предъявляется, а не решается")
    void aDivergenceIsPresentedWhileOneDirectionIsStillOpen() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        stopPollingTheOwnSide(flowId);
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident ->
                assertThat(incident.classifier()).isEqualTo(IncidentClassifier.BOTH_SIDES_DIVERGED));
        assertThat(own.get(ownId)).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("name").asText())
                        .as("перенести значение открытого направления поверх правки принимающей"
                                + " стороны потому, что второе закрыто, — объявить master вне секции,"
                                + " где master объявляется (CR-10)")
                        .isEqualTo("edited over here"));
    }

    @Test
    @DisplayName("APL-13.3: закрыты все направления — расхождение держится, пара остаётся SYNCED")
    void aDivergenceWhoseEveryDirectionIsClosedIsHeld() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        // One direction closed by the flag and the other by a rule: the flag
        // counts as suppressed exactly where the rule does.
        configs.save(dsl(), flowId, read(FLOW_DOCUMENT.formatted(
                        ", \"skipRules\": [{\"condition\": \"true\", \"appliesTo\": \"toOwn\"}]")
                        .replace("\"own\": true}", "\"own\": true, \"polled\": false}")),
                configs.versionOf(dsl(), flowId).orElseThrow());
        raised.clear();

        external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("A pair an operator is holding is not written around")
    void aPairInNeedsAttentionIsLeftToTheOperator() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        lifecycle.transition(dsl(), fixture.pairOf("EXT-1").id(), PairState.NEEDS_ATTENTION);

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue, edited", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(own.patchesReceived()).isEmpty();
    }

    @Test
    @DisplayName("APL-3.3/D14: a deletion nobody disputes is not carried, and stays outstanding")
    void anUncontestedDeletionIsLeftForTheCapabilityThatOwnsIt() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        raised.clear();

        // The counterpart is gone; the source has not moved. A system that keeps
        // tombstones answers `get` with the record and its deleted flag set,
        // which must read as absence rather than as a handful of edits.
        own.delete(fixture.counterpartOf("EXT-1"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(external.patchesReceived())
                .as("performing a deletion is `deletions`', and guessing at it here would carry "
                        + "the tombstone's leftover fields as ordinary values")
                .isEmpty();
        assertThat(fixture.snapshotOf("EXT-1").fields())
                .as("left outstanding, so it travels on the day there is something to carry it with")
                .containsEntry("title", TextNode.valueOf("an issue"));
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("APL-5.2: one side edited and the other deleted is a divergence, and is shown")
    void anEditAgainstADeletionIsPresented() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        raised.clear();

        own.delete(fixture.counterpartOf("EXT-1"));
        external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).extracting(RaisedIncident::classifier)
                .containsOnly(IncidentClassifier.BOTH_SIDES_DIVERGED);
    }

    @Test
    @DisplayName("§6.1 row 6: a field both sides stopped carrying is not erased from the snapshot")
    void aFieldBothSidesStoppedCarryingKeepsItsLastAgreedValue() {
        UUID flowId = flow();
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open", "core"));
        Fixture fixture = new Fixture(flowId, own, external);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        // Neither record carries the native field any more, so neither side
        // canonizes a `product`.
        external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "an issue", "state": "open"}"""));
        own.seed(ownId, NOON.plusSeconds(600), read("""
                {"name": "an issue", "phase": "open"}"""));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.snapshotOf("EXT-1").fields())
                .as("the snapshot is the only account left of what the pair held; erasing it on "
                        + "behalf of a capability that does not exist yet cannot be undone")
                .containsEntry("product", TextNode.valueOf("core"));
    }

    // --- wiring -----------------------------------------------------------

    /** The two systems, the sink that creates pairs, and the applier under test. */
    private final class Fixture {

        private final Connector own;
        private final InMemoryConnector external;
        private final Connectors connectors;
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;
        private final UUID flowId;

        Fixture(UUID flowId, Connector own, InMemoryConnector external) {
            this.flowId = flowId;
            this.own = own;
            this.external = external;
            this.connectors = Connectors.of(Map.of("own-system", own, "jira", external));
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
                    new PendingOperations(), Clock.fixed(NOON, ZoneOffset.UTC));
        }

        void load(String externalId) {
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
        }

        void applyFrom(SideLabel side, String id) {
            Connector source = side == SideLabel.A ? own : external;
            applier.apply(new LoadedRecord(flowId, TASK, side, source.get(id).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        String counterpartOf(String externalId) {
            return pairOf(externalId).identity().idOn(SideLabel.A);
        }

        EntityPair pairOf(String externalId) {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, externalId).orElseThrow();
        }

        EntityPairSnapshot snapshotOf(String externalId) {
            return new EntityPairSnapshotRepository(dsl())
                    .findById(pairOf(externalId).id()).orElseThrow();
        }

        /** The own system's record with one native field replaced, as an edit there leaves it. */
        JsonNode ownPayload(String ownId, String nativeField, String value) {
            ObjectNode edited = ((ObjectNode) own.get(ownId).orElseThrow().nativePayload()).deepCopy();
            edited.put(nativeField, value);
            return edited;
        }
    }

    /**
     * Everything a receiving system does that the fake does not, with one
     * behaviour overridden at a time.
     *
     * <p>One base rather than a full implementation per case: what each of these
     * tests is about is a single method answering differently, and a connector
     * written out four times is four places for the other twelve methods to
     * drift.
     */
    private abstract static class DelegatingConnector implements Connector {

        final InMemoryConnector delegate;

        DelegatingConnector(InMemoryConnector delegate) {
            this.delegate = delegate;
        }

        @Override
        public ConnectorCapabilities capabilities() {
            return delegate.capabilities();
        }

        @Override
        public void checkAccess() {
            delegate.checkAccess();
        }

        @Override
        public Page<ExternalEntity> listChanged(
                ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
            return delegate.listChanged(scope, since, cursor);
        }

        @Override
        public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
            return delegate.listIds(scope, cursor);
        }

        @Override
        public Optional<ExternalEntity> get(String id) {
            return delegate.get(id);
        }

        @Override
        public String create(EntityDraft draft) {
            return delegate.create(draft);
        }

        @Override
        public void update(String id, EntityPatch patch) {
            delegate.update(id, patch);
        }

        @Override
        public void delete(String id) {
            delegate.delete(id);
        }

        @Override
        public AttachmentContent downloadAttachment(String attachmentId) {
            return delegate.downloadAttachment(attachmentId);
        }

        @Override
        public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
            return delegate.uploadAttachment(entityId, upload);
        }

        @Override
        public CommentPresence commentPresence(ExternalEntity entity) {
            return delegate.commentPresence(entity);
        }

        @Override
        public java.util.List<ExternalComment> listComments(String entityId) {
            return delegate.listComments(entityId);
        }

        @Override
        public ExternalComment addComment(String entityId, CommentDraft draft) {
            return delegate.addComment(entityId, draft);
        }

        List<EntityPatch> patchesReceived() {
            return delegate.patchesReceived();
        }
    }

    /**
     * A receiving system that keeps what it is given in a shape of its own — the
     * commonest reason a mapping does not round-trip, and the case APL-6 is
     * about.
     */
    private static final class NormalizingConnector extends DelegatingConnector {

        NormalizingConnector(InMemoryConnector delegate) {
            super(delegate);
        }

        @Override
        public void update(String id, EntityPatch patch) {
            delegate.update(id, patch);
            trimStoredText(id);
        }

        @Override
        public String create(EntityDraft draft) {
            String id = delegate.create(draft);
            trimStoredText(id);
            return id;
        }

        private void trimStoredText(String id) {
            ExternalEntity stored = delegate.get(id).orElseThrow();
            ObjectNode trimmed = ((ObjectNode) stored.nativePayload()).deepCopy();
            trimmed.fieldNames().forEachRemaining(field -> {
                JsonNode value = trimmed.get(field);
                if (value.isTextual()) {
                    trimmed.put(field, value.asText().trim());
                }
            });
            delegate.seed(id, stored.updatedAt(), trimmed);
        }
    }

    /**
     * A receiving system that refuses one record's write permanently — a work
     * item type's rules, or a native name it does not have.
     */
    private static final class RefusingConnector extends DelegatingConnector {

        private final java.util.function.Function<String, RuntimeException> refusal;
        private boolean refusing;

        RefusingConnector(InMemoryConnector delegate, RuntimeException refusal) {
            this(delegate, id -> refusal);
        }

        /** A refusal worded about the record it refused, as a real system's is. */
        RefusingConnector(InMemoryConnector delegate,
                java.util.function.Function<String, RuntimeException> refusal) {
            super(delegate);
            this.refusal = refusal;
        }

        /** After the pair exists, so the load is not what falls over. */
        void startRefusing() {
            refusing = true;
        }

        @Override
        public void update(String id, EntityPatch patch) {
            if (refusing) {
                throw refusal.apply(id);
            }
            delegate.update(id, patch);
        }
    }

    /** A receiving system whose read of a just-written record comes back empty. */
    private static final class DisappearingConnector extends DelegatingConnector {

        private boolean hideAfterWrite;
        private String hidden;

        DisappearingConnector(InMemoryConnector delegate) {
            super(delegate);
        }

        void hideAfterTheNextWrite() {
            hideAfterWrite = true;
        }

        @Override
        public void update(String id, EntityPatch patch) {
            delegate.update(id, patch);
            if (hideAfterWrite) {
                hidden = id;
            }
        }

        @Override
        public Optional<ExternalEntity> get(String id) {
            return id.equals(hidden) ? Optional.empty() : delegate.get(id);
        }
    }

    /** A receiving system that counts what it was asked for. */
    private static final class CountingConnector extends DelegatingConnector {

        private int reads;

        CountingConnector(InMemoryConnector delegate) {
            super(delegate);
        }

        void resetReads() {
            reads = 0;
        }

        int reads() {
            return reads;
        }

        @Override
        public Optional<ExternalEntity> get(String id) {
            reads++;
            return delegate.get(id);
        }
    }

    private static JsonNode payload(String summary, String state) {
        return payload(summary, state, "core");
    }

    private static JsonNode payload(String summary, String state, String component) {
        return read("""
                {"summary": "%s", "state": "%s", "component": "%s"}"""
                .formatted(summary, state, component));
    }

    private UUID flow() {
        return flow("");
    }

    /** The same flow, with whatever else the selection declares beside its mappings. */
    private UUID flow(String extraSelectionSections) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(FLOW_DOCUMENT.formatted(extraSelectionSections)), 0);
        return flowId;
    }

    /** The same document, saved again with the own side declared {@code polled: false}. */
    private void stopPollingTheOwnSide(UUID flowId) {
        configs.save(dsl(), flowId, read(FLOW_DOCUMENT.formatted("")
                        .replace("\"own\": true}", "\"own\": true, \"polled\": false}")),
                configs.versionOf(dsl(), flowId).orElseThrow());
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
                                "product": [{"nativeField": "component", "expression": "$"}]}}}%s}}}""";

    /**
     * The shape every flow in this repository has: the external side declares
     * fields the own side does not map at all — a stamp the system moves on
     * every edit — and the own side has no write section for them.
     */
    private static final String ONE_SIDED_FIELD_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"},
                                      "changedDate": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "changedDate": [{"nativeField": "changedDate",
                                                "expression": "changedDate"}]}}}}}}""";

    /** Both sides read both fields; the own side writes only one of them. */
    private static final String HALF_WRITABLE_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "status": [{"nativeField": "phase", "expression": "phase"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "status": [{"nativeField": "state", "expression": "state"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "status": [{"nativeField": "state", "expression": "$"}]}}}}}}""";

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
