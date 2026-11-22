package org.tasksyncronizer.core.operatorconsole;

/**
 * Whether an incident is about one record or about the whole flow (OPS-3).
 *
 * <p><b>Derived, never stored.</b> A pair-level incident names a pair and a
 * flow-level one does not, so the level is that column read; carried as a
 * second field beside it, the two could disagree — and two fields that can
 * disagree eventually do.
 *
 * <p>The distinction is not cosmetic. The threshold (OPS-11) counts distinct
 * pairs against one cause, so an incident with no pair would never trip it, and
 * a flow whose credentials were revoked would keep ticking for ever — exactly
 * the case the threshold exists for. A flow-level incident therefore stops its
 * flow at once, with no threshold to reach: there is nothing to count, and
 * nothing to gain by repeating.
 */
public enum IncidentLevel {
    PAIR,
    FLOW
}
