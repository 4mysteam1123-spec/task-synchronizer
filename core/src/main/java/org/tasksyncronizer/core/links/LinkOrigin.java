package org.tasksyncronizer.core.links;

/**
 * What put a row into the carrier of links a pair is owed (LINK-24, LINK-25).
 *
 * <p>Carried on the row and not derived, because the two passes over that
 * carrier must not take each other's rows. A load row closed by a poll tick
 * would have a selection reported backfilled on the strength of a pass that
 * never ran, and an application row counted by the backfill would keep a load
 * from ever finishing — carrying a link change to an already-paired record is
 * steady-state work, which has no end (IL-9.8).
 */
public enum LinkOrigin {

    /** The links a creation left out, for the phase of the same load (D29, D31). */
    LOAD,

    /**
     * A link change on a record that already has a pair, detected by a poll
     * tick and carried by that tick's own run of the same pass (LINK-20, APL-8).
     */
    APPLICATION
}
