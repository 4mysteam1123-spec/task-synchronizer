package org.tasksyncronizer.core.usermapping;

import org.jooq.DSLContext;
import org.jooq.exception.IntegrityConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The programmatic entry point to the user identity registry: importing a
 * system's directory snapshot, inferring mappings between two systems'
 * directories, and recording or withdrawing what an operator confirmed by hand.
 *
 * <p>Shaped the way {@code FlowActivation} is, and for the same reason: the
 * operator surface (N8) does not exist yet, so this is a bean called from
 * inside the process — deliberately shaped so a console later stands
 * <em>in front of</em> it rather than beside it. Ambiguities travel out on the
 * result and into the log; no incident store is built here, because
 * {@code operator-console} owns {@code sync_incident} and a second store would
 * be the thing its arrival had to reconcile.
 *
 * <p>Binds its {@link DSLContext} at construction, unlike everything that
 * touches {@code entity_pair}. The registry is not a flow's: it belongs to a
 * system and is shared by every flow whose side names that connector, so its
 * writes deliberately take no flow advisory lock (D34's third stated
 * exception). A write that took one would queue behind that flow's running
 * backfill — which can be minutes — and would still leave the other flows over
 * the same system unsynchronized with it.
 *
 * <p>Not one transaction, also like activation: every operation here is
 * idempotent by construction, so "run it again" is the answer to a partial
 * failure, and a directory of thousands would otherwise be one long-running
 * transaction holding row locks the whole way. Which is why a row this run
 * loses a race on — a concurrent import of the same system reaching one of the
 * two unique indexes first — is reported and stepped over rather than thrown:
 * an import that aborted on its four-thousandth record would take the incidents
 * of the first three thousand nine hundred with it, and leave the caller unable
 * to say what applied.
 */
public final class UserMappingService {

    private static final Logger LOG = LoggerFactory.getLogger(UserMappingService.class);

    private final DSLContext dsl;
    private final UserMappingRepository repository;
    private final UserRegistryCache cache;
    private final Clock clock;

    public UserMappingService(
            DSLContext dsl, UserMappingRepository repository, UserRegistryCache cache, Clock clock) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Merges one system's directory snapshot into the registry: adds what is
     * new, rewrites what changed, and removes nothing (UM-12).
     *
     * <p>Absence from a snapshot means nothing on purpose. The identity key is
     * already inside the snapshots of every pair that references the person, so
     * a deleted row would stop the write channel from finding that system's
     * identifier for all of them at once — and, under a {@code defaultValue}
     * policy, would quietly rewrite a departed colleague to the default across
     * thousands of records in the external system. A partial export (a
     * department filter, a truncated page) is indistinguishable from everyone
     * having vanished, and the second, correct import cannot undo what the
     * field policy already did.
     *
     * <p>Reads this system's rows once and keeps its own index of them in step
     * with what it writes. The alternative — a point query per identifier per
     * record, plus one per recognized person — is some thirty thousand round
     * trips on a directory of ten thousand, for rows that fit in memory and
     * that only this run is writing.
     */
    public UserDirectoryImportResult importDirectory(UserDirectorySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        String connector = snapshot.connector();
        Instant now = clock.instant();

        List<UserMappingIncident> incidents = new ArrayList<>();
        Map<Identifier, List<String>> carriedBy = identifiersOf(snapshot);
        Set<Identifier> ambiguous = ambiguousWithin(snapshot, carriedBy, incidents);
        ConnectorRows rows = ConnectorRows.of(repository.allFor(dsl, connector));

        int rowsWritten = 0;
        int identitiesCreated = 0;

        for (UserDirectoryRecord record : snapshot.records()) {
            Map<UserMatchType, Value> usable = usableIdentifiers(record, ambiguous);
            if (usable.isEmpty()) {
                continue;
            }
            UUID identity;
            switch (rows.recognize(connector, record, usable, incidents)) {
                // Recognized as two different people at once — reported inside
                // and deliberately left alone: writing either answer would
                // merge two people or split one, and neither is recoverable
                // afterwards.
                case Recognition.Ambiguous ignored -> {
                    continue;
                }
                case Recognition.Known known -> {
                    identity = known.identity();
                    if (reassignsAnotherRecordsIdentifier(
                            connector, rows, identity, record, usable, carriedBy, incidents)) {
                        continue;
                    }
                }
                case Recognition.Unknown ignored -> {
                    identity = UUID.randomUUID();
                    identitiesCreated++;
                }
            }
            rowsWritten += write(connector, identity, usable, now, rows, incidents);
        }

        if (rowsWritten > 0) {
            cache.invalidate(connector);
        }
        UserDirectoryImportResult result = new UserDirectoryImportResult(
                connector, snapshot.records().size(), rowsWritten, identitiesCreated, incidents);
        LOG.info("Imported {} directory record(s) for connector '{}': {} row(s) written, {} new identity(ies),"
                + " {} incident(s)", result.recordsRead(), connector, rowsWritten, identitiesCreated,
                incidents.size());
        return result;
    }

