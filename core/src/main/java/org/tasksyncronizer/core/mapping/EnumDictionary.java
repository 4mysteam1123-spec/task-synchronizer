package org.tasksyncronizer.core.mapping;

import java.util.Objects;

/**
 * The connector pair's dictionary as one side of one flow reads it — what
 * {@code $mapEnum()} consults when a canonical field declares no inline
 * correspondences (D136).
 *
 * <p>Declared here and implemented elsewhere, exactly as
 * {@link UserIdentityResolver} is: this capability owns the function, its
 * address and the field's policy, while the store, its invariants and the
 * service that writes it belong to {@code enum-dictionary}.
 *
 * <p>Bound to a side, because the dictionary's row carries both systems'
 * native values and only one of them is this side's. Which one is chosen by
 * <em>connector name</em>, never by the side label — a flow's {@code A} and
 * {@code B} are its own (D79), and two flows over one pair may put the same
 * connector under different labels (ENM-6).
 *
 * <p>Addressed by canonical field code and loaded whole: the alternative is a
 * query per value per record, which under a flow's advisory lock is thousands
 * of point queries a cycle (ENM-9).
 */
@FunctionalInterface
public interface EnumDictionary {

    /**
     * A deployment whose dictionary holds nothing for this pair — and the
     * answer for a flow whose two sides name one connector, which has no
     * addressable halves at all. A specified behavior, not a placeholder: every
     * value is then unmapped and the field's {@code onUnmapped} policy fires
     * (D26).
     */
    static EnumDictionary empty() {
        return canonField -> EnumTranslation.empty();
    }

    /**
     * The values this pair records for one canonical field, in the direction
     * this side reads and writes them.
     */
    EnumTranslation forField(String canonField);

    /** The same, guarding against an implementation that answers {@code null}. */
    default EnumTranslation translationOf(String canonField) {
        EnumTranslation translation = forField(Objects.requireNonNull(canonField, "canonField"));
        return translation == null ? EnumTranslation.empty() : translation;
    }
}
