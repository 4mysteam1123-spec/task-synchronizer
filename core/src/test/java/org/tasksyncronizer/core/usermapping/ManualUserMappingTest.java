package org.tasksyncronizer.core.usermapping;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 3.2, 3.4, 3.10, 5.3 / UM-2, UM-3. The whole of D25 seen from the
 * operator's side: a correction made by hand outranks anything inference would
 * conclude, and it survives every later run and every re-import — otherwise
 * every manual fix would carry an undocumented expiry date, and "the analyst
 * removes the root cause" (§6.6) would stop being a response to an incident.
 */
class ManualUserMappingTest extends AbstractFlowConfigPostgresTest {

    private static final String SFERA = "sferaTasks";
    private static final String TFS = "msTfs";
    private static final String THIRD = "someTracker";

    /**
     * Two identities of equal span, spelled out so that which of them the
     * confirmation lands on is a fact of the test: the tie breaks on the
     * smaller key, and {@link UUID#compareTo} compares its longs signed, so
     * both stay in the positive range.
     */
    private static final UUID SURVIVES = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ABSORBED = UUID.fromString("7fffffff-ffff-4fff-8fff-ffffffffffff");

    private static final Instant NOW = Instant.parse("2026-08-27T10:00:00Z");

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
    void confirmingAMappingBindsBothSidesToOneIdentityAndMarksThemConfirmed() {
        UUID identity = service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.LOGIN, "iivanov",
                TFS, UserMatchType.LOGIN, "CORP\\Ivanov"));

        assertThat(repository.findIdentity(dsl, SFERA, UserMatchType.LOGIN, "iivanov")).contains(identity);
        assertThat(repository.findIdentity(dsl, TFS, UserMatchType.LOGIN, "corp\\ivanov")).contains(identity);
        assertThat(repository.findIdentifier(dsl, identity, TFS, UserMatchType.LOGIN))
                .as("the write channel gets the spelling the operator typed, not the compared form")
                .contains("CORP\\Ivanov");
        assertThat(repository.findByIdentity(dsl, identity))
                .allSatisfy(row -> assertThat(row.source()).isEqualTo(UserMappingSource.MANUAL));
    }

    @Test
    void anIdentifierThatNormalizesToNothingIsNotSomethingToConfirm() {
        assertThatThrownBy(() -> service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.EMAIL, "  ",
                TFS, UserMatchType.EMAIL, "ivanov@corp.example.com")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCorrectionOverridesWhatInferenceHadConcluded() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")));
        importOf(TFS,
                record("t-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")),
                record("t-2", Map.of(UserMatchType.EMAIL, "ivan.ivanov@corp.example.com")));
        service.infer(SFERA, TFS);
        UUID inferred = identity(SFERA, UserMatchType.EMAIL, "ivanov@example.com");
        assertThat(repository.findIdentifier(dsl, inferred, TFS, UserMatchType.EMAIL))
                .contains("ivanov@example.com");

        UUID corrected = service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.EMAIL, "ivanov@example.com",
                TFS, UserMatchType.EMAIL, "ivan.ivanov@corp.example.com"));

        assertThat(repository.findIdentifier(dsl, corrected, TFS, UserMatchType.EMAIL))
                .as("the operator's answer replaced the inferred one")
                .contains("ivan.ivanov@corp.example.com");
        assertThat(repository.findIdentity(dsl, SFERA, UserMatchType.EMAIL, "ivanov@example.com"))
                .contains(corrected);
    }

    @Test
    void arerunOfInferenceLeavesAConfirmedMappingExactlyAsItWas() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")));
        importOf(TFS,
                record("t-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")),
                record("t-2", Map.of(UserMatchType.EMAIL, "ivan.ivanov@corp.example.com")));
        service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.EMAIL, "ivanov@example.com",
                TFS, UserMatchType.EMAIL, "ivan.ivanov@corp.example.com"));
        List<String> confirmed = dumpManual();

        for (int run = 0; run < 3; run++) {
            clock.advance(Duration.ofMinutes(5));
            service.infer(SFERA, TFS);
        }

        assertThat(dumpManual())
                .as("three re-matching runs later, the confirmed rows are byte for byte what they were")
                .isEqualTo(confirmed);
    }

    @Test
    void reimportingTheDirectoryLeavesAConfirmedMappingAlone() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com",
                UserMatchType.LOGIN, "iivanov")));
        service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.EMAIL, "ivan.ivanov@example.com",
                TFS, UserMatchType.EMAIL, "ivanov@corp.example.com"));
        UUID corrected = identity(SFERA, UserMatchType.EMAIL, "ivan.ivanov@example.com");

        clock.advance(Duration.ofMinutes(5));
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("s-2", Map.of(UserMatchType.EMAIL, "someone.new@example.com")))));

        assertThat(repository.findIdentifier(dsl, corrected, SFERA, UserMatchType.EMAIL))
                .as("an import adds and updates, and never rewrites what an operator confirmed (UM-3.2)")
                .contains("ivan.ivanov@example.com");
    }

    @Test
    void anImportDoesNotOverwriteTheConfirmedIdentifierOfAPersonItRecognizes() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.LOGIN, "iivanov",
                UserMatchType.EMAIL, "old@example.com")));
        UUID identity = identity(SFERA, UserMatchType.LOGIN, "iivanov");
        service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.EMAIL, "old@example.com",
                TFS, UserMatchType.EMAIL, "ivanov@corp.example.com"));

        clock.advance(Duration.ofMinutes(5));
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("s-1", Map.of(UserMatchType.LOGIN, "iivanov",
                        UserMatchType.EMAIL, "directory.spelling@example.com")))));

        assertThat(repository.findIdentifier(dsl, identity, SFERA, UserMatchType.EMAIL))
                .as("the import recognized the person by their login and left the confirmed address alone")
                .contains("old@example.com");
        assertThat(repository.findIdentity(dsl, SFERA, UserMatchType.EMAIL, "directory.spelling@example.com"))
                .as("and did not smuggle the directory's spelling in as a second address of the same kind")
                .isEmpty();
    }

    /**
     * Task 3.10. A confirmation is two rows under one identity, and what it
     * bars — the guard an inference run consults — reads the identity. So
     * withdrawing it has to take both: leaving the counterpart standing takes
     * the operator's assertion off one identifier while keeping the person
     * barred from ever being matched again, and nothing anywhere says a second
     * withdrawal is owed.
     */
    @Test
    void withdrawingAConfirmationRemovesItAndLetsInferenceSpeakAgain() {
        importOf(SFERA, record("s-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")));
        importOf(TFS,
                record("t-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")),
                record("t-2", Map.of(UserMatchType.EMAIL, "ivan.ivanov@corp.example.com")));
        service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.EMAIL, "ivanov@example.com",
                TFS, UserMatchType.EMAIL, "ivan.ivanov@corp.example.com"));

        assertThat(service.revoke(SFERA, UserMatchType.EMAIL, "ivanov@example.com"))
                .as("both rows the confirmation wrote are withdrawn, not just the one named")
                .isEqualTo(2);
        assertThat(repository.findIdentity(dsl, SFERA, UserMatchType.EMAIL, "ivanov@example.com")).isEmpty();
        assertThat(dumpManual()).as("nothing is left confirmed for that person").isEmpty();

        assertThat(service.revoke(SFERA, UserMatchType.EMAIL, "ivanov@example.com"))
                .as("withdrawing what is no longer there says so rather than raising")
                .isZero();
    }

    /**
     * The half of the name above that a test asserting only the removed row
     * does not reach: after a withdrawal, a re-matching run has to be able to
     * speak about the address the withdrawn confirmation had claimed.
     */
    @Test
    void aWithdrawnConfirmationStopsBarringTheAddressItHadClaimed() {
        importOf(SFERA,
                record("s-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")),
                record("s-2", Map.of(UserMatchType.EMAIL, "ivan.ivanov@corp.example.com")));
        importOf(TFS, record("t-1", Map.of(UserMatchType.EMAIL, "ivan.ivanov@corp.example.com")));
        service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.EMAIL, "ivanov@example.com",
                TFS, UserMatchType.EMAIL, "ivan.ivanov@corp.example.com"));

        service.revoke(SFERA, UserMatchType.EMAIL, "ivanov@example.com");
        clock.advance(Duration.ofMinutes(5));
        importOf(SFERA,
                record("s-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")),
                record("s-2", Map.of(UserMatchType.EMAIL, "ivan.ivanov@corp.example.com")));
        importOf(TFS, record("t-1", Map.of(UserMatchType.EMAIL, "ivan.ivanov@corp.example.com")));
        service.infer(SFERA, TFS);

        assertThat(identity(TFS, UserMatchType.EMAIL, "ivan.ivanov@corp.example.com"))
                .as("a confirmation half-withdrawn would still bar this identity from every merge,"
                        + " for ever, with nothing to say a second withdrawal was owed (D25)")
                .isEqualTo(identity(SFERA, UserMatchType.EMAIL, "ivan.ivanov@corp.example.com"));
    }

    /**
     * Task 3.4 / D25. Joining two identities has to resolve the slots they both
     * fill, and an operator's answer is never the one that goes — not even when
     * it sits on the identity being absorbed and the one being kept holds
     * nothing better than an inference in that slot.
     */
    @Test
    void amergeKeepsTheConfirmedRowOverTheInferredOneItCollidesWith() {
        row(ABSORBED, SFERA, UserMatchType.EMAIL, "a@example.com", UserMappingSource.AUTO);
        row(ABSORBED, THIRD, UserMatchType.LOGIN, "ivanov", UserMappingSource.MANUAL);
        row(SURVIVES, TFS, UserMatchType.EMAIL, "b@example.com", UserMappingSource.AUTO);
        row(SURVIVES, THIRD, UserMatchType.LOGIN, "i.ivanov", UserMappingSource.AUTO);

        service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.EMAIL, "a@example.com",
                TFS, UserMatchType.EMAIL, "b@example.com"));

        assertThat(repository.findByIdentifier(dsl, THIRD, UserMatchType.LOGIN, "ivanov"))
                .as("the confirmed login the operator asserted months ago survived the merge and"
                        + " moved to the identity being kept")
                .hasValueSatisfying(kept -> {
                    assertThat(kept.source()).isEqualTo(UserMappingSource.MANUAL);
                    assertThat(kept.identity()).isEqualTo(SURVIVES);
                });
        assertThat(repository.findIdentity(dsl, THIRD, UserMatchType.LOGIN, "i.ivanov"))
                .as("and the inferred one that occupied the same slot is what gave way")
                .isEmpty();
    }

    /**
     * Two confirmed rows in one slot is the one case D25 gives no rule for:
     * both were asserted by an operator and neither is the one this
     * confirmation corrects. Refused whole, and before anything is written —
     * this is not one transaction, so a refusal halfway would leave the
     * registry in a state nobody asked for.
     */
    @Test
    void aConfirmationThatWouldHaveToDiscardOneOfTwoConfirmedRowsIsRefusedIntact() {
        row(ABSORBED, SFERA, UserMatchType.EMAIL, "a@example.com", UserMappingSource.AUTO);
        row(ABSORBED, THIRD, UserMatchType.LOGIN, "ivanov", UserMappingSource.MANUAL);
        row(SURVIVES, TFS, UserMatchType.EMAIL, "b@example.com", UserMappingSource.AUTO);
        row(SURVIVES, THIRD, UserMatchType.LOGIN, "i.ivanov", UserMappingSource.MANUAL);
        List<String> before = dumpEverything();

        assertThatThrownBy(() -> service.confirm(new UserMappingConfirmation(
                SFERA, UserMatchType.EMAIL, "a@example.com",
                TFS, UserMatchType.EMAIL, "b@example.com")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ivanov")
                .hasMessageContaining("i.ivanov");

        assertThat(dumpEverything())
                .as("refused before the first write, so the operator retries after withdrawing one"
                        + " of the two rather than finding the registry half-changed")
                .isEqualTo(before);
    }

    private void row(
            UUID identity, String connector, UserMatchType matchType, String identifier,
            UserMappingSource source) {
        repository.insert(dsl, UserMappingRow.of(identity, connector, matchType, identifier, source), NOW);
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

    private List<String> dumpEverything() {
        return dsl.fetch("select identity, connector, match_type, identifier, identifier_normalized,"
                        + " source from user_mapping order by connector, match_type, identifier_normalized")
                .stream()
                .map(Object::toString)
                .toList();
    }

    private List<String> dumpManual() {
        return dsl.fetch("select identity, connector, match_type, identifier, identifier_normalized,"
                        + " source, created_at, updated_at from user_mapping where source = 'MANUAL'"
                        + " order by connector, match_type, identifier_normalized")
                .stream()
                .map(Object::toString)
                .toList();
    }
}