    /**
     * Links the directories of the two systems a flow connects: records that
     * agree on the normalized value of one kind of identifier describe one
     * person, and are brought under one identity (UM-6.1).
     *
     * <p>Two catalogues, never three. A chain — A matched B on one kind, B
     * matched C on another, therefore A matched C — is never walked: each link
     * of it is a heuristic against directories that were not designed to
     * interoperate, and composing them multiplies the chance of being wrong
     * while looking exactly like a direct match (UM-13). What that bounds is
     * what gets <em>compared</em>; the identity key stays the platform's and
     * stays shared, so a person a hub system matches from two flows still has
     * one key and a cross-flow lookup (D92) reading their canonical value out
     * of another flow's snapshot sees the same one.
     *
     * <p>A confirmed mapping is never a party to a merge (D25). An operator who
     * corrected one person should never have to correct them again because a
     * later run disagreed.
     */
    public UserMappingInferenceResult infer(String connectorA, String connectorB) {
        Objects.requireNonNull(connectorA, "connectorA");
        Objects.requireNonNull(connectorB, "connectorB");
        if (connectorA.equals(connectorB)) {
            throw new IllegalArgumentException(
                    "Inference links two systems' directories; '" + connectorA + "' is one system");
        }
        Instant now = clock.instant();
        List<UserMappingIncident> incidents = new ArrayList<>();

        Map<Identifier, UserMappingRow> counterparts = new HashMap<>();
        for (UserMappingRow row : repository.allFor(dsl, connectorB)) {
            counterparts.put(new Identifier(row.matchType(), row.identifierNormalized()), row);
        }

        // Rows read once, then merged one pair at a time — so an identity this
        // run has already moved has to be followed through `merged` rather than
        // re-read from a row loaded before the move.
        Map<UUID, UUID> merged = new HashMap<>();
        Set<String> touched = new LinkedHashSet<>();
        int linked = 0;
        for (UserMappingRow row : repository.allFor(dsl, connectorA)) {
            UserMappingRow counterpart =
                    counterparts.get(new Identifier(row.matchType(), row.identifierNormalized()));
            if (counterpart == null) {
                continue;
            }
            if (link(row, counterpart, merged, now, touched, incidents)) {
                linked++;
            }
        }

        touched.forEach(cache::invalidate);
        LOG.info("Inference over '{}' and '{}' linked {} identity(ies), {} incident(s)",
                connectorA, connectorB, linked, incidents.size());
        return new UserMappingInferenceResult(connectorA, connectorB, linked, incidents);
    }

