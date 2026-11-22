package org.tasksyncronizer.core.usermapping;

import org.tasksyncronizer.core.mapping.UserIdentityResolver;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One system's registry rows, in the form resolution reads them — immutable,
 * and therefore shareable by every field of every record a pass touches.
 *
 * <p>Immutability is what UM-11 is built on: a pass holds a snapshot and
 * answers out of it, so a registry changed while the pass runs cannot make the
 * same identifier resolve two different ways inside one pass.
 */
public final class UserRegistrySnapshot {

    private final Map<Key, UUID> byIdentifier;
    private final Map<Key, String> byIdentity;

    private UserRegistrySnapshot(Map<Key, UUID> byIdentifier, Map<Key, String> byIdentity) {
        this.byIdentifier = byIdentifier;
        this.byIdentity = byIdentity;
    }

    /**
     * @param rows one system's rows; the two unique indexes of §8.3 make the
     *             two maps below total functions, so a duplicate here is a
     *             database that stopped enforcing them rather than an input to
     *             be reconciled
     */
    public static UserRegistrySnapshot of(List<UserMappingRow> rows) {
        Objects.requireNonNull(rows, "rows");
        Map<Key, UUID> byIdentifier = new HashMap<>();
        Map<Key, String> byIdentity = new HashMap<>();
        for (UserMappingRow row : rows) {
            byIdentifier.put(new Key(row.matchType(), row.identifierNormalized()), row.identity());
            byIdentity.put(new Key(row.matchType(), row.identity().toString()), row.identifier());
        }
        return new UserRegistrySnapshot(Map.copyOf(byIdentifier), Map.copyOf(byIdentity));
    }

    /** How many rows this system's snapshot holds. */
    public int size() {
        return byIdentifier.size();
    }

    /**
     * What {@code $resolveUser()} calls, over this snapshot (D100).
     *
     * <p>Every unanswerable question — an identifier that normalizes to
     * nothing, a kind no build knows, a canonical value that is not an identity
     * key — answers empty rather than raising, so it reaches the field's
     * {@code onUnmapped} policy (D26) by the one path that exists. The registry
     * never guesses and never substitutes (UM-9): a default supplied here would
     * be indistinguishable from a real mapping.
     */
    public UserIdentityResolver resolver() {
        return new UserIdentityResolver() {

            @Override
            public Optional<String> resolve(String identifier, String matchType) {
                return UserMatchType.of(matchType).flatMap(kind ->
                        UserIdentifiers.normalize(identifier).flatMap(normalized ->
                                Optional.ofNullable(byIdentifier.get(new Key(kind, normalized)))
                                        .map(UUID::toString)));
            }

            @Override
            public Optional<String> toNative(String identity, String matchType) {
                if (identity == null) {
                    return Optional.empty();
                }
                return UserMatchType.of(matchType).flatMap(kind ->
                        Optional.ofNullable(byIdentity.get(new Key(kind, identity))));
            }
        };
    }

    /** A kind of identifier plus the value keyed under it — the normalized one, or an identity. */
    private record Key(UserMatchType matchType, String value) {
    }
}
