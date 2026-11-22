package org.tasksyncronizer.core.mapping;

import org.tasksyncronizer.core.connector.Cardinality;
import org.tasksyncronizer.core.connector.FieldKind;

import java.util.Objects;

/**
 * One canonical field as it applies to <em>one record</em> in one direction:
 * the side's declaration of the field, paired with the directional entry that
 * was selected for that record (MAP-18, MAP-19).
 *
 * <p>Not a parsed line of the document, the way it used to be. A canonical
 * field may have several entries per direction, and which one applies is known
 * only once there is a record to ask — so this is what
 * {@link SideMapping#fieldsToRead} and {@link SideMapping#fieldsToWrite} answer
 * with, and what {@link FieldEvaluation} evaluates. The field's own settings
 * come from the declaration and the entry may override the two that mean
 * different things per direction (MAP-3.6).
 *
 * @param declaration what this side says about the field, whatever the
 *                    direction
 * @param entry       the entry selected for this record, or {@code null} for a
 *                    {@code kind: crossFlowLookup} being read — its value comes
 *                    from the source flow's snapshot through the join the
 *                    declaration carries, so it declares no read entry at all
 *                    (D94, MAP-18.3)
 * @param entryPosition where that entry stood in the field's list of entries
 *                    for this direction, or {@link #NO_ENTRY} when there is no
 *                    entry. The selection knows it at the moment it stops at
 *                    the first matching entry (MAP-19) and used to throw it
 *                    away; it travels here so that a reader wanting to point at
 *                    the line that fired does not re-derive the choice by
 *                    parsing the document a second time (DRY-4, DRY-14).
 *
 *                    <p>Here rather than on {@link MappingEntry}: a parsed entry
 *                    is the configuration itself, shared by every record of
 *                    every transfer, while this is a property of one selection
 *                    for one record (IL-19).
 */
public record MappedField(CanonFieldDeclaration declaration, MappingEntry entry, int entryPosition) {

    /** What a field with no entry of this direction carries instead of a position. */
    public static final int NO_ENTRY = -1;

    public MappedField {
        Objects.requireNonNull(declaration, "declaration");
        if (entry == null && entryPosition != NO_ENTRY) {
            throw new IllegalArgumentException(
                    "a field with no entry stands at no position in a list of entries");
        }
    }

    /**
     * A cross-flow lookup on the read side: a field with a declaration and no
     * entry, because the source flow's snapshot is what it reads (D94).
     */
    static MappedField lookup(CanonFieldDeclaration declaration) {
        if (declaration.kind() != FieldKind.CROSS_FLOW_LOOKUP) {
            throw new IllegalArgumentException(
                    "Only a crossFlowLookup reads without an entry; '" + declaration.canonField()
                            + "' is " + declaration.kind());
        }
        return new MappedField(declaration, null, NO_ENTRY);
    }

    public String canonField() {
        return declaration.canonField();
    }

    public FieldKind kind() {
        return declaration.kind();
    }

    public Cardinality cardinality() {
        return declaration.cardinality();
    }

    public MergeStrategy mergeStrategy() {
        return declaration.mergeStrategy();
    }

    public LookupSource lookupSource() {
        return declaration.lookupSource();
    }

    /**
     * The native field this mapping addresses — the name a connector writes
     * under (D104, CONN-10.3), and the name D11 checks against the discovered
     * schema.
     */
    public String nativeField() {
        return entry == null ? null : entry.nativeField();
    }

    /**
     * The entry's unresolved-value policy if it overrides one, otherwise the
     * declaration's (MAP-3.6).
     *
     * <p>Overridable per direction because the two directions mean different
     * things by it: a default substituted while reading becomes a canonical
     * value and travels to both systems, while one substituted while writing
     * goes no further than the system being written to.
     */
    public UnmappedPolicy onUnmapped() {
        return entry == null || entry.onUnmapped() == null
                ? declaration.onUnmapped()
                : entry.onUnmapped();
    }
}
