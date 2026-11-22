package org.tasksyncronizer.core.mapping;

import java.util.Optional;

/**
 * Translates between a native user identifier and an internal user identity —
 * what {@code $resolveUser()} calls (D100).
 *
 * <p>Defined here and implemented elsewhere: the function's signature, its
 * registration in the expression context and the policy dispatch around it are
 * this capability's; the matching and normalization rules (F10) and the manual
 * mappings they consult belong to the user-mapping capability, which replaces
 * the implementation below without touching the function or any flow's
 * expressions.
 *
 * <p>Both directions are declared here because a mapped field has two channels
 * (D105). Reading turns what the external system stores into the identity the
 * canon holds; writing starts from that identity and has to arrive back at an
 * identifier the external system accepts. One direction alone would leave every
 * outgoing user field asking the registry to match an internal id as if it were
 * a native one.
 */
public interface UserIdentityResolver {

    /**
     * The state of a deployment with no user mapping recorded: every identifier
     * is unmapped in both directions, so the field's {@code onUnmapped} policy
     * fires (D26).
     *
     * <p>A specified behavior, not a placeholder — the same answer the real
     * registry gives for a user nobody has mapped.
     */
    static UserIdentityResolver empty() {
        return new UserIdentityResolver() {

            @Override
            public Optional<String> resolve(String identifier, String matchType) {
                return Optional.empty();
            }

            @Override
            public Optional<String> toNative(String identity, String matchType) {
                return Optional.empty();
            }
        };
    }

    /**
     * @param identifier the native identifier as the external system spells it
     *                   (an email, a login)
     * @param matchType  which identity the flow is matching on, as the field's
     *                   expression declares it
     * @return the internal identity, or empty when nothing matches
     */
    Optional<String> resolve(String identifier, String matchType);

    /**
     * The read direction reversed, for a user field's {@code write} expression
     * — {@code $resolveUser($, 'email', true)}.
     *
     * @param identity  the internal identity the canon holds
     * @param matchType the same match the field reads by, so one field states
     *                  its identifier kind once
     * @return the native identifier that external system knows the user by, or
     * empty when the registry records none
     */
    Optional<String> toNative(String identity, String matchType);
}
