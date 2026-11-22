package org.tasksyncronizer.core.deletions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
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
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.orchestration.FlowRepository;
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

/**
 * Tasks 7.1–7.3: three different events look like "a field was deleted", and
 * each is handled by something else (D74, DEL-5).
 *
 * <p>The three are a user clearing a value, a field the record does not carry,
 * and a record missing from a listing — and the reason they are written out
 * together is that the platform has exactly one way of finding out about each,
 * and they are not interchangeable. Confusing the first two carries an
 * erasure that nobody asked for; confusing either with the third erases a
 * record on the strength of a page that did not mention it.
 *
 * <p>Nothing here is new mechanism. These are the assertions that keep the
 * existing three from being collapsed into one by a later edit, in the one place
 * a reader would look for the distinction.
 */
class ThreeMeaningsOfADeletedFieldTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("DEL-5.1: a user clearing a value is an ordinary field change")
    void clearingAValueIsAnOrdinaryFieldChangeAndNotADeletion() {
        Fixture fixture = new Fixture();
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        // Emptied on the external side, the record itself untouched.
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue", ""));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.own.get(ownId))
                .as("the cleared value travels as any other value would — through the three-way"
                        + " comparison (APL-1), never through the mechanics of a deletion")
                .hasValueSatisfying(record ->
                        assertThat(record.nativePayload().path("phase").asText()).isEmpty());
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("DEL-5.2: a field the record does not carry produces nothing, and is not a deletion")
    void aFieldTheRecordDoesNotCarryIsNotEvidenceOfADeletion() {
        Fixture fixture = new Fixture();
        fixture.load("EXT-1");

        // The native field is simply not in this record's payload. The read
        // expression produces nothing, so no canonical value is produced either
        // (MAP-12) — and there is no schema anywhere in this platform that could
        // say whether the field left the system or was never on this record
        // (D9, D10 withdrawn).
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "an issue"}"""));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("nothing about the entity's existence follows from a field that is not there")
                .isEqualTo(PairState.SYNCED);
        assertThat(pairs.find(dsl(), fixture.pairOf("EXT-1").id()))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isNotEqualTo(PairState.DELETED));
    }

    @Test
    @DisplayName("DEL-5.3, DEL-1.2: a record absent from a listing starts no deletion")
    void aRecordAbsentFromAListingStartsNoDeletion() {
        // The regression this guards is the cheapest wrong implementation there
        // is: "it was in the last page and is not in this one, so it is gone".
        // A listing is a filtered, paged, eventually consistent answer, and a
        // deletion is concluded only from asking that system about that record
        // (D22, D74).
        Fixture fixture = new Fixture();
        fixture.load("EXT-1");
        fixture.external.hideFromListings("EXT-1");

        assertThat(fixture.external.listIds(
                org.tasksyncronizer.core.connector.ScopeDescriptor.everything(),
                java.util.Optional.empty()).items())
                .as("the premise: this system no longer names the record in a listing")
                .doesNotContain("EXT-1");
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("DEL-15: a link pointing at the pair being deleted neither blocks nor cascades")
    void aLinkPointingAtTheDeletedPairDoesNotHoldTheDeletionUp() {
        // Stated as a test rather than left to be noticed: until `link-cascade`
        // lands the observable behaviour is D24's `orphan` policy minus the
        // notification, and such a link does not point into nothing — it points
        // at a tombstone, by which it is visible that the record is gone.
        Fixture fixture = new Fixture();
        fixture.load("EXT-1");
        fixture.load("EXT-2");
        EntityPair referring = fixture.pairOf("EXT-1");
        EntityPair referred = fixture.pairOf("EXT-2");
        dsl().execute("update entity_pair set links = ?::jsonb where id = ?",
                "{\"parent\": [\"" + referred.id() + "\"]}", referring.id());

        lifecycle.markDeleted(dsl(), referred.id());

        assertThat(pairs.find(dsl(), referred.id()))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.DELETED));
        assertThat(pairs.find(dsl(), referring.id()))
                .as("no cascade: the referring pair is untouched")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.SYNCED));
        assertThat(raised)
                .as("and no notification, which would need the reverse lookup the schema does not"
                        + " have — the very reason the cascade is a change of its own")
                .isEmpty();
    }

    private final class Fixture {

        private final UUID flowId = newFlow();
        private final InMemoryConnector own = InMemoryConnector.builder().build();
        private final InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"))
                .seed("EXT-2", NOON, payload("a parent", "open"));
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;

        Fixture() {
            configs.save(dsl(), flowId, read(FLOW_DOCUMENT), 0);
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
                    new PendingOperations(), new ReconciledDeletions(
                            new ReconciliationPassRepository(), pairs),
                    Clock.fixed(NOON, ZoneOffset.UTC));
        }

        void load(String externalId) {
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
            raised.clear();
        }

        void applyFrom(SideLabel side, String id) {
            InMemoryConnector source = side == SideLabel.A ? own : external;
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
    }

    private static final String FLOW_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "deletions": {"transferDeletions": true},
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
                                "status": [{"nativeField": "state", "expression": "$"}]}}}}}}""";

    private static JsonNode payload(String summary, String state) {
        return read("""
                {"summary": "%s", "state": "%s"}""".formatted(summary, state));
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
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