    /**
     * Records what an operator confirmed: these two identifiers, in these two
     * systems, are one person (D25, UM-2).
     *
     * <p>It wins over whatever inference had concluded, and both rows are
     * marked confirmed so that no later run and no re-import can move them
     * (UM-3). Whatever already occupied either of the two slots the operator
     * named is removed rather than kept beside the correction — one identifier
     * of a kind per system per person is what makes the write channel
     * unambiguous, and the row being displaced is exactly the mistake being
     * corrected. That holds for a previously confirmed value in one of those
     * two slots as well: the operator is restating an assertion about a slot
     * they have named again, and the log says which of the two it was.
     *
     * <p>A slot the operator did <em>not</em> name is a different matter. When
     * the two identities being joined each carry a confirmed row in one such
     * slot, this refuses the whole confirmation rather than dropping one of
     * them: D25 makes a confirmed mapping something no later run may undo, and
     * a merge silently deciding between two of them undoes one of them by a
     * rule the operator never saw. The refusal happens before anything is
     * written, because this is not one transaction and a refusal halfway would
     * leave the registry in a state nobody asked for.
     *
     * @return the identity the two identifiers now share
     * @throws IllegalArgumentException if either identifier normalizes to
     *         nothing — there is nothing to confirm about a blank value, and
     *         answering quietly would leave the operator believing otherwise
     * @throws IllegalStateException if joining the two identities would have to
     *         discard one of two confirmed rows in a slot this confirmation
     *         does not name; withdraw one of them first
     */
    public UUID confirm(UserMappingConfirmation confirmation) {
        Objects.requireNonNull(confirmation, "confirmation");
        String left = normalizedOrRefuse(confirmation.identifierA(), "identifierA");
        String right = normalizedOrRefuse(confirmation.identifierB(), "identifierB");
        Instant now = clock.instant();

        Optional<UUID> knownLeft = repository.findIdentity(
                dsl, confirmation.connectorA(), confirmation.matchTypeA(), left);
        Optional<UUID> knownRight = repository.findIdentity(
                dsl, confirmation.connectorB(), confirmation.matchTypeB(), right);

        refuseIfConfirmationsWouldCollide(confirmation, knownLeft, knownRight);

        UUID identity = chosenIdentity(knownLeft, knownRight);
        Set<String> touched = new LinkedHashSet<>();
        touched.add(confirmation.connectorA());
        touched.add(confirmation.connectorB());

        // The slots the operator named are cleared on both candidate identities
        // first: whatever stood in them is the mistake being corrected, and
        // leaving it would collide with the confirmed value on the way in.
        clearSlot(knownLeft, knownRight, confirmation.connectorA(), confirmation.matchTypeA(), left);
        clearSlot(knownLeft, knownRight, confirmation.connectorB(), confirmation.matchTypeB(), right);

        knownLeft.filter(other -> !other.equals(identity))
                .ifPresent(other -> absorb(other, identity, now, touched));
        knownRight.filter(other -> !other.equals(identity))
                .ifPresent(other -> absorb(other, identity, now, touched));

        record(identity, confirmation.connectorA(), confirmation.matchTypeA(),
                confirmation.identifierA(), now);
        record(identity, confirmation.connectorB(), confirmation.matchTypeB(),
                confirmation.identifierB(), now);

        touched.forEach(cache::invalidate);
        LOG.info("Confirmed that '{}' in '{}' and '{}' in '{}' are identity {} (D25)",
                confirmation.identifierA(), confirmation.connectorA(),
                confirmation.identifierB(), confirmation.connectorB(), identity);
        return identity;
    }

    /**
     * Withdraws the confirmation this identifier is part of, leaving inference
     * free to speak about the person again.
     *
     * <p>Every confirmed row of the identity goes, not just the one named. The
     * registry does not store a confirmation as a pair: {@link #confirm} writes
     * two rows under one identity, and what a confirmation <em>bars</em> — the
     * guard in an inference run — reads the identity, not the row. Removing one
     * side would therefore take the operator's assertion off one identifier
     * while leaving the person barred from ever being matched again, with
     * nothing to show that a second withdrawal was owed. An operator wanting
     * one of several confirmed identifiers of a person changed confirms the new
     * value instead; that is the path that displaces one slot and leaves the
     * rest alone.
     *
     * @return how many confirmed rows were withdrawn; zero both when there was
     *         none and when the row that is there was inferred rather than
     *         confirmed, which this deliberately does not touch: removing an
     *         inferred row here would put the operator's undo button on
     *         something no operator asserted
     */
    public int revoke(String connector, UserMatchType matchType, String identifier) {
        Objects.requireNonNull(connector, "connector");
        Objects.requireNonNull(matchType, "matchType");
        String normalized = normalizedOrRefuse(identifier, "identifier");

        Optional<UserMappingRow> stored = repository.findByIdentifier(dsl, connector, matchType, normalized);
        if (stored.isEmpty()) {
            return 0;
        }
        if (stored.get().source() != UserMappingSource.MANUAL) {
            LOG.warn("Not withdrawing the {} '{}' of '{}': it was inferred, not confirmed, and withdrawing"
                    + " is for what an operator asserted", matchType.literal(), normalized, connector);
            return 0;
        }

        UUID identity = stored.get().identity();
        Set<String> touched = new LinkedHashSet<>();
        int withdrawn = 0;
        for (UserMappingRow row : repository.findByIdentity(dsl, identity)) {
            if (row.source() != UserMappingSource.MANUAL) {
                continue;
            }
            repository.delete(dsl, identity, row.connector(), row.matchType());
            touched.add(row.connector());
            withdrawn++;
            LOG.info("Withdrew the confirmed {} '{}' of connector '{}' (identity {})",
                    row.matchType().literal(), row.identifierNormalized(), row.connector(), identity);
        }
        touched.forEach(cache::invalidate);
        return withdrawn;
    }

    private static String normalizedOrRefuse(String identifier, String name) {
        return UserIdentifiers.normalize(identifier).orElseThrow(() -> new IllegalArgumentException(
                name + " normalizes to nothing; a blank value identifies nobody (UM-1.3)"));
    }

