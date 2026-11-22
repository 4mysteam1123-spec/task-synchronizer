package org.tasksyncronizer.core.usermapping;

/**
 * Where a mapping came from, and therefore what may overwrite it (D25).
 *
 * <p>An inferred mapping is a guess made from two directories that were never
 * designed to interoperate; a confirmed one carries what an operator knew and
 * the inference structurally could not. That is why the distinction is a stored
 * column rather than a runtime preference: a manual correction with an
 * undocumented expiry date would undo the reason §6.6 makes "the analyst
 * removes the root cause" the response to an incident.
 */
public enum UserMappingSource {

    /** Derived from imported directory snapshots — replaceable by a later run. */
    AUTO,

    /** Confirmed by an operator — never touched by an inference run or an import. */
    MANUAL
}
