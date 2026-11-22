package org.tasksyncronizer.core.usermapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 4.7 / UM-7.2, UM-8.1. Two facts about which records a resolve looks in,
 * asserted through the factory the call sites use rather than through the
 * repository underneath it.
 *
 * <p>The registry is keyed by the connector, not the flow: two flows declaring
 * a side served by one connector see one mapping, or an operator confirms the
 * same person once per flow that touches them and the confirmations drift. And
 * an identifier is looked for in the records of the system it was read from —
 * "ivanov" in one system is nobody in another, and matching across would attach
 * a person's work to a namesake.
 */
class RegistryIsSharedPerConnectorTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String OWN_AND_TFS = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}}}""";

    /** A second flow over the same own system, with the sides the other way round. */
    private static final String TRACKER_AND_OWN = """
            {"sides": {"A": {"connector": "someTracker"},
                       "B": {"connector": "sferaTasks", "own": true}},
             "selections": {"defect": {}}}""";

    /**
     * Two identities to merge, with fixed keys: the tie between two identities
     * spanning as many systems as each other breaks on the smaller key, so
     * spelling them out is what makes which one survives a fact of the test
     * rather than of {@link UUID#randomUUID()}. Both halves stay inside the
     * positive range, because {@link UUID#compareTo} compares its two longs
     * signed and a leading {@code f} would sort first.
     */
    private static final UUID SURVIVES = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ABSORBED = UUID.fromString("7fffffff-ffff-4fff-8fff-ffffffffffff");

    private static final Instant NOW = Instant.parse("2026-08-27T10:00:00Z");

    private UserMappingService service;
    private UserMappingRepository repository;
    private UserIdentityResolvers resolvers;
    private DSLContext dsl;

    @BeforeEach
    void freshRegistry() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        dsl.execute("delete from user_mapping");
        repository = new UserMappingRepository();
        UserRegistryCache cache = new UserRegistryCache(repository);
        service = new UserMappingService(dsl, repository, cache, Clock.systemUTC());
        resolvers = new RegistryUserIdentityResolvers(cache);
    }

    @Test
    void twoFlowsOverOneConnectorResolveOutOfTheSameRecords() {
        UUID identity = service.confirm(new UserMappingConfirmation(
                "sferaTasks", UserMatchType.LOGIN, "iivanov",
                "msTfs", UserMatchType.LOGIN, "CORP\\ivanov"));

        DSLContext firstPass = DSL.using(dataSource(), SQLDialect.POSTGRES);
        DSLContext secondPass = DSL.using(dataSource(), SQLDialect.POSTGRES);

        assertThat(resolvers.forSide(firstPass, envelope(OWN_AND_TFS), SideLabel.A)
                .resolve("iivanov", "login"))
                .contains(identity.toString());
        assertThat(resolvers.forSide(secondPass, envelope(TRACKER_AND_OWN), SideLabel.B)
                .resolve("iivanov", "login"))
                .as("the other flow names the same connector, so it sees the same confirmation")
                .contains(identity.toString());
    }

    @Test
    void anIdentifierRecordedForOneSystemDoesNotAnswerForTheOther() {
        service.importDirectory(new UserDirectorySnapshot("sferaTasks", List.of(
                new UserDirectoryRecord("u-1", Map.of(UserMatchType.LOGIN, "ivanov")))));

        DSLContext pass = DSL.using(dataSource(), SQLDialect.POSTGRES);
        FlowConfigEnvelope flow = envelope(OWN_AND_TFS);

        assertThat(resolvers.forSide(pass, flow, SideLabel.A).resolve("ivanov", "login")).isPresent();
        assertThat(resolvers.forSide(pass, flow, SideLabel.B).resolve("ivanov", "login"))
                .as("side B is msTfs, which has no such record — the field's policy takes over (D26)")
                .isEmpty();
    }

    @Test
    void bothChannelsOfOneFieldGoThroughTheSameBoundResolver() {
        UUID identity = service.confirm(new UserMappingConfirmation(
                "sferaTasks", UserMatchType.EMAIL, "Ivanov@Example.com",
                "msTfs", UserMatchType.EMAIL, "ivanov@corp.example.com"));

        DSLContext pass = DSL.using(dataSource(), SQLDialect.POSTGRES);
        var own = resolvers.forSide(pass, envelope(OWN_AND_TFS), SideLabel.A);

        assertThat(own.resolve("ivanov@example.com", "email")).contains(identity.toString());
        assertThat(own.toNative(identity.toString(), "email"))
                .as("the write channel of that same side gets that same system's spelling back")
                .contains("Ivanov@Example.com");
    }

    /**
     * Merging two identities moves the rows of <em>every</em> system that knew
     * the absorbed one — the update is keyed on the identity alone — so every
     * one of them has to be refreshed, not just the two the operator named.
     *
     * <p>What a system left unrefreshed does is not a stale reading: its cached
     * rows point at an identity that no longer exists. A flow over that system
     * canonizes its people to a dead key, the other side's write channel
     * answers empty for every one of them, and the field's {@code onUnmapped}
     * policy (D26) fires across the whole volume — writing a default assignee
     * over every record under the policy that substitutes one. The dead key is
     * in the snapshot of every pair referencing the person by then, which is
     * exactly what UM-10 exists to prevent.
     */
    @Test
    void confirmingRefreshesEverySystemWhoseRowsTheMergeMoved() {
        row(SURVIVES, "sferaTasks", UserMatchType.EMAIL, "a@example.com");
        row(SURVIVES, "msTfs", UserMatchType.LOGIN, "CORP\\keeper");
        row(ABSORBED, "msTfs", UserMatchType.EMAIL, "b@example.com");
        row(ABSORBED, "someTracker", UserMatchType.EMAIL, "c@example.com");

        // A flow over someTracker has already latched that system's rows.
        assertThat(resolveIn(SideLabel.A, TRACKER_AND_OWN, "c@example.com"))
                .contains(ABSORBED.toString());

        service.confirm(new UserMappingConfirmation(
                "sferaTasks", UserMatchType.EMAIL, "a@example.com",
                "msTfs", UserMatchType.EMAIL, "b@example.com"));

        assertThat(repository.findIdentity(dsl, "someTracker", UserMatchType.EMAIL, "c@example.com"))
                .as("the merge moved someTracker's row too — it is keyed on the identity, not the system")
                .contains(SURVIVES);
        assertThat(resolveIn(SideLabel.A, TRACKER_AND_OWN, "c@example.com"))
                .as("someTracker was never named in the confirmation, and still has to be refreshed:"
                        + " otherwise its next pass canonizes this person to an identity nothing holds")
                .contains(SURVIVES.toString());
        assertThat(resolversFor(SideLabel.A, TRACKER_AND_OWN).toNative(SURVIVES.toString(), "email"))
                .as("and the write channel back into someTracker still finds them")
                .contains("c@example.com");
    }

    /** The same for the merge an inference run performs. */
    @Test
    void inferenceRefreshesASystemItDidNotName() {
        row(SURVIVES, "sferaTasks", UserMatchType.LOGIN, "joint");
        row(SURVIVES, "msTfs", UserMatchType.EMAIL, "keeper@example.com");
        row(ABSORBED, "msTfs", UserMatchType.LOGIN, "joint");
        row(ABSORBED, "someTracker", UserMatchType.EMAIL, "c@example.com");

        assertThat(resolveIn(SideLabel.A, TRACKER_AND_OWN, "c@example.com"))
                .contains(ABSORBED.toString());

        assertThat(service.infer("sferaTasks", "msTfs").identitiesLinked()).isEqualTo(1);

        assertThat(repository.findIdentity(dsl, "someTracker", UserMatchType.EMAIL, "c@example.com"))
                .contains(SURVIVES);
        assertThat(resolveIn(SideLabel.A, TRACKER_AND_OWN, "c@example.com"))
                .as("a run over two catalogues still moves the rows of a third system the identity"
                        + " was known to, so that system's cached view is out of date too")
                .contains(SURVIVES.toString());
    }

    private void row(UUID identity, String connector, UserMatchType matchType, String identifier) {
        repository.insert(dsl,
                UserMappingRow.of(identity, connector, matchType, identifier, UserMappingSource.AUTO), NOW);
    }

    /** A fresh pass, which is what makes an invalidation observable at all. */
    private java.util.Optional<String> resolveIn(SideLabel side, String document, String identifier) {
        return resolversFor(side, document).resolve(identifier, "email");
    }

    private org.tasksyncronizer.core.mapping.UserIdentityResolver resolversFor(
            SideLabel side, String document) {
        return resolvers.forSide(DSL.using(dataSource(), SQLDialect.POSTGRES), envelope(document), side);
    }

    private static FlowConfigEnvelope envelope(String document) {
        return FlowConfigEnvelope.of(read(document));
    }

    private static JsonNode read(String document) {
        try {
            return MAPPER.readTree(document);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