    /**
     * Refuses, before anything is written, a confirmation whose two identities
     * both carry a confirmed row in one slot this confirmation does not name.
     *
     * <p>Joining them has to discard one of the two, and D25 has no rule for
     * choosing: both were asserted by an operator, and neither is the one being
     * corrected here. Withdrawing one of them is an operator's decision, so the
     * refusal names both values and stops.
     */
    private void refuseIfConfirmationsWouldCollide(
            UserMappingConfirmation confirmation, Optional<UUID> knownLeft, Optional<UUID> knownRight) {

        if (knownLeft.isEmpty() || knownRight.isEmpty() || knownLeft.get().equals(knownRight.get())) {
            return;
        }
        Set<SystemKind> named = Set.of(
                new SystemKind(confirmation.connectorA(), confirmation.matchTypeA()),
                new SystemKind(confirmation.connectorB(), confirmation.matchTypeB()));

        Map<SystemKind, UserMappingRow> confirmedOnTheLeft = new LinkedHashMap<>();
        for (UserMappingRow row : repository.findByIdentity(dsl, knownLeft.get())) {
            if (row.source() == UserMappingSource.MANUAL) {
                confirmedOnTheLeft.put(new SystemKind(row.connector(), row.matchType()), row);
            }
        }
        for (UserMappingRow row : repository.findByIdentity(dsl, knownRight.get())) {
            SystemKind slot = new SystemKind(row.connector(), row.matchType());
            UserMappingRow collides = confirmedOnTheLeft.get(slot);
            if (row.source() != UserMappingSource.MANUAL || collides == null || named.contains(slot)) {
                continue;
            }
            throw new IllegalStateException(
                    "Confirming '" + confirmation.identifierA() + "' in '" + confirmation.connectorA()
                            + "' and '" + confirmation.identifierB() + "' in '" + confirmation.connectorB()
                            + "' would join identities " + knownLeft.get() + " and " + knownRight.get()
                            + ", which both carry a confirmed " + row.matchType().literal() + " in '"
                            + row.connector() + "' — '" + collides.identifierNormalized() + "' and '"
                            + row.identifierNormalized() + "'. Both were asserted by an operator and one"
                            + " would have to go; withdraw the wrong one first (D25)");
        }
    }

    /**
     * Which of the two candidate identities the confirmation lands on: the one
     * already spanning more systems, so an established correspondence keeps the
     * key already written into every pair that references the person (UM-10),
     * and the smaller key on a tie so the answer does not depend on which side
     * was named first.
     */
    private UUID chosenIdentity(Optional<UUID> left, Optional<UUID> right) {
        if (left.isPresent() && right.isPresent() && !left.get().equals(right.get())) {
            long leftSpan = spanOf(repository.findByIdentity(dsl, left.get()));
            long rightSpan = spanOf(repository.findByIdentity(dsl, right.get()));
            boolean keepLeft = leftSpan != rightSpan
                    ? leftSpan > rightSpan
                    : left.get().compareTo(right.get()) < 0;
            return keepLeft ? left.get() : right.get();
        }
        return left.or(() -> right).orElseGet(UUID::randomUUID);
    }

    /** Empties one system-and-kind slot on either candidate, unless it already holds the confirmed value. */
    private void clearSlot(
            Optional<UUID> left,
            Optional<UUID> right,
            String connector,
            UserMatchType matchType,
            String confirmed) {

        for (Optional<UUID> candidate : List.of(left, right)) {
            candidate.ifPresent(identity -> repository.findByIdentity(dsl, identity).stream()
                    .filter(row -> row.connector().equals(connector) && row.matchType() == matchType)
                    .filter(row -> !row.identifierNormalized().equals(confirmed))
                    .forEach(row -> {
                        repository.delete(dsl, identity, connector, matchType);
                        // Which of the two it was matters to whoever reads this
                        // line: an inferred value displaced is a run being
                        // corrected, an earlier confirmed one is the operator's
                        // own previous answer being restated.
                        LOG.info("Dropping the {} {} '{}' of '{}': an operator confirmed '{}' instead",
                                row.source() == UserMappingSource.MANUAL ? "confirmed" : "inferred",
                                matchType.literal(), row.identifierNormalized(), connector, confirmed);
                    }));
        }
    }

