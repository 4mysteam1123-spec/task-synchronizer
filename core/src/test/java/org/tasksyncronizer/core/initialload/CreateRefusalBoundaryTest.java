package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CreateRefusedException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.FieldRefusedException;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * IL-8's third outcome of {@code create}: the receiving system refused, the
 * connector said so by name, and nothing was created (D149, issue #85).
 *
 * <p>Before this boundary the refusal left {@code LoadMatcher} unclassified:
 * the batch fell over, the retry re-read the page, found the pair reserved with
 * no counterpart and raised {@code CREATE_UNCONFIRMED} — the wrong cause, with
 * the right one only in the log, and the record never created by anything.
 */
class CreateRefusalBoundaryTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final String REFUSAL_TEXT = "Area must be defined for status model determination";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(Instant.parse("2026-09-25T10:00:00Z"), ZoneOffset.UTC),
            org.tasksyncronizer.core.pair.DeferredOperations.unavailable());
    private final List<RaisedIncident> incidents = new ArrayList<>();

    @Test
    @DisplayName("IL-8.5: a named refusal parks the pair in ERROR, marked, with CREATE_REFUSED — and the batch goes on")
    void aNamedRefusalParksThePair() {
        UUID flowId = flowSyncing();

        matcherRefusing(new CreateRefusedException("POST /api/v1/entities returned 400: " + REFUSAL_TEXT))
                .accept(record(flowId, "3558"), dsl());

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "3558").orElseThrow();
        assertThat(pair.state()).isEqualTo(PairState.ERROR);
        assertThat(pairs.createPermittedAt(dsl(), pair.id())).isPresent();
        assertThat(incidents).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.CREATE_REFUSED);
            assertThat(incident.pairId()).isEqualTo(pair.id());
            assertThat(incident.detail().fields())
                    .containsEntry("errorType", "CreateRefusedException")
                    .containsEntry("side", "A");
            assertThat(incident.detail().canonicalJson())
                    .as("the system's own words make every record a cause of its own (RR-7.4, OPS-25)")
                    .doesNotContain(REFUSAL_TEXT);
        });
    }

    @Test
    @DisplayName("IL-8.5: the page re-read after a refusal raises no CREATE_UNCONFIRMED")
    void theRereadPageRaisesNoUnconfirmedCreation() {
        UUID flowId = flowSyncing();
        matcherRefusing(new CreateRefusedException("400")).accept(record(flowId, "3558"), dsl());
        incidents.clear();

        matcherRefusing(new CreateRefusedException("400")).accept(record(flowId, "3558"), dsl());

        assertThat(incidents)
                .as("nothing about this pair is unconfirmed: the system said no")
                .noneMatch(incident -> incident.classifier() == IncidentClassifier.CREATE_UNCONFIRMED);
    }

    @Test
    @DisplayName("OPS-25.3: a field refusal on creation is FIELD_MISSING on the pair, naming the field")
    void aFieldRefusalIsFieldMissingOnThePair() {
        UUID flowId = flowSyncing();

        matcherRefusing(new FieldRefusedException("garbageField", "no such field"))
                .accept(record(flowId, "3558"), dsl());

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "3558").orElseThrow();
        assertThat(pair.state()).isEqualTo(PairState.ERROR);
        assertThat(pairs.createPermittedAt(dsl(), pair.id())).isPresent();
        assertThat(incidents).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.FIELD_MISSING);
            assertThat(incident.pairId()).isEqualTo(pair.id());
            assertThat(incident.detail().fields()).containsEntry("nativeField", "garbageField");
        });
    }

    @Test
    @DisplayName("IL-8.5: a refusal on rights is PERMISSION_DENIED on the pair, in APL-9's form")
    void aPermissionRefusalIsOnThePair() {
        UUID flowId = flowSyncing();

        matcherRefusing(new PermissionDeniedException("403")).accept(record(flowId, "3558"), dsl());

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "3558").orElseThrow();
        assertThat(pair.state()).isEqualTo(PairState.ERROR);
        assertThat(incidents).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.PERMISSION_DENIED);
            assertThat(incident.pairId()).isEqualTo(pair.id());
        });
    }

    @Test
    @DisplayName("IL-8.6: a refusal by credentials releases the reservation and travels on")
    void aCredentialRefusalReleasesTheReservation() {
        UUID flowId = flowSyncing();

        assertThatThrownBy(() -> matcherRefusing(new CredentialRefusedException("401"))
                .accept(record(flowId, "3558"), dsl()))
                .as("about the account, not the record: the job's boundary files it against the flow")
                .isInstanceOf(CredentialRefusedException.class);

        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "3558")).isEmpty();
        assertThat(incidents).isEmpty();
    }

    @Test
    @DisplayName("IL-8.2: an unnamed refusal leaves the reservation as it was and travels on")
    void anUnnamedRefusalIsTheUncertaintyItWas() {
        UUID flowId = flowSyncing();

        assertThatThrownBy(() -> matcherRefusing(new ConnectorException("accepted, but no number"))
                .accept(record(flowId, "3558"), dsl()))
                .isInstanceOf(ConnectorException.class);

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "3558").orElseThrow();
        assertThat(pair.state()).isEqualTo(PairState.PENDING);
        assertThat(pairs.createPermittedAt(dsl(), pair.id()))
                .as("the record may be there; a permit would let it be created a second time")
                .isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.MethodSource("failuresBeforeAnythingWasWritten")
    @DisplayName("PAIR-25.8: on a kept reservation, a create never issued or refused by credentials gives the permit back")
    void aKeptReservationGetsItsPermitBack(RuntimeException failure) {
        UUID flowId = flowSyncing();
        EntityPair reserved = lifecycle.createPending(dsl(),
                new org.tasksyncronizer.core.pair.EntityPairIdentity(flowId, TASK, null, "3558"));

        assertThatThrownBy(() -> matcherRefusing(failure).accept(record(flowId, "3558"), dsl()))
                .as("it travels on: to the batch's tiers, or to the job's boundary")
                .isSameAs(failure);

        assertThat(pairs.find(dsl(), reserved.id()))
                .as("the reservation is owed this record and is kept")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.PENDING));
        assertThat(pairs.createPermittedAt(dsl(), reserved.id()))
                .as("nothing was written, and that is known")
                .isPresent();
        assertThat(incidents).isEmpty();
    }

    static java.util.stream.Stream<RuntimeException> failuresBeforeAnythingWasWritten() {
        return java.util.stream.Stream.of(
                new CounterpartNotAttemptedException("rate limited",
                        new org.tasksyncronizer.core.connector.TransientConnectorException("429")),
                new CredentialRefusedException("401"));
    }

    @Test
    @DisplayName("PAIR-25.4 / IL-21.7: on a kept reservation, an unnamed outcome keeps no permit and is said out loud")
    void aKeptReservationWithAnUnnamedOutcomeIsUnconfirmed() {
        UUID flowId = flowSyncing();
        EntityPair reserved = lifecycle.createPending(dsl(),
                new org.tasksyncronizer.core.pair.EntityPairIdentity(flowId, TASK, null, "3558"));

        matcherRefusing(new ConnectorException("accepted, but no number")).accept(record(flowId, "3558"), dsl());

        assertThat(pairs.find(dsl(), reserved.id()).orElseThrow().state()).isEqualTo(PairState.PENDING);
        assertThat(pairs.createPermittedAt(dsl(), reserved.id())).isEmpty();
        assertThat(incidents).extracting(RaisedIncident::classifier)
                .containsExactly(IncidentClassifier.CREATE_UNCONFIRMED);
    }

    @Test
    @DisplayName("OPS-25.2: refusals of one type with different texts are one cause across records")
    void refusalsOfOneTypeAreOneCause() {
        UUID flowId = flowSyncing();
        for (int i = 0; i < 40; i++) {
            String text = i % 2 == 0 ? REFUSAL_TEXT : "Validation failed for VmEntity " + i;
            matcherRefusing(new CreateRefusedException("400: " + text)).accept(record(flowId, "R-" + i), dsl());
        }

        assertThat(incidents).hasSize(40);
        assertThat(incidents)
                .as("the threshold counts distinct pairs within a fingerprint (OPS-11); a fingerprint per"
                        + " record would keep it from ever firing")
                .extracting(incident -> incident.detail().fingerprint())
                .containsOnly(incidents.get(0).detail().fingerprint());
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.MethodSource("refusalsOfAReplayedUpdate")
    @DisplayName("D86: a refusal of the replay after the create is not a refused creation, and travels as it is")
    void aRefusalAfterTheCounterpartIsRecordedIsNotARefusedCreation(RuntimeException refusal) {
        UUID flowId = flowSyncing();
        LoadMatcher matcher = new LoadMatcher(configs, lifecycle, pairs,
                (record, pairId, recorder, context) -> {
                    // The create was taken; a later revision's update was not.
                    recorder.created("A-1");
                    throw refusal;
                },
                (ctx, incident) -> incidents.add(incident));

        assertThatThrownBy(() -> matcher.accept(record(flowId, "3558"), dsl()))
                .as("classified as a refused creation, it would try to mark a pair that names its counterpart")
                .isSameAs(refusal);

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "3558").orElseThrow();
        assertThat(pair.identity().idOn(SideLabel.A)).isEqualTo("A-1");
        assertThat(pair.state()).isEqualTo(PairState.PENDING);
        assertThat(pairs.createPermittedAt(dsl(), pair.id())).isEmpty();
        assertThat(incidents).isEmpty();
    }

    static java.util.stream.Stream<RuntimeException> refusalsOfAReplayedUpdate() {
        return java.util.stream.Stream.of(
                new FieldRefusedException("garbageField", "no such field"),
                new PermissionDeniedException("403"),
                new CreateRefusedException("400"),
                new CredentialRefusedException("401"));
    }

    private LoadMatcher matcherRefusing(RuntimeException refusal) {
        return new LoadMatcher(configs, lifecycle, pairs,
                (record, pairId, recorder, context) -> {
                    throw refusal;
                },
                (ctx, incident) -> incidents.add(incident));
    }

    private UUID flowSyncing() {
        UUID flowId = newFlow();
        try {
            configs.save(dsl(), flowId, MAPPER.readTree("""
                    {"sides": {"A": {"connector": "own-system", "own": true},
                               "B": {"connector": "jira"}},
                     "selections": {"task": {}}}"""), 0);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return flowId;
    }

    private static LoadedRecord record(UUID flowId, String id) {
        var payload = MAPPER.createObjectNode().put("state", "draft");
        return new LoadedRecord(flowId, TASK, SideLabel.B,
                new ExternalEntity(id, Instant.parse("2026-01-01T00:00:00Z"), false, payload));
    }
}
