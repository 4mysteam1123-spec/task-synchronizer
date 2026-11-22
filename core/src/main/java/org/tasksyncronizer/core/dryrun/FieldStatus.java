package org.tasksyncronizer.core.dryrun;

/**
 * What became of one canonical field on one stage of a dry run (DRY-4).
 *
 * <p>Seven answers rather than "value or not". The four the mapping itself
 * produces are not interchangeable — a resolved value enters the canon, an
 * absent one leaves the field out of this cycle (D10), an incident waits for a
 * person and a deferral waits for a dependency — and the three that say a field
 * was never evaluated are not "absent" either: read as absence, a link left out
 * by construction looks to an analyst like a mapping that produces nothing, and
 * they go hunting through a document that is correct.
 */
public enum FieldStatus {

    /** The mapping produced a value. */
    VALUE,

    /** The expression produced nothing: the field is not in this record (D10). */
    ABSENT,

    /** A value nobody has mapped — what the transfer would raise for an operator (D26, D70). */
    INCIDENT,

    /** The value depends on something that does not exist yet (D93). */
    DEFERRED,

    /** Not written here: links are attached by a phase of their own (D29, D31). */
    LINK_ATTACHED_BY_ITS_OWN_PHASE,

    /** Not written here: the canonical state carries no value for this field. */
    NO_CANONICAL_VALUE,

    /** Not written here: the value is the one the previous state already carried (D99). */
    UNCHANGED_SINCE_PREVIOUS_STATE
}