    /**
     * Moves {@code other}'s rows onto {@code identity}, resolving a slot both
     * fill — the confirmed row stands, and between two rows of one source the
     * identity being kept is the one already recorded.
     *
     * <p>Records into {@code touched} every system whose rows this moves.
     * {@code reassign} is keyed on the identity alone, so a person known to a
     * third system has that system's rows moved too, and a cache left unaware
     * of it answers out of a snapshot whose identity keys no longer exist —
     * every field resolving to a dead key, and every write channel of the other
     * side answering empty for it (UM-10).
     */
    private void absorb(UUID other, UUID identity, Instant now, Set<String> touched) {
        Map<SystemKind, UserMappingRow> occupied = new LinkedHashMap<>();
        repository.findByIdentity(dsl, identity)
                .forEach(row -> occupied.put(new SystemKind(row.connector(), row.matchType()), row));

        for (UserMappingRow row : repository.findByIdentity(dsl, other)) {
            touched.add(row.connector());
            UserMappingRow standing = occupied.get(new SystemKind(row.connector(), row.matchType()));
            if (standing == null) {
                continue;
            }
            if (standing.source() == UserMappingSource.MANUAL && row.source() == UserMappingSource.MANUAL) {
                throw new IllegalStateException("Two confirmed " + row.matchType().literal()
                        + "s in '" + row.connector() + "' met while joining identities " + other + " and "
                        + identity + "; this is refused before anything is written (D25)");
            }
            // D25 decides it when the two disagree on source: an inferred row
            // never displaces a confirmed one, whichever of the two identities
            // happens to be the one being kept.
            if (row.source() == UserMappingSource.MANUAL) {
                repository.delete(dsl, identity, standing.connector(), standing.matchType());
                LOG.warn("Dropping the inferred {} '{}' of '{}' while joining identities {} and {}: the"
                                + " identity being absorbed records a confirmed one, and a person has one"
                                + " identifier of a kind per system (D25)", standing.matchType().literal(),
                        standing.identifierNormalized(), standing.connector(), other, identity);
                continue;
            }
            repository.delete(dsl, other, row.connector(), row.matchType());
            LOG.warn("Dropping the {} '{}' of '{}' while joining identities {} and {}: the identity being"
                            + " kept already records one, and a person has one identifier of a kind per"
                            + " system", row.matchType().literal(), row.identifierNormalized(),
                    row.connector(), other, identity);
        }
        repository.reassign(dsl, other, identity, now);
    }

    /** Writes one confirmed row, replacing whatever this identity held in that slot. */
    private void record(UUID identity, String connector, UserMatchType matchType, String raw, Instant now) {
        UserMappingRow row = UserMappingRow.of(identity, connector, matchType, raw, UserMappingSource.MANUAL);
        if (repository.replaceIdentifier(dsl, row, now) == 0) {
            repository.insert(dsl, row, now);
        }
    }

    /**
     * Brings the two identities of one matched pair together, or declines to.
     *
     * @return whether this pair was newly recognized as one person
     */
    private boolean link(
            UserMappingRow row,
            UserMappingRow counterpart,
            Map<UUID, UUID> merged,
            Instant now,
            Set<String> touched,
            List<UserMappingIncident> incidents) {

        UUID left = follow(merged, row.identity());
        UUID right = follow(merged, counterpart.identity());
        if (left.equals(right)) {
            return false;
        }

        List<UserMappingRow> leftRows = repository.findByIdentity(dsl, left);
        List<UserMappingRow> rightRows = repository.findByIdentity(dsl, right);

        if (anyConfirmed(leftRows) || anyConfirmed(rightRows)) {
            LOG.debug("Not linking {} and {} on the {} '{}': one of them was confirmed by hand, and an"
                            + " inference run never overrides that (D25)",
                    left, right, row.matchType().literal(), row.identifierNormalized());
            return false;
        }

        Set<SystemKind> occupied = new LinkedHashSet<>();
        leftRows.forEach(stored -> occupied.add(new SystemKind(stored.connector(), stored.matchType())));
        for (UserMappingRow stored : rightRows) {
            if (occupied.contains(new SystemKind(stored.connector(), stored.matchType()))) {
                UserMappingIncident incident = UserMappingIncident.ambiguous(stored.connector(),
                        "the " + row.matchType().literal() + " '" + row.identifierNormalized()
                                + "' would join identities " + left + " and " + right + ", which both already"
                                + " record a " + stored.matchType().literal() + " in '" + stored.connector()
                                + "'; the two cannot be one person under one identifier per kind, and"
                                + " deciding which of the two is right is an operator's call");
                incidents.add(incident);
                LOG.warn("{} on connector '{}': {}", incident.classifier(), incident.connector(),
                        incident.detail());
                return false;
            }
        }

        // The identity that already spans more than one system is the one an
        // established correspondence is recorded under, and its key is already
        // inside the snapshots of every pair referencing the person. Keeping it
        // is what stops a third system's arrival from re-canonizing what is
        // already synchronized (UM-10). Ties break on the smaller key, so the
        // outcome does not depend on the order the two systems were named in.
        long leftSpan = spanOf(leftRows);
        long rightSpan = spanOf(rightRows);
        boolean keepLeft = leftSpan != rightSpan ? leftSpan > rightSpan : left.compareTo(right) < 0;
        UUID keep = keepLeft ? left : right;
        UUID drop = keepLeft ? right : left;

        // Every system the dropped identity was known to, not just the two this
        // run compares: `reassign` moves the rows of all of them, and a system
        // left uninvalidated goes on resolving its people to an identity that
        // no longer exists — the write channel of the other side then answers
        // empty for every one of them and the field's onUnmapped policy (D26)
        // fires across the whole volume (UM-10).
        (keepLeft ? rightRows : leftRows).forEach(moved -> touched.add(moved.connector()));

        repository.reassign(dsl, drop, keep, now);
        merged.put(drop, keep);
        LOG.debug("Identity {} is identity {}: the two directories agree on the {} '{}'",
                drop, keep, row.matchType().literal(), row.identifierNormalized());
        return true;
    }

