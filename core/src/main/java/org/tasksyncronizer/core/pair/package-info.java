/**
 * {@code entity_pair}: the persistent 1:1 identity between a record in the
 * organization's own system and its counterpart in an external system (F13),
 * and the state machine every other capability drives transitions on (D12).
 *
 * <p><b>Identity is 1:1 and guarded structurally.</b> Within one flow and
 * selection, at most one pair names a given record on a side, and each side
 * is guarded independently by a unique index. A pair whose counterpart does not
 * exist yet names no record on that side, and any number of such pairs coexist;
 * what cannot coexist is two pairs naming the same existing record. The
 * cardinality of an individual link field is a different axis entirely, owned
 * by links-attachments — an entity linking to three others is still exactly one
 * pair.
 *
 * <p><b>Seven states, closed.</b> {@code PENDING}, {@code SYNCED},
 * {@code NEEDS_ATTENTION}, {@code DEFERRED}, {@code DELETED}, {@code ERROR},
 * {@code SKIPPED} — and a transition outside the set
 * {@link org.tasksyncronizer.core.pair.PairTransitions} defines is rejected,
 * raising and writing nothing. It is never reported as a successful no-op: a
 * missing transition is a defect in the calling capability, and it has to
 * surface while that capability is being written. Where this bites concretely
 * is {@code DELETED}, reachable from {@code SYNCED} alone.
 *
 * <p><b>No transition removes a row.</b> {@code DELETED} is a state, not a
 * missing row, because the platform's operator model rests on every pair being
 * answerable in SQL — a pair whose row vanished would be indistinguishable from
 * one that never existed. Purging a tombstone whose retention period elapsed
 * (D23) is deletions' own lifecycle step, off the transition path, and this
 * package neither performs nor forbids it.
 *
 * <p><b>What this package does not own is why any transition happens.</b> Why a
 * conflict cannot be settled, how a failure is classified, what a dependency
 * is, what a restore flag means — each belongs to the capability that defines
 * it. The state set and the shape of the transition live here; the trigger's
 * internal logic does not.
 *
 * <p><b>Deferral is coupled to recorded operations, not to a timeout.</b> A
 * pair enters {@code DEFERRED} exactly when a deferred operation is recorded
 * for it, from {@code PENDING} or {@code SYNCED}, and leaves for the state it
 * was deferred from once every such operation has been <em>resolved</em>.
 * Resumption follows the dependency's appearance being recorded, never a
 * scheduled recheck re-probing it (D28), and is applied by a job of the pair's
 * own flow — the observer is frequently another flow's job, holding the wrong
 * lock. The {@code pending_operation} table itself belongs to
 * links-attachments; this package sees it only through
 * {@link org.tasksyncronizer.core.pair.DeferredOperations}.
 *
 * <p><b>One TTL, clocked from the oldest unresolved wait.</b> The deferred-work
 * TTL is a single per-flow value declared in this capability's own
 * configuration section (D30), governing both the pair and the operations
 * behind it. It is reckoned from the pair's oldest unresolved operation rather
 * than from its entry into {@code DEFERRED}, because a pair accumulates and
 * sheds dependencies without transitioning. Expiry closes every operation the
 * pair still has, marking them abandoned — and abandoned is deliberately not
 * resolution, or clearing those rows would resume the pair instead of moving it
 * to {@code ERROR}.
 *
 * <p><b>Every write travels the flow job's own connection</b> (D34). Each
 * method of {@link org.tasksyncronizer.core.pair.PairLifecycle} takes the
 * caller's {@code DSLContext} and none opens one of its own, so a pair's
 * transition and its canonical snapshot are one unit of work under one
 * advisory lock. Exclusivity is per flow, not per row: no row-level locking is
 * added, and no second locking scheme exists.
 *
 * <p><b>Incidents go to the one intake point, and this package keeps none of
 * its own.</b> A skip rule that could not be evaluated (PAIR-6.3) and the D30
 * alert on a deferred pair past its TTL are raised through
 * {@code operator-console}'s {@code IncidentIntake} (OPS-6), which stores them.
 * A second store here would give an operator two answers to "what is open" —
 * the reason the rule was written before that capability existed, and the reason
 * it still holds now that it has landed.
 */
package org.tasksyncronizer.core.pair;
