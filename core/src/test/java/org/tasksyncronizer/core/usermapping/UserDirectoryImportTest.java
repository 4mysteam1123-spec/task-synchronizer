package org.tasksyncronizer.core.usermapping;

import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultConfiguration;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 3.1, 3.5–3.7, 3.9, 3.11–3.13 / UM-6, UM-10, UM-12. What importing a
 * directory snapshot does to the registry — and, at least as much of the point,
 * what it refuses to do: it never deletes, never invents a second identity for
 * a record it already knows, and never resolves an ambiguity by picking one of
 * the candidates.
 */
class UserDirectoryImportTest extends AbstractFlowConfigPostgresTest {

    private static final String SFERA = "sferaTasks";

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
    void aRecordsIdentifiersBecomeRowsUnderOneIdentity() {
        UserDirectoryImportResult result = service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "Ivan.Ivanov@Example.com",
                        UserMatchType.LOGIN, "iivanov")))));

        assertThat(result.incidents()).isEmpty();
        assertThat(result.rowsWritten()).isEqualTo(2);

        assertThat(identity(UserMatchType.EMAIL, "ivan.ivanov@example.com"))
                .isEqualTo(identity(UserMatchType.LOGIN, "iivanov"));
    }

    @Test
    void anIdentifierThatNormalizesToNothingIsNotStored() {
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "  ", UserMatchType.LOGIN, "iivanov")),
                record("u-2", Map.of(UserMatchType.EMAIL, "", UserMatchType.LOGIN, "ppetrov")))));

        assertThat(repository.allFor(dsl, SFERA))
                .as("only the two logins; nothing was keyed on an empty address (UM-1.3)")
                .hasSize(2)
                .allSatisfy(row -> assertThat(row.matchType()).isEqualTo(UserMatchType.LOGIN));
        assertThat(identity(UserMatchType.LOGIN, "iivanov"))
                .isNotEqualTo(identity(UserMatchType.LOGIN, "ppetrov"));
    }

    @Test
    void oneNormalizedValueOnTwoRecordsIsReportedAndNotWritten() {
        UserDirectoryImportResult result = service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "Shared@Example.com", UserMatchType.LOGIN, "iivanov")),
                record("u-2", Map.of(UserMatchType.EMAIL, "shared@example.com", UserMatchType.LOGIN, "ppetrov")))));

        assertThat(result.incidents())
                .singleElement()
                .satisfies(incident -> {
                    assertThat(incident.classifier()).isEqualTo(IncidentClassifier.MATCH_AMBIGUOUS);
                    assertThat(incident.detail()).contains("shared@example.com").contains("u-1").contains("u-2");
                });
        assertThat(repository.findIdentity(dsl, SFERA, UserMatchType.EMAIL, "shared@example.com")).isEmpty();
        assertThat(repository.findIdentity(dsl, SFERA, UserMatchType.LOGIN, "iivanov"))
                .as("the unambiguous identifiers of those records are still recorded")
                .isPresent();
    }

    @Test
    void aSecondRunOverUnchangedDataWritesNothingAtAll() {
        UserDirectorySnapshot snapshot = new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com", UserMatchType.LOGIN, "iivanov")),
                record("u-2", Map.of(UserMatchType.EMAIL, "petrov@example.com"))));

        service.importDirectory(snapshot);
        List<String> after = dump();

        clock.advance(Duration.ofMinutes(5));
        UserDirectoryImportResult second = service.importDirectory(snapshot);

        assertThat(second.rowsWritten()).isZero();
        assertThat(second.identitiesCreated()).isZero();
        assertThat(dump())
                .as("an idempotent run leaves the registry byte for byte as it was (UM-10.1)")
                .isEqualTo(after);
    }

    @Test
    void addingRecordsLeavesTheIdentitiesOfTheOldOnesAlone() {
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")))));
        UUID ivanov = identity(UserMatchType.EMAIL, "ivanov@example.com");

        clock.advance(Duration.ofMinutes(5));
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")),
                record("u-2", Map.of(UserMatchType.EMAIL, "petrov@example.com")))));

        assertThat(identity(UserMatchType.EMAIL, "ivanov@example.com")).isEqualTo(ivanov);
        assertThat(identity(UserMatchType.EMAIL, "petrov@example.com")).isNotEqualTo(ivanov);
    }

    @Test
    void aRecordMissingFromTheNewSnapshotKeepsItsRowsAndKeepsResolving() {
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")),
                record("u-2", Map.of(UserMatchType.EMAIL, "petrov@example.com")))));
        UUID petrov = identity(UserMatchType.EMAIL, "petrov@example.com");

        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")))));

        assertThat(repository.findIdentity(dsl, SFERA, UserMatchType.EMAIL, "petrov@example.com"))
                .as("absence from a snapshot means nothing — a partial export must not empty the registry")
                .contains(petrov);
    }

    @Test
    void anIdentifierThatChangedIsReplacedAndTheIdentityStays() {
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "i.ivanov@example.com",
                        UserMatchType.LOGIN, "iivanov")))));
        UUID ivanov = identity(UserMatchType.LOGIN, "iivanov");

        clock.advance(Duration.ofMinutes(5));
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "ivan.ivanov@example.com",
                        UserMatchType.LOGIN, "iivanov")))));

        assertThat(identity(UserMatchType.LOGIN, "iivanov"))
                .as("recognized by the login that did not change (UM-12.2)")
                .isEqualTo(ivanov);
        assertThat(repository.findIdentifier(dsl, ivanov, SFERA, UserMatchType.EMAIL))
                .contains("ivan.ivanov@example.com");
        assertThat(repository.findByIdentity(dsl, ivanov))
                .as("one identifier of a kind per system — the old address was replaced, not added")
                .hasSize(2);
        assertThat(repository.findIdentity(dsl, SFERA, UserMatchType.EMAIL, "i.ivanov@example.com")).isEmpty();
    }

    @Test
    void aRecordMatchingNoKnownIdentifierIsANewPerson() {
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "old@example.com", UserMatchType.LOGIN, "old")))));
        UUID before = identity(UserMatchType.LOGIN, "old");

        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "new@example.com", UserMatchType.LOGIN, "new")))));

        assertThat(identity(UserMatchType.LOGIN, "new"))
                .as("nothing ties the new spelling to the old person; only an operator could (UM-12.3)")
                .isNotEqualTo(before);
        assertThat(repository.findIdentity(dsl, SFERA, UserMatchType.LOGIN, "old")).contains(before);
    }

    @Test
    void aRecordWhoseIdentifiersNameTwoDifferentPeopleIsReportedAndLeftAlone() {
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.EMAIL, "ivanov@example.com")),
                record("u-2", Map.of(UserMatchType.LOGIN, "ppetrov")))));
        UUID ivanov = identity(UserMatchType.EMAIL, "ivanov@example.com");
        UUID petrov = identity(UserMatchType.LOGIN, "ppetrov");

        UserDirectoryImportResult result = service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-3", Map.of(UserMatchType.EMAIL, "ivanov@example.com", UserMatchType.LOGIN, "ppetrov")))));

        assertThat(result.incidents())
                .singleElement()
                .satisfies(incident -> assertThat(incident.classifier()).isEqualTo(IncidentClassifier.MATCH_AMBIGUOUS));
        assertThat(identity(UserMatchType.EMAIL, "ivanov@example.com")).isEqualTo(ivanov);
        assertThat(identity(UserMatchType.LOGIN, "ppetrov")).isEqualTo(petrov);
    }

    /**
     * A directory whose export carries an absent column as {@code null} is the
     * ordinary case, and the record's own contract says such a value is dropped
     * (UM-1.3). It has to be reachable: {@code Map.copyOf} rejects a null
     * value, so a record built the obvious way used to fail on construction —
     * before any of this class could drop anything — and took the whole import
     * down with it.
     */
    @Test
    void anIdentifierThatIsNullIsDroppedRatherThanEndingTheImport() {
        Map<UserMatchType, String> noAddressOnFile = new HashMap<>();
        noAddressOnFile.put(UserMatchType.EMAIL, null);
        noAddressOnFile.put(UserMatchType.LOGIN, "iivanov");

        UserDirectoryImportResult result = service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                new UserDirectoryRecord("u-1", noAddressOnFile),
                record("u-2", Map.of(UserMatchType.LOGIN, "ppetrov")))));

        assertThat(result.rowsWritten()).isEqualTo(2);
        assertThat(repository.allFor(dsl, SFERA))
                .as("the login of each; nothing was keyed on an absent address")
                .hasSize(2)
                .allSatisfy(row -> assertThat(row.matchType()).isEqualTo(UserMatchType.LOGIN));
    }

    /**
     * One matched identifier is enough to recognize a person, and the write
     * then rewrites their others (UM-12.2). That is right when someone's
     * address changed and wrong when two people exchanged theirs, and the two
     * look identical inside a single record — but not across the snapshot: an
     * address that really changed is gone from the export, while one that moved
     * to a colleague is still in it, on their record.
     *
     * <p>Undetected, which of the two people keeps the platform key comes down
     * to the order the records sit in, because the first write destroys the
     * evidence the second would have been caught by. The key is the canonical
     * value in the snapshot of every pair referencing them, so the losing order
     * quietly hands one person's whole history to the other.
     */
    @Test
    void twoRecordsExchangingIdentifiersAreReportedInWhicheverOrderTheyArrive() {
        UserDirectoryRecord swappedOne =
                record("u-1", Map.of(UserMatchType.LOGIN, "l1", UserMatchType.EMAIL, "b@example.com"));
        UserDirectoryRecord swappedTwo =
                record("u-2", Map.of(UserMatchType.LOGIN, "l2", UserMatchType.EMAIL, "a@example.com"));

        assertThat(importedInOrder(List.of(swappedOne, swappedTwo)))
                .isEqualTo(importedInOrder(List.of(swappedTwo, swappedOne)));
    }

    /**
     * @return the registry as the swapped snapshot left it, with the identity
     *         keys rewritten to whether they are the one already on file — the
     *         keys themselves are freshly generated and would differ between
     *         two runs for reasons that have nothing to do with the outcome
     */
    private List<String> importedInOrder(List<UserDirectoryRecord> swapped) {
        dsl.execute("delete from user_mapping");
        service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                record("u-1", Map.of(UserMatchType.LOGIN, "l1", UserMatchType.EMAIL, "a@example.com")))));
        UUID onFile = identity(UserMatchType.LOGIN, "l1");

        UserDirectoryImportResult result =
                service.importDirectory(new UserDirectorySnapshot(SFERA, swapped));

        assertThat(result.incidents())
                .as("the exchange is reported rather than silently applied")
                .isNotEmpty()
                .allSatisfy(incident -> assertThat(incident.classifier()).isEqualTo(IncidentClassifier.MATCH_AMBIGUOUS));
        return repository.allFor(dsl, SFERA).stream()
                .map(row -> row.matchType() + " " + row.identifierNormalized() + " -> "
                        + (row.identity().equals(onFile) ? "the person already on file" : "someone new"))
                .sorted()
                .toList();
    }

    /**
     * An import is deliberately not one transaction and takes no lock, so a
     * concurrent import of the same system — or a re-run started before the
     * first finished — can reach a unique index first. That is a row this run
     * is simply late for, not a reason to end the run: aborting would throw
     * away every incident gathered so far and leave the caller unable to say
     * which records applied.
     */
    @Test
    void aRowAnotherWriterTookFirstIsReportedAndTheImportCarriesOn() throws Exception {
        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch written = new CountDownLatch(1);
        UserMappingService paused = new UserMappingService(
                pausingAfterTheFirstRead(read, written), repository,
                new UserRegistryCache(repository), clock);
        AtomicReference<UserDirectoryImportResult> result = new AtomicReference<>();

        Thread importing = new Thread(() -> result.set(paused.importDirectory(
                new UserDirectorySnapshot(SFERA, List.of(
                        record("u-1", Map.of(UserMatchType.EMAIL, "taken@example.com")),
                        record("u-2", Map.of(UserMatchType.EMAIL, "free@example.com")))))), "import");
        importing.start();
        assertThat(read.await(30, TimeUnit.SECONDS)).as("the import read the system's rows").isTrue();

        UUID otherWriter = UUID.randomUUID();
        repository.insert(dsl, UserMappingRow.of(otherWriter, SFERA, UserMatchType.EMAIL,
                "taken@example.com", UserMappingSource.AUTO), clock.instant());
        written.countDown();
        importing.join();

        assertThat(result.get())
                .as("the run finished and reported, rather than throwing its findings away")
                .isNotNull();
        assertThat(result.get().incidents()).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.MATCH_AMBIGUOUS);
            assertThat(incident.detail()).contains("taken@example.com");
        });
        assertThat(result.get().rowsWritten()).isEqualTo(1);
        assertThat(identity(UserMatchType.EMAIL, "free@example.com"))
                .as("the record after the losing one still applied")
                .isNotEqualTo(otherWriter);
        assertThat(identity(UserMatchType.EMAIL, "taken@example.com")).isEqualTo(otherWriter);
    }

    /** A context that stops once, after its first read, and waits to be let go. */
    private static DSLContext pausingAfterTheFirstRead(CountDownLatch read, CountDownLatch release) {
        AtomicBoolean firstRead = new AtomicBoolean(true);
        return DSL.using(new DefaultConfiguration()
                .set(dataSource())
                .set(SQLDialect.POSTGRES)
                .set(new DefaultExecuteListenerProvider(new ExecuteListener() {
                    @Override
                    public void fetchEnd(ExecuteContext ctx) {
                        if (!firstRead.compareAndSet(true, false)) {
                            return;
                        }
                        read.countDown();
                        try {
                            if (!release.await(30, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("the paused read was never released");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(e);
                        }
                    }
                })));
    }

    private UUID identity(UserMatchType matchType, String normalized) {
        Optional<UUID> found = repository.findIdentity(dsl, SFERA, matchType, normalized);
        assertThat(found).as("identity of %s '%s'", matchType, normalized).isPresent();
        return found.orElseThrow();
    }

    private static UserDirectoryRecord record(String reference, Map<UserMatchType, String> identifiers) {
        return new UserDirectoryRecord(reference, identifiers);
    }

    /** Every column of every row, so "nothing was written" can be asserted rather than inferred. */
    private List<String> dump() {
        return dsl.fetch("select identity, connector, match_type, identifier, identifier_normalized,"
                        + " source, created_at, updated_at from user_mapping"
                        + " order by connector, match_type, identifier_normalized")
                .stream()
                .map(Object::toString)
                .toList();
    }
}