    private static UUID follow(Map<UUID, UUID> merged, UUID identity) {
        UUID current = identity;
        UUID next;
        while ((next = merged.get(current)) != null) {
            current = next;
        }
        return current;
    }

    private static boolean anyConfirmed(List<UserMappingRow> rows) {
        return rows.stream().anyMatch(row -> row.source() == UserMappingSource.MANUAL);
    }

    /** How many systems this identity is recorded in. */
    private static long spanOf(List<UserMappingRow> rows) {
        return rows.stream().map(UserMappingRow::connector).distinct().count();
    }

    /** Every normalized identifier this snapshot carries, and which of its records carry it. */
    private static Map<Identifier, List<String>> identifiersOf(UserDirectorySnapshot snapshot) {
        Map<Identifier, List<String>> carriedBy = new LinkedHashMap<>();
        for (UserDirectoryRecord record : snapshot.records()) {
            record.identifiers().forEach((matchType, raw) -> UserIdentifiers.normalize(raw).ifPresent(normalized ->
                    carriedBy.computeIfAbsent(new Identifier(matchType, normalized), key -> new ArrayList<>())
                            .add(record.reference())));
        }
        return carriedBy;
    }

    /**
     * The values this snapshot cannot be trusted about: a normalized value that
     * more than one of its own records carries (UM-6.3).
     *
     * <p>Reported and skipped rather than resolved. Two directory records with
     * one address is a defect in that directory, and picking either of them
     * would attach a person's work to an arbitrary one of two people and leave
     * nothing behind to say it happened — the same reasoning that makes an
     * ambiguous link target an incident rather than a choice (D121).
     */
    private static Set<Identifier> ambiguousWithin(
            UserDirectorySnapshot snapshot,
            Map<Identifier, List<String>> carriedBy,
            List<UserMappingIncident> incidents) {

        Set<Identifier> ambiguous = new LinkedHashSet<>();
        carriedBy.forEach((identifier, references) -> {
            if (references.size() > 1) {
                ambiguous.add(identifier);
                UserMappingIncident incident = UserMappingIncident.ambiguous(snapshot.connector(),
                        "the " + identifier.matchType().literal() + " '" + identifier.normalized()
                                + "' is carried by " + references.size() + " directory records " + references
                                + "; no mapping is written for it, because choosing one of them would give"
                                + " one person's work to another and hide the collision");
                incidents.add(incident);
                LOG.warn("{} on connector '{}': {}", incident.classifier(), incident.connector(),
                        incident.detail());
            }
        });
        return ambiguous;
    }

    /** The record's identifiers that normalize to something and are not contested. */
    private static Map<UserMatchType, Value> usableIdentifiers(
            UserDirectoryRecord record, Set<Identifier> ambiguous) {

        Map<UserMatchType, Value> usable = new TreeMap<>();
        record.identifiers().forEach((matchType, raw) -> UserIdentifiers.normalize(raw).ifPresent(normalized -> {
            if (!ambiguous.contains(new Identifier(matchType, normalized))) {
                usable.put(matchType, new Value(raw, normalized));
            }
        }));
        return usable;
    }

