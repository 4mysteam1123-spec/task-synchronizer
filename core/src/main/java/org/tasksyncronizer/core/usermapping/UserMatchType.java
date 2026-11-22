package org.tasksyncronizer.core.usermapping;

import java.util.Optional;

/**
 * The kinds of identifier users are matched on (F10): an email or a login.
 *
 * <p>Closed rather than free text, because the registry's two unique indexes
 * are keyed by it — one identifier of a kind per system per identity — and a
 * kind nobody agreed on would quietly open a second row where the schema
 * promises one.
 *
 * <p>{@link #of} answers empty for anything else instead of raising. The kind
 * reaches resolution as a literal inside a flow's expression
 * ({@code $resolveUser(..., 'email')}), which cannot be checked when the
 * document is saved — the same reason D11 does not check a computed native
 * field name — so a misspelling has to travel the ordinary "nothing matches"
 * path and land in the field's {@code onUnmapped} policy (D26). Raising here
 * would fail every record of the flow instead.
 */
public enum UserMatchType {

    EMAIL("email"),
    LOGIN("login");

    private final String literal;

    UserMatchType(String literal) {
        this.literal = literal;
    }

    /** How a flow's expression, and the registry's {@code match_type} column, spell it. */
    public String literal() {
        return literal;
    }

    /** The kind {@code literal} names, or empty when it names none. */
    public static Optional<UserMatchType> of(String literal) {
        for (UserMatchType type : values()) {
            if (type.literal.equals(literal)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
