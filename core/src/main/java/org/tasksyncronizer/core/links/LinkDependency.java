package org.tasksyncronizer.core.links;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;

/**
 * The record a pair is waiting for, as the key a {@code pending_operation} row
 * carries (F11, D28).
 *
 * <p>A key rather than a foreign key, because the awaited thing has no row to
 * point at: the whole reason for the wait is that no {@code entity_pair} names
 * it yet. What ends the wait is the load creating a pair for exactly this
 * record, and that is a string comparison against what was recorded.
 *
 * <p><b>Why no selection.</b> The key is built by two sides — link resolution,
 * recording the wait, and the load, ending it when a record acquires a
 * counterpart. Resolution knows only the id its target was named by: a link
 * field declares no target type, since a parent may be a record of any of
 * several (D-U1). A key carrying a type would therefore be built one way on one
 * side and another on the other, and the wait would never end — the pair sitting
 * until the deferred-work TTL expired and reported the wrong thing (D30, D-U4).
 *
 * <p>The encoding is injective, and has to be: the external id is whatever the
 * other system puts in it. Concatenating it raw around a separator lets two
 * different records produce one key, and then loading one of them ends the wait
 * recorded for the other and the attachment phase writes the dangling link F11
 * exists to prevent. It is therefore escaped before being joined.
 *
 * @param side       the side the awaited id belongs to — the side the load is
 *                   reading, never the counterpart's
 * @param externalId the awaited record, as that side names it
 */
public record LinkDependency(SideLabel side, String externalId) {

    private static final String PREFIX = "link";
    private static final String SEPARATOR = ":";
    private static final String ESCAPE = "\\";

    public LinkDependency {
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(externalId, "externalId");
    }

    /** The value stored in {@code pending_operation.dependency}. */
    public String key() {
        return PREFIX + SEPARATOR + side.name() + SEPARATOR + escaped(externalId);
    }

    /**
     * One part of the key with everything that could be read as structure made
     * literal — the escape character first, or unescaping would not be the
     * inverse of this.
     */
    private static String escaped(String part) {
        return part.replace(ESCAPE, ESCAPE + ESCAPE).replace(SEPARATOR, ESCAPE + SEPARATOR);
    }

    /**
     * What every key recorded from one side begins with — for the one query
     * that asks about a pair's link waits and no others (LINK-26).
     *
     * <p>Built here rather than spelled at the call site, because a prefix that
     * drifted from {@link #key()} would match nothing and withdraw nothing,
     * silently: the pair would go on waiting for a link nobody asks to write.
     * The side is part of it because a fresh reading of one side's links says
     * nothing about what was read from the other.
     */
    public static String prefixFor(SideLabel side) {
        return PREFIX + SEPARATOR + side.name() + SEPARATOR;
    }

    /** The dependency a record on {@code side} satisfies by acquiring a pair. */
    public static LinkDependency on(SideLabel side, String externalId) {
        return new LinkDependency(side, externalId);
    }

    @Override
    public String toString() {
        return key();
    }
}