    /**
     * Whether this record's write would take an identifier off the recognized
     * person and hand it to a different record of the same snapshot.
     *
     * <p>One identifier is enough to recognize a person, and the write then
     * rewrites their others (UM-12.2) — which is right when a person's address
     * changed, and wrong when two people swapped theirs. The two are
     * indistinguishable inside one record and perfectly distinguishable across
     * the snapshot: an address that really changed is gone from the export,
     * while one that moved to a colleague is still there, on their record. Left
     * undetected the outcome depends on the order the records happen to sit in,
     * because the first write removes the evidence the second would have been
     * caught by — and the loser silently inherits the platform key that names
     * the other person in every pair snapshot referencing them.
     */
    private static boolean reassignsAnotherRecordsIdentifier(
            String connector,
            ConnectorRows rows,
            UUID identity,
            UserDirectoryRecord record,
            Map<UserMatchType, Value> usable,
            Map<Identifier, List<String>> carriedBy,
            List<UserMappingIncident> incidents) {

        for (Map.Entry<UserMatchType, Value> entry : usable.entrySet()) {
            UserMappingRow stored = rows.slot(identity, entry.getKey()).orElse(null);
            if (stored == null || stored.identifierNormalized().equals(entry.getValue().normalized())) {
                continue;
            }
            List<String> alsoCarriedBy = carriedBy
                    .getOrDefault(new Identifier(entry.getKey(), stored.identifierNormalized()), List.of())
                    .stream()
                    .filter(reference -> !reference.equals(record.reference()))
                    .toList();
            if (alsoCarriedBy.isEmpty()) {
                continue;
            }
            UserMappingIncident incident = UserMappingIncident.ambiguous(connector,
                    "directory record '" + record.reference() + "' resolves to identity " + identity
                            + " and would move its " + entry.getKey().literal() + " to '"
                            + entry.getValue().normalized() + "', but the '" + stored.identifierNormalized()
                            + "' it replaces is carried in this same snapshot by " + alsoCarriedBy
                            + "; that is two records exchanging identifiers rather than one identifier"
                            + " changing, and the record is left unchanged because either answer hands one"
                            + " person's history to the other");
            incidents.add(incident);
            LOG.warn("{} on connector '{}': {}", incident.classifier(), incident.connector(),
                    incident.detail());
            return true;
        }
        return false;
    }

    /**
     * Brings this person's rows in this system into line with the snapshot:
     * inserts what is missing, replaces an identifier of a kind that changed
     * (UM-12.2), and writes nothing at all when nothing differs (UM-10.1).
     *
     * <p>A row an operator confirmed is never touched, whichever way it
     * differs — that is the whole of D25, and the reason a manual correction is
     * worth making at all.
     */
    private int write(
            String connector,
            UUID identity,
            Map<UserMatchType, Value> usable,
            Instant now,
            ConnectorRows rows,
            List<UserMappingIncident> incidents) {

        int written = 0;
        for (Map.Entry<UserMatchType, Value> entry : usable.entrySet()) {
            UserMatchType matchType = entry.getKey();
            Value value = entry.getValue();
            UserMappingRow stored = rows.slot(identity, matchType).orElse(null);
            UserMappingRow wanted = UserMappingRow.of(
                    identity, connector, matchType, value.raw(), UserMappingSource.AUTO);

            if (stored == null) {
                if (applied(() -> repository.insert(dsl, wanted, now), connector, wanted, incidents)) {
                    rows.record(wanted);
                    written++;
                }
                continue;
            }
            if (stored.source() == UserMappingSource.MANUAL) {
                LOG.debug("Leaving the confirmed {} of identity {} in '{}' as it is; an import never"
                        + " overwrites a manual mapping (D25)", matchType.literal(), identity, connector);
                continue;
            }
            if (stored.identifierNormalized().equals(value.normalized())
                    && stored.identifier().equals(value.raw())) {
                continue;
            }
            if (applied(() -> repository.replaceIdentifier(dsl, wanted, now), connector, wanted, incidents)) {
                rows.record(wanted);
                written++;
            }
        }
        return written;
    }

    /**
     * Runs one row's write, turning a unique-index violation into an incident
     * rather than letting it end the run.
     *
     * <p>Only that one exception: an import is not one transaction and does not
     * lock, so a concurrent import of the same system — or a re-run started
     * before the first finished — reaches an index first and this run's insert
     * is simply late. Aborting there would throw away the incidents already
     * gathered and leave the caller unable to say which records applied, which
     * is precisely what this class promises does not happen. Anything else
     * still travels.
     */
    private static boolean applied(
            Runnable write, String connector, UserMappingRow row, List<UserMappingIncident> incidents) {

        try {
            write.run();
            return true;
        } catch (IntegrityConstraintViolationException e) {
            UserMappingIncident incident = UserMappingIncident.ambiguous(connector,
                    "the " + row.matchType().literal() + " '" + row.identifierNormalized() + "' could not be"
                            + " recorded for identity " + row.identity() + ": another writer holds it. The"
                            + " registry is written outside any transaction of this run, so a concurrent"
                            + " import or an overlapping re-run reached it first; this row is left to that"
                            + " writer and the rest of the import continues");
            incidents.add(incident);
            LOG.warn("{} on connector '{}': {}", incident.classifier(), incident.connector(),
                    incident.detail(), e);
            return false;
        }
    }

