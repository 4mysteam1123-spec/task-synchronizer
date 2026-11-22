package org.tasksyncronizer.core.usermapping;

import java.util.Locale;
import java.util.Optional;

/**
 * The one place a user identifier is normalized (F10, UM-1).
 *
 * <p>One place rather than one per caller, because the rule is used twice for
 * every value — once when a row is written and once when one is looked up — and
 * two spellings that disagreed would store a value under one form and search
 * for it under another. The symptom would be an identifier that never resolves,
 * which is indistinguishable from a registry nobody has populated.
 *
 * <p>Case is folded because the two systems' native conventions for the same
 * address need not agree ({@code John.Doe@Example.com} against {@code
 * john.doe@example.com}), and a difference there would silently make two people
 * out of one.
 *
 * <p>A value that is empty after normalization is not an identifier at all
 * (UM-1.3): real directories carry records with no address, and the rule "equal
 * normalized values belong to one person" applied to the empty string would
 * fuse every one of them into a single identity.
 */
public final class UserIdentifiers {

    private UserIdentifiers() {
    }

    /**
     * @return the value to compare and store by, or empty when {@code raw} is
     *         null, blank, or nothing but surrounding whitespace
     */
    public static Optional<String> normalize(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        // ROOT, not the default locale: a Turkish default lower-cases `I` to a
        // dotless `ı`, so a registry written on such a node would not find what
        // another node looked up.
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        return normalized.isEmpty() ? Optional.empty() : Optional.of(normalized);
    }
}
