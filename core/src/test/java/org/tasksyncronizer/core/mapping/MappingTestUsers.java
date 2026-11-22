package org.tasksyncronizer.core.mapping;

import java.util.Optional;

/**
 * A user-identity registry with a single recorded user, for the tests that need
 * resolution to actually succeed.
 *
 * <p>Both directions are recorded from the one pair, because a mapped user
 * field uses both: the read channel asks for the identity, the write channel
 * asks for the identifier back (D105).
 */
final class MappingTestUsers {

    private MappingTestUsers() {
    }

    static UserIdentityResolver recording(String matchType, String nativeIdentifier, String identity) {
        return new UserIdentityResolver() {

            @Override
            public Optional<String> resolve(String identifier, String requestedMatch) {
                return matchType.equals(requestedMatch) && nativeIdentifier.equals(identifier)
                        ? Optional.of(identity)
                        : Optional.empty();
            }

            @Override
            public Optional<String> toNative(String requestedIdentity, String requestedMatch) {
                return matchType.equals(requestedMatch) && identity.equals(requestedIdentity)
                        ? Optional.of(nativeIdentifier)
                        : Optional.empty();
            }
        };
    }
}