    /**
     * One system's registry rows, indexed both ways and kept in step with what
     * an import writes.
     *
     * <p>Read once at the start of the run rather than queried per identifier:
     * this table is only written by the operations on this class, so within one
     * import the index and the table agree — and where they do not, because
     * something else wrote concurrently, the unique indexes say so and
     * {@link #applied} turns that into an incident.
     */
    private static final class ConnectorRows {

        private final Map<Identifier, UUID> byIdentifier = new HashMap<>();
        private final Map<UUID, Map<UserMatchType, UserMappingRow>> byIdentity = new HashMap<>();

        static ConnectorRows of(List<UserMappingRow> rows) {
            ConnectorRows indexed = new ConnectorRows();
            rows.forEach(indexed::record);
            return indexed;
        }

        Optional<UserMappingRow> slot(UUID identity, UserMatchType matchType) {
            return Optional.ofNullable(byIdentity.getOrDefault(identity, Map.of()).get(matchType));
        }

        /** Records a row this run wrote, displacing whatever filled its slot. */
        void record(UserMappingRow row) {
            Map<UserMatchType, UserMappingRow> ofIdentity =
                    byIdentity.computeIfAbsent(row.identity(), key -> new EnumMap<>(UserMatchType.class));
            UserMappingRow displaced = ofIdentity.put(row.matchType(), row);
            if (displaced != null) {
                byIdentifier.remove(new Identifier(displaced.matchType(), displaced.identifierNormalized()));
            }
            byIdentifier.put(new Identifier(row.matchType(), row.identifierNormalized()), row.identity());
        }

        /**
         * Which person this directory record already is, judged by the
         * identifiers the registry already holds for this system.
         *
         * <p>Three-valued, and typed that way rather than as a {@code null}
         * standing beside an {@code Optional}: "recognized", "never seen" and
         * "two different people at once" are three outcomes a caller has to
         * treat differently, and a convention no compiler checks is one
         * reordering away from a {@link NullPointerException} in the middle of
         * an import.
         */
        Recognition recognize(
                String connector,
                UserDirectoryRecord record,
                Map<UserMatchType, Value> usable,
                List<UserMappingIncident> incidents) {

            Set<UUID> found = new LinkedHashSet<>();
            usable.forEach((matchType, value) -> {
                UUID identity = byIdentifier.get(new Identifier(matchType, value.normalized()));
                if (identity != null) {
                    found.add(identity);
                }
            });

            if (found.isEmpty()) {
                // A person the platform is meeting for the first time (UM-12.3).
                return new Recognition.Unknown();
            }
            if (found.size() == 1) {
                return new Recognition.Known(found.iterator().next());
            }
            UserMappingIncident incident = UserMappingIncident.ambiguous(connector,
                    "directory record '" + record.reference() + "' carries identifiers already recorded for "
                            + found.size() + " different identities " + found + "; it is left unchanged,"
                            + " because merging them or splitting them apart is a decision only an operator"
                            + " can make");
            incidents.add(incident);
            LOG.warn("{} on connector '{}': {}", incident.classifier(), incident.connector(),
                    incident.detail());
            return new Recognition.Ambiguous();
        }
    }

    /** What one directory record turned out to be, in the registry's terms. */
    private sealed interface Recognition {

        /** Exactly one identity in this system already carries one of the record's identifiers. */
        record Known(UUID identity) implements Recognition {
        }

        /** None of them is recorded: a person met for the first time (UM-12.3). */
        record Unknown() implements Recognition {
        }

        /** They are recorded for two different people; reported and left alone. */
        record Ambiguous() implements Recognition {
        }
    }

    /** A kind of identifier and the normalized value under it. */
    private record Identifier(UserMatchType matchType, String normalized) {
    }

    /** One system and one kind of identifier — the slot an identity fills at most once. */
    private record SystemKind(String connector, UserMatchType matchType) {
    }

    /** One identifier in both spellings: as the system writes it, and as it is compared. */
    private record Value(String raw, String normalized) {
    }
}
