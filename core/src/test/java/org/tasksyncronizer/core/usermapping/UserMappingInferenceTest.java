package org.tasksyncronizer.core.usermapping;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 3.3, 3.8, 3.9, 3.14 / UM-6.1, UM-10, UM-13. Inference over two imported
 * directories: equal normalized values of one kind are one person, a re-run
 * over unchanged data is a no-op, and a run is confined to the two catalogues
 * it was given.
 */
class UserMappingInferenceTest extends AbstractFlowConfigPostgresTest {

    private static final String SFERA = "sferaTasks";
    private static final String TFS = "msTfs";
    private static final String THIRD = "someTracker";

    private MovingClock clock;
    private UserMappingService service;
    private UserMappingRepository repository;
    private DSLContext dsl;

    @BeforeEach
    void freshRegistry() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        dsl.execute("delete from user_mapping");
        repository = new UserMappingRepository();
        clock = new MovingClock();
        service = new UserMappingService(dsl, repository, new UserRegistryCache(repository), clock);
    }

    @Test
    void twoDirectoriesAgreeingOnAnEmailDescribeOnePerson() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.EMAIL, "Ivan.Ivanov@Example.com",
                UserMatchType.LOGIN, "iivanov")));
        importOf(TFS, record("t-1", Map.of(UserMatchType.EMAIL, "ivan.ivanov@example.com",
                UserMatchType.LOGIN, "CORP\\ivanov")));

        UserMappingInferenceResult result = service.infer(SFERA, TFS);

        assertThat(result.identitiesLinked()).isEqualTo(1);
        assertThat(result.incidents()).isEmpty();

        UUID identity = identity(SFERA, UserMatchType.EMAIL, "ivan.ivanov@example.com");
        assertThat(identity(TFS, UserMatchType.EMAIL, "ivan.ivanov@example.com")).isEqualTo(identity);
        assertThat(repository.findIdentifier(dsl, identity, TFS, UserMatchType.LOGIN))
                .as("the write channel of a flow into TFS now has an identifier to send")
                .contains("CORP\\ivanov");
        assertThat(repository.findByIdentity(dsl, identity))
                .as("the person's four rows — two systems, two kinds each")
                .hasSize(4)
                .allSatisfy(row -> assertThat(row.source()).isEqualTo(UserMappingSource.AUTO));
    }

    @Test
    void directoriesThatShareNoIdentifierStayTwoPeople() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")));
        importOf(TFS, record("t-1", Map.of(UserMatchType.EMAIL, "i.ivanov@corp.example.com")));

        assertThat(service.infer(SFERA, TFS).identitiesLinked()).isZero();

        assertThat(identity(SFERA, UserMatchType.EMAIL, "ivanov@example.com"))
                .isNotEqualTo(identity(TFS, UserMatchType.EMAIL, "i.ivanov@corp.example.com"));
    }

    @Test
    void aPersonOnlyOneSystemKnowsStillResolvesForward() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.EMAIL, "onlyhere@example.com")));
        importOf(TFS, record("t-1", Map.of(UserMatchType.EMAIL, "someone.else@example.com")));
        service.infer(SFERA, TFS);

        UUID identity = identity(SFERA, UserMatchType.EMAIL, "onlyhere@example.com");

        assertThat(repository.findIdentifier(dsl, identity, TFS, UserMatchType.EMAIL))
                .as("nothing to write into the other system — the field's policy takes over (UM-7.1)")
                .isEmpty();
    }

    @Test
    void aSecondRunOverUnchangedDataWritesNothingAtAll() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")));
        importOf(TFS, record("t-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")));
        service.infer(SFERA, TFS);
        List<String> after = dump();

        clock.advance(Duration.ofMinutes(5));
        UserMappingInferenceResult second = service.infer(SFERA, TFS);

        assertThat(second.identitiesLinked()).isZero();
        assertThat(dump())
                .as("an established mapping keeps its identity key; a re-run learns nothing and writes nothing")
                .isEqualTo(after);
    }

    /**
     * Task 3.14 / UM-13.1. Inference joins the two catalogues it is handed and
     * enumerates no third one, so a value shared by two systems that no flow
     * connects is never even compared.
     *
     * <p>What this deliberately does <em>not</em> assert is that a person
     * matched to the hub from two different spokes ends up with two keys. The
     * design settles that the other way: the identity key is the platform's and
     * one person has one key across flows, which is what makes a cross-flow
     * lookup (D92) reading a user field out of another flow's snapshot see the
     * same value. Pairwise-ness bounds what is <em>compared</em>, not what is
     * stored.
     */
    @Test
    void inferenceComparesOnlyTheTwoCataloguesItIsGiven() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com",
                UserMatchType.LOGIN, "shared")));
        importOf(TFS, record("t-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com",
                UserMatchType.LOGIN, "CORP\\ivanov")));
        importOf(THIRD, record("x-1", Map.of(UserMatchType.EMAIL, "someone.else@example.com",
                UserMatchType.LOGIN, "shared")));

        service.infer(SFERA, TFS);
        service.infer(TFS, THIRD);

        UUID sfera = identity(SFERA, UserMatchType.LOGIN, "shared");
        UUID third = identity(THIRD, UserMatchType.LOGIN, "shared");

        assertThat(third)
                .as("the login sferaTasks and someTracker share was never compared: no flow connects them")
                .isNotEqualTo(sfera);
        assertThat(repository.findIdentifier(dsl, sfera, THIRD, UserMatchType.LOGIN)).isEmpty();
    }

    private void importOf(String connector, UserDirectoryRecord... records) {
        service.importDirectory(new UserDirectorySnapshot(connector, List.of(records)));
    }

    private static UserDirectoryRecord record(String reference, Map<UserMatchType, String> identifiers) {
        return new UserDirectoryRecord(reference, identifiers);
    }

    private UUID identity(String connector, UserMatchType matchType, String normalized) {
        Optional<UUID> found = repository.findIdentity(dsl, connector, matchType, normalized);
        assertThat(found).as("identity of %s '%s' in '%s'", matchType, normalized, connector).isPresent();
        return found.orElseThrow();
    }

    private List<String> dump() {
        return dsl.fetch("select identity, connector, match_type, identifier, identifier_normalized,"
                        + " source, created_at, updated_at from user_mapping"
                        + " order by connector, match_type, identifier_normalized")
                .stream()
                .map(Object::toString)
                .toList();
    }
}
