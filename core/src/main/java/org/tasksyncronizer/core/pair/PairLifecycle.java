package org.tasksyncronizer.core.pair;

import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The one entry point through which {@code entity_pair} state moves (D12).
 *
 * <p><b>Every method takes the caller's {@link DSLContext} and there is no
 * overload that omits it.</b> That context is the connection holding the
 * flow's advisory lock, and a write issued over any other connection is
 * outside that lock — the cross-node interleaving D34 describes as rare,
 * non-reproducible discrepancies. A convenience overload that opened its own
 * connection would make that defect a one-character mistake, so none exists
 * and this class holds no {@link javax.sql.DataSource}.
 *
 * <p>What this class does <em>not</em> own is why any transition happens. A
 * conflict that cannot be settled, a failure's classification, what a
 * dependency is, what a restore flag means — each belongs to the capability
 * that defines it. This owns the state set, the shape of the transition, and
 * the refusal of anything outside it.
 */
public final class PairLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(PairLifecycle.class);

    private final EntityPairRepository pairs = new EntityPairRepository();
    private final FormerExternalIdRepository formerIds = new FormerExternalIdRepository();
    private final RestoreCarriers carriers = new RestoreCarriers();
    private final Clock clock;
    private final DeferredOperations deferredOperations;

    public PairLifecycle(Clock clock, DeferredOperations deferredOperations) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.deferredOperations = Objects.requireNonNull(deferredOperations, "deferredOperations");
    }

    /**
     * A newly discovered candidate pair, in {@link PairState#PENDING} (D12),
     * born carrying the permit to create its counterpart (PAIR-25.5).
     */
    public EntityPair createPending(DSLContext dsl, EntityPairIdentity identity) {
        return pairs.createPending(dsl, identity, clock.instant());
    }

    /**
     * Takes the permit to create away, in a commit of its own, immediately
     * before the creation path issues {@code create} (PAIR-25, IL-8).
     *
     * <p><b>Before the external call and never after it</b>, which is the same
     * ordering as "the pair is written before its counterpart": an interruption
     * before this leaves the permit, and the creation is safely issued again;
     * an interruption after it leaves the honest uncertainty of IL-8.2. Cleared
     * by the answer instead, the permit outlived a process that died between
     * the external write and the recording of the id, and the next pass issued
     * a second {@code create} (F13).
     *
     * <p>Deliberately not wrapped in a unit of work with anything: on the
     * locked job's plain connection it is a commit of its own, and it must stay
     * one — rolled back together with something that runs after the
     * {@code create}, it would hand the permit back to a pair whose creation
     * may have written.
     */
    public void consumeCreatePermit(DSLContext dsl, UUID pairId) {
        pairs.clearCreatePermit(dsl, pairId);
    }

    /**
     * Gives the permit back to a pair whose reservation is kept, after an
     * outcome that says nothing was written: the {@code create} was never
     * issued (IL-8.4), or the account was refused before anything reached the
     * target system (IL-8.6) — PAIR-25.8.
     *
     * @throws IllegalStateException if the pair is not a bare {@code PENDING}
     *         reservation — a pair naming its counterpart never carries a
     *         permit
     */
    public void restoreCreatePermit(DSLContext dsl, UUID pairId) {
        if (!pairs.grantCreatePermit(dsl, pairId, clock.instant())) {
            throw new IllegalStateException(
                    "entity_pair " + pairId + " is not a bare PENDING reservation; a permit on it would"
                            + " let a create run for a pair that stands for something");
        }
    }

    /**
     * Records the counterpart a {@code create} returned onto the pair reserved
     * for it (IL-8.1, PAIR-22) — leaving the pair without a permit, which a
     * pair naming its counterpart may never carry (PAIR-25.3).
     *
     * @see EntityPairRepository#recordCounterpart
     */
    public EntityPair recordCounterpart(DSLContext dsl, UUID pairId, SideLabel side, String externalId) {
        return pairs.recordCounterpart(dsl, pairId, side, externalId);
    }

    /**
     * Records that the receiving system refused this pair's creation by name:
     * {@code PENDING -> ERROR} and the permit to create, in one statement
     * (PAIR-25, IL-8.5).
     *
     * <p>The permit is what later lets the creation path issue a second
     * {@code create} for the pair (IL-21), so it is set here, by the named
     * refusal the connector alone could give — never by an operator's decision,
     * a runbook's SQL or an inference from the incident store. Set without the
     * knowledge in hand, it stakes a silent duplicate (F13).
     *
     * @throws IllegalStateException if the pair is not a bare {@code PENDING}
     *         reservation — a pair naming its counterpart carries no permit
     */
    public EntityPair refuseCreation(DSLContext dsl, UUID pairId) {
        EntityPair pair = require(dsl, pairId);
        PairTransitions.requireAllowed(pair.state(), PairState.ERROR);
        EntityPair refused = pairs.markCreationRefused(dsl, pairId, clock.instant())
                .orElseThrow(() -> new IllegalStateException(
                        "entity_pair " + pairId + " is not the bare PENDING reservation a refused"
                                + " creation leaves behind; permitting it would let a second create run"
                                + " for a pair that stands for something"));
        LOG.debug("Pair {} of flow {}: PENDING -> ERROR (creation refused)", refused.id(), refused.flowId());
        return refused;
    }

    /**
     * Returns a suppressed pair to {@code PENDING} because its rule stopped
     * matching (PAIR-7), carrying the permit to create in the same statement
     * (PAIR-25.9).
     *
     * <p>A suppressed pair is always one for which no {@code create} was
     * issued — the skip decision is taken before it (IL-8) — and that is what
     * the permit records. Released without it, the pair in {@code PENDING}
     * naming no counterpart reads as a creation that may have written, and no
     * creation path takes it: the dead end issue #91 measured on live stands.
     *
     * @throws IllegalPairTransitionException if D12 draws no such edge
     * @throws IllegalStateException if the pair left {@code SKIPPED} between
     *         reading it and writing the release
     */
    public EntityPair releaseFromSkip(DSLContext dsl, UUID pairId) {
        EntityPair pair = require(dsl, pairId);
        PairTransitions.requireAllowed(pair.state(), PairState.PENDING);
        EntityPair released = pairs.releaseSkipped(dsl, pairId, clock.instant())
                .orElseThrow(() -> new IllegalStateException(
                        "entity_pair " + pairId + " left " + pair.state() + " between reading it and"
                                + " releasing it; only this flow's locked job may write it (D34)"));
        LOG.debug("Pair {} of flow {}: SKIPPED -> PENDING (rule no longer matches)",
                released.id(), released.flowId());
        return released;
    }

    /**
     * Releases a reservation whose creation never happened: the pair is deleted
     * if it is still {@code PENDING} and still names one side only.
     *
     * <p>The counterpart of {@link #createPending} for the ordering a creation
     * runs in — the pair is written first, so that a crash between it and the
     * external {@code create} leaves a recorded uncertainty rather than an
     * entity nothing names. That uncertainty is only real once the call was
     * made. A creation that failed before it (a rate limit, an open circuit, a
     * source that could not be read) wrote nothing anywhere, and a pair kept
     * for it would tell the next batch that this record was handled and an
     * operator to go looking for an entity that does not exist.
     *
     * <p>Not a transition, and not a general delete: it refuses — by leaving
     * the row alone — a pair that has moved state or gained a counterpart since
     * it was reserved.
     *
     * @throws IllegalStateException if the pair is no longer a bare
     *         reservation, which means the caller is deleting something else
     */
    public void releaseReservation(DSLContext dsl, UUID pairId) {
        if (!pairs.deleteReservation(dsl, pairId)) {
            throw new IllegalStateException(
                    "entity_pair " + pairId + " is no longer the bare PENDING reservation it was created"
                            + " as; releasing it now would delete a pair that stands for something");
        }
    }

    /**
     * Moves a pair to {@code target}.
     *
     * <p>{@code SKIPPED} and {@code DEFERRED} are refused as targets, and as
     * <em>sources</em> too. Both directions are the same rule: those two states
     * carry more than the state column — {@code skip_config_version}, the
     * permit a release grants, {@code deferred_from}, and the operation rows
     * behind a deferral — and only the methods that own that extra state can
     * enter or leave them coherently. A bare
     * {@code transition(dsl, id, SYNCED)} on a deferred pair would pass D12
     * (that transition exists), null out {@code deferred_from}, and mark as
     * synchronized a pair that was deferred out of {@code PENDING} and so was
     * never created — while its unresolved operation rows stayed open to block
     * the next deferral.
     *
     * @throws IllegalPairTransitionException if D12 defines no such transition
     *         — a defect in the caller, never a silent no-op
     * @throws UnknownEntityPairException if no such pair exists
     */
    public EntityPair transition(DSLContext dsl, UUID pairId, PairState target) {
        Objects.requireNonNull(target, "target");
        if (target == PairState.SKIPPED) {
            throw new IllegalArgumentException(
                    "entering SKIPPED records the configuration version the pair was suppressed"
                            + " under (D69); use skip(dsl, pairId, configVersion)");
        }
        if (target == PairState.DEFERRED) {
            throw new IllegalArgumentException(
                    "entering DEFERRED records the state the pair returns to and the dependency it"
                            + " waits on; use defer(dsl, pairId, dependency)");
        }
        if (target == PairState.PENDING) {
            throw new IllegalArgumentException(
                    "a pair that has a counterpart enters PENDING only by being rebound for a restore,"
                            + " which clears the side's number, resets the snapshot and grants the permit"
                            + " to create in the same unit of work — use rebindForRestore(dsl, pairId,"
                            + " lost, reason) (PAIR-27). A stuck pair goes back to PENDING by"
                            + " retry(dsl, pairId), a suppressed one by releaseFromSkip(dsl, pairId)");
        }
        EntityPair pair = require(dsl, pairId);
        if (pair.state() == PairState.ERROR || pair.state() == PairState.NEEDS_ATTENTION) {
            throw new IllegalArgumentException(
                    "entity_pair " + pairId + " is " + pair.state() + "; where a stuck pair goes"
                            + " back to depends on whether it ever had a snapshot, and that choice"
                            + " is a rule rather than a caller's — use retry(dsl, pairId) (PAIR-24)."
                            + " Entering these states is open, because parking a pair records"
                            + " nothing besides the state; leaving them is not.");
        }
        if (pair.state() == PairState.SKIPPED) {
            throw new IllegalArgumentException(
                    "entity_pair " + pairId + " is SKIPPED; leaving SKIPPED also grants the permit to"
                            + " create its counterpart, which only the release carries — use"
                            + " releaseFromSkip(dsl, pairId) (PAIR-7, PAIR-25)");
        }
        if (pair.state() == PairState.DEFERRED) {
            throw new IllegalArgumentException(
                    "entity_pair " + pairId + " is DEFERRED; leaving DEFERRED also settles the"
                            + " operations that put it there, and which state it returns to is"
                            + " recorded on the pair — use resumeReadyPairs(dsl, flowId) for a"
                            + " dependency that appeared, expireDeferredPairs(dsl, flowId, ttl)"
                            + " for one that never did, or markDeleted(dsl, pairId) for a pair"
                            + " whose record is gone from both sides");
        }
        return apply(dsl, pair, target, null, null);
    }

    /**
     * Makes a pair a tombstone: the record is gone from both sides, so the pair
     * moves to {@code DELETED} and its row stays (DEL-2, DEL-3, PAIR-16).
     *
     * <p><b>One entry point for four source states, and that is the point.</b>
     * A pair found deleted on both sides may be resting in {@code SYNCED},
     * {@code NEEDS_ATTENTION}, {@code ERROR} or {@code DEFERRED} — the argument
     * about values has lost its subject, the failure's cause went with the
     * records, the wait is for a target that no longer exists. D12 drew
     * {@code DELETED} from {@code SYNCED} alone only because nothing detected a
     * deletion; routing such a pair through {@code SYNCED} is not the
     * alternative, because it would record "the sides agree" about a pair
     * neither side has and present it to the tick as synchronized for an
     * instant.
     *
     * <p><b>From {@code DEFERRED} it closes the pair's operations in the same
     * unit of work</b> (PAIR-19.4), which is why this is a method here rather
     * than a target the general {@link #transition} accepts. Rows left open
     * against a {@code DELETED} pair are work nothing will ever execute: the
     * expiry sweep does not look at that state, and PAIR-10 forbids recording
     * any further wait for it. Ordered transition-first inside the unit for the
     * same reason expiry is — should the two ever come apart, a {@code DELETED}
     * pair with stale rows is recoverable, whereas a pair still {@code DEFERRED}
     * with nothing unresolved is resumed by the next tick as though every
     * dependency had appeared.
     *
     * <p>{@code SKIPPED} and {@code PENDING} are refused by D12's own table, and
     * each for a reason of its own. A suppressed pair has no counterpart, so
     * there is nothing to carry and nothing to make a tombstone of (DEL-3.4). A
     * {@code PENDING} pair may never have had a second side at all, and a
     * tombstone means the record is gone from <em>both</em>: its outcome is
     * {@code ERROR} with {@code CREATE_UNCONFIRMED}, decided by the pass that
     * found it (DEL-14).
     *
     * @throws IllegalPairTransitionException if the pair is in a state D12 draws
     *         no such edge from
     * @throws UnknownEntityPairException if no such pair exists
     */
    public EntityPair markDeleted(DSLContext dsl, UUID pairId) {
        EntityPair pair = require(dsl, pairId);
        if (pair.state() != PairState.DEFERRED) {
            return apply(dsl, pair, PairState.DELETED, null, null);
        }
        // Checked before anything is closed, so a refused deletion leaves the
        // pair's waits exactly as they were. (It cannot fail today — D12 draws
        // the edge — but the check costs nothing and the ordering is the rule
        // every other method here follows.)
        PairTransitions.requireAllowed(pair.state(), PairState.DELETED);
        Instant now = clock.instant();
        return inOneUnitOfWork(dsl, unit -> {
            EntityPair deleted = apply(unit, pair, PairState.DELETED, null, null);
            deferredOperations.closeAsAbandoned(unit, pairId, now);
            return deleted;
        });
    }

    /**
     * Rebinds a pair for a restore: the record it named on {@code lost} is gone,
     * and the pair becomes a reservation of its surviving side, to be created
     * again by the one creation path there is (PAIR-27, RST-4, D152).
     *
     * <p><b>One unit of work, and every part of it is load-bearing.</b> The
     * former number goes to the journal (RST-6); the number on the pair is
     * cleared; the snapshot is reset whole, so the pair reads as never
     * canonized — kept, a refused re-creation would be retried back to
     * {@code SYNCED} with no counterpart (PAIR-24); the carriers of the lost side
     * and the pair's replay progress go (RST-8, IL-23); the pair's own waits are
     * closed; every pair of the flow linking to this one loses it from its
     * baseline and owes the surviving side a re-read, so the ordinary comparison
     * carries the link back once the target has a number (RST-7, D151's caveat);
     * and the pair gets the permit to create (PAIR-25.10) and moves to
     * {@code PENDING}. Torn, it leaves a pair the next tick reads as "the
     * counterpart exists" with the number already gone, or a permit on a pair
     * still carrying the old baseline.
     *
     * <p><b>The permit is the core's to set here</b>: the counterpart the pair
     * named is confirmed gone — by an empty addressed read or by the
     * reconciliation's enumeration — and nothing new has been created. What
     * decides that a restore is to be done is the caller's (the flag, the
     * direction, the master rule); this method owns the shape of the
     * rebinding, as {@link #markDeleted} owns the shape of a tombstone.
     *
     * <p>From {@code SYNCED}, {@code DEFERRED} or {@code DELETED} and nowhere
     * else. A pair an operator holds ({@code ERROR}, {@code NEEDS_ATTENTION}) is
     * released by a retry first, which is how a verdict reaches a restore
     * (RST-2.4); a pair in {@code PENDING} or {@code SKIPPED} has no counterpart
     * to lose.
     *
     * @return the pair as it now stands — {@code PENDING}, naming its surviving
     *         side only
     * @throws IllegalPairTransitionException if the pair is in a state the
     *         rebinding does not leave from
     * @throws IllegalStateException if {@code lost} names no record, or the
     *         surviving side names none either
     */
    public EntityPair rebindForRestore(DSLContext dsl, UUID pairId, SideLabel lost, RestoreReason reason) {
        Objects.requireNonNull(lost, "lost");
        Objects.requireNonNull(reason, "reason");
        EntityPair pair = require(dsl, pairId);
        if (!REBOUND_FROM.contains(pair.state())) {
            throw new IllegalPairTransitionException(pair.state(), PairState.PENDING);
        }
        PairTransitions.requireAllowed(pair.state(), PairState.PENDING);
        String lostId = pair.identity().idOn(lost);
        String survivingId = pair.identity().idOn(lost.other());
        if (lostId == null || survivingId == null) {
            throw new IllegalStateException(
                    "entity_pair " + pairId + " does not name a record on both sides; a restore rebinds"
                            + " a pair whose record is gone on side " + lost + " and alive on side "
                            + lost.other());
        }
        Instant now = clock.instant();
        EntityPair rebound = inOneUnitOfWork(dsl, unit -> {
            formerIds.record(unit, new FormerExternalId(
                    pair.identity().flowId(), pair.identity().selection(), pairId, lost, lostId, now, reason));
            EntityPair written = pairs.rebindForRestore(unit, pairId, pair.state(), lost, now)
                    .orElseThrow(() -> new IllegalStateException(
                            "entity_pair " + pairId + " left " + pair.state() + " between reading it and"
                                    + " rebinding it; only this flow's locked job may write it (D34)"));
            carriers.clear(unit, pair, lost, lostId, survivingId);
            List<UUID> referencing = pairs.withdrawLinkTarget(unit, pair.identity().flowId(), pairId);
            pairs.recordRereadOwed(unit, pair.identity().flowId(), referencing, lost.other(), now);
            // Last, so that everything before it is rolled back with it should
            // it fail: the operations sit behind a port that may not share this
            // unit's transaction.
            deferredOperations.closeAsAbandoned(unit, pairId, now);
            return written;
        });
        LOG.debug("Pair {} of flow {}: {} -> PENDING (rebound for a restore on side {}, {})",
                pairId, rebound.flowId(), pair.state(), lost, reason);
        return rebound;
    }

    private static final java.util.Set<PairState> REBOUND_FROM =
            java.util.EnumSet.of(PairState.SYNCED, PairState.DEFERRED, PairState.DELETED);

    /**
     * Puts a pair stuck in {@code ERROR} or {@code NEEDS_ATTENTION} back to
     * work, choosing where it goes by whether it ever had a snapshot (PAIR-24).
     *
     * <p><b>The choice is here and not at the call site.</b> Two callers each
     * deciding for themselves would eventually differ, and the difference would
     * not be detectable afterwards: the pair would simply have been created a
     * second time, with a first snapshot taken from the state that second
     * creation applied (D87), and every later three-way comparison made against
     * the wrong baseline.
     *
     * <p><b>A pair with a snapshot goes back to {@code SYNCED}</b>, which is not
     * a claim that the two sides are equal. {@code SYNCED} means "no open
     * problem" (PAIR-5). The snapshot is deliberately <em>not</em> advanced, so
     * whatever failed to transfer stays outstanding and the next tick finds it
     * again — the same mechanic PAIR-6 uses for a suppressed operation (D106).
     *
     * <p><b>A pair with no snapshot goes back to {@code PENDING}</b>: its
     * creation never completed, so the creation path is what has to run. That is
     * the one transition D12 gained for this ({@code ERROR -> PENDING}), and
     * {@code PENDING} is emphatically not a general "try again" state — a pair
     * that had been {@code SYNCED} sent there would be created all over again.
     *
     * @throws IllegalArgumentException if the pair is not stuck. A pair that is
     *         working has nothing to retry, and answering "done" would tell an
     *         operator their decision took effect on something it did not touch
     */
    public EntityPair retry(DSLContext dsl, UUID pairId) {
        EntityPair pair = require(dsl, pairId);
        if (pair.state() != PairState.ERROR && pair.state() != PairState.NEEDS_ATTENTION) {
            throw new IllegalArgumentException(
                    "entity_pair " + pairId + " is " + pair.state() + ", which is not stuck;"
                            + " a retry applies to ERROR and NEEDS_ATTENTION (PAIR-24)");
        }
        PairState target = pairs.hasSnapshot(dsl, pairId) ? PairState.SYNCED : PairState.PENDING;
        return apply(dsl, pair, target, null, null);
    }

    /**
     * A {@link #retry} that owes {@code side} a re-read in the same unit of work
     * (PAIR-24, PAIR-26, D150).
     *
     * <p>What moves a pair is a record passing through the applying half, and a
     * poll tick delivers only the records of its overlap window: a retried pair
     * whose record lies behind the cursor is found again by nothing. So a
     * verdict on its incident owes the read, and the two writes are one unit of
     * work — torn, they leave a pair back in {@code SYNCED} owing nothing, which
     * is exactly where no verdict is carried out any more. A pair the retry
     * sends back to {@code PENDING} owes nothing: the creation path is its
     * executor (IL-21), and the statement's own state condition says so.
     *
     * @param side the side the incident names, or null for both
     */
    public EntityPair retryOwingReread(DSLContext dsl, UUID pairId, SideLabel side) {
        return inOneUnitOfWork(dsl, unit -> {
            EntityPair retried = retry(unit, pairId);
            pairs.recordRereadOwed(unit, retried.flowId(), List.of(pairId), side, clock.instant());
            return retried;
        });
    }

    /**
     * Owes {@code side} of these pairs a re-read — both sides where it is null
     * (PAIR-26, D150). The pairs in {@code SYNCED} and {@code DEFERRED} owe; a
     * pair in any other state does not, and a pair stuck in {@code ERROR} or
     * {@code NEEDS_ATTENTION} owes through {@link #retryOwingReread} instead.
     *
     * @return how many pairs now owe
     */
    public int oweReread(DSLContext dsl, UUID flowId, Collection<UUID> pairIds, SideLabel side) {
        return pairs.recordRereadOwed(dsl, flowId, pairIds, side, clock.instant());
    }

    /**
     * Owes {@code side} of one pair a re-read from now, moving a standing debt
     * forward (LINK-14.3) — see {@link EntityPairRepository#recordRereadOwedFrom}.
     */
    public void oweRereadAfresh(DSLContext dsl, UUID pairId, SideLabel side) {
        pairs.recordRereadOwedFrom(dsl, pairId, side, clock.instant());
    }

    /**
     * Owes {@code side} of a tombstone a re-read — the one debt a pair in
     * {@code DELETED} carries: an operator decided to restore the record served
     * again under it, and the restore is met when that record is read (DEC-4,
     * RST-3). Kept apart from {@link #oweReread}, whose states a tombstone is
     * deliberately not among.
     */
    public void oweRereadOfATombstone(DSLContext dsl, UUID pairId, SideLabel side) {
        pairs.recordRereadOwedOfATombstone(dsl, pairId, side, clock.instant());
    }

    /**
     * Suppresses a {@code PENDING} pair's creation, recording the flow's
     * configuration version it was suppressed under so a later tick running a
     * different version re-evaluates it even if the record never changes (D69).
     */
    public EntityPair skip(DSLContext dsl, UUID pairId, long configVersion) {
        return apply(dsl, require(dsl, pairId), PairState.SKIPPED, null, configVersion);
    }

    /**
     * Re-records the configuration version a still-suppressed pair has now been
     * evaluated under, leaving it in {@code SKIPPED} (D69).
     *
     * <p>Not a transition — the pair does not move, and D12 defines no
     * {@code SKIPPED -> SKIPPED}. What it does is stop
     * {@link #skippedPairsToReevaluate} offering the same pair on every
     * subsequent tick: the sweep exists to catch a rule edit once, not to
     * re-evaluate the whole suppressed population for ever.
     */
    public EntityPair recordSkipEvaluatedUnder(DSLContext dsl, UUID pairId, long configVersion) {
        EntityPair pair = require(dsl, pairId);
        if (pair.state() != PairState.SKIPPED) {
            throw new IllegalStateException(
                    "entity_pair " + pairId + " is " + pair.state() + ", not SKIPPED;"
                            + " skip_config_version qualifies SKIPPED and nothing else");
        }
        return pairs.updateSkipConfigVersion(dsl, pairId, configVersion)
                .orElseThrow(() -> new UnknownEntityPairException(pairId));
    }

    /**
     * Records that every suppressed pair naming {@code side} alone has been
     * considered under {@code configVersion}, without judging any of them —
     * what the D69 sweep does for a side the document declares unpolled, whose
     * records nothing reads any more (CD-21).
     *
     * <p>A stamp and not a verdict, exactly as {@link #recordSkipEvaluatedUnder}
     * is: the pairs stay {@code SKIPPED}, and the next edit of the document —
     * the flag coming back above all — offers every one of them again.
     *
     * @return how many pairs were stamped
     */
    public int recordSkipEvaluatedUnderOnSide(
            DSLContext dsl, UUID flowId, SideLabel side, long configVersion) {
        return pairs.stampSkippedOnSide(dsl, flowId, side, configVersion);
    }

    /**
     * The flow's suppressed pairs D69 says to re-evaluate even though their
     * records never appeared in a change set: those recorded under a
     * configuration version other than the one this tick is running.
     *
     * <p>Keyed to the version a tick <em>runs under</em>, never to a save
     * event. The save path deliberately holds no flow lock and so must not
     * write {@code entity_pair} rows, and a configuration edit does not reach a
     * running flow until a restart (F12 and D81 are not delivered). The tick
     * that first sees a superseded version is therefore the first tick after
     * the deployment picked the edit up — and this stays correct unchanged once
     * runtime reload lands, because the trigger is already "the version I am
     * running".
     *
     * <p>The reference-data half of D69 — a user directory or discovered schema
     * a rule reads changing without a configuration edit — is operator-console's
     * cause-fix signal and is deliberately not reinvented here. Until it lands,
     * such a rule takes effect when its record next appears in a change set.
     *
     * @param limit the most pairs to return. Required rather than defaulted:
     *              the caller reads one external record per pair and cannot get
     *              through an unbounded set inside one tick, and a bound it
     *              applied afterwards would leave this query selecting and
     *              hydrating the whole suppressed population every tick
     */
    public List<EntityPair> skippedPairsToReevaluate(
            DSLContext dsl, UUID flowId, long configVersion, int limit) {
        return pairs.findSkippedUnderOtherConfigVersion(dsl, flowId, configVersion, limit);
    }

    /**
     * Records that {@code pairId} waits on {@code dependency}, and couples that
     * to its state.
     *
     * <p>A pair in {@code PENDING} or {@code SYNCED} moves to {@code DEFERRED},
     * remembering where to return. A pair already in {@code DEFERRED} simply
     * takes on a further dependency — an accumulation, not a transition.
     *
     * <p>A pair in any of the four parked states — {@code NEEDS_ATTENTION},
     * {@code ERROR}, {@code SKIPPED}, {@code DELETED} — is refused. Such a pair
     * is waiting on an operator, a root-cause fix, a rule that stops matching,
     * or nothing at all, not on a dependency; a reprocessing attempt that
     * cannot complete for want of one (the D69 retry of an {@code ERROR} pair
     * above all) has to leave it parked as it was, to be attempted again,
     * rather than move it to {@code DEFERRED} and overwrite why it was parked.
     *
     * <p>The recorded operation and the pair's move to {@code DEFERRED} are one
     * unit of work. Half of it is not a lesser version of the whole: a pair
     * left in {@code DEFERRED} with nothing recorded reads to
     * {@link #resumeReadyPairs} as "every dependency appeared" and is resumed
     * into writing the broken link F11 defers to avoid.
     *
     * @throws IllegalPairTransitionException if the pair is in a parked state
     */
    public EntityPair defer(DSLContext dsl, UUID pairId, String dependency) {
        EntityPair pair = require(dsl, pairId);
        if (pair.state() == PairState.DEFERRED) {
            deferredOperations.record(dsl, pairId, dependency, clock.instant());
            return pair;
        }
        // Raises for every parked state, because D12 draws DEFERRED only from
        // PENDING and SYNCED — the refusal is the state machine's own, not a
        // second rule stated here. Checked before anything is recorded, so a
        // refused deferral leaves no orphan row behind either.
        PairTransitions.requireAllowed(pair.state(), PairState.DEFERRED);
        return inOneUnitOfWork(dsl, unit -> {
            deferredOperations.record(unit, pairId, dependency, clock.instant());
            return apply(unit, pair, PairState.DEFERRED, pair.state(), null);
        });
    }

    /**
     * Records a dependency as available. The entry point a dependency's owner
     * calls — including from another flow's job, which is why it writes no
     * {@code entity_pair} row (D28, D34).
     */
    public void dependencyAvailable(DSLContext dsl, UUID operationId) {
        deferredOperations.markResolved(dsl, operationId, clock.instant());
    }

    /**
     * Applies what has been recorded: every {@code DEFERRED} pair of this flow
     * with nothing left unresolved returns to the state it was deferred from.
     *
     * <p>Called from a job of the pair's own flow — within the same tick when
     * the dependency appeared inside that job, on the next tick otherwise. It
     * applies records; it never re-probes a dependency to find out whether it
     * has become available (D28).
     *
     * @return the pairs that resumed
     */
    public List<EntityPair> resumeReadyPairs(DSLContext dsl, UUID flowId) {
        // One question for the whole flow, not one per pair. A backfill runs
        // this sweep on every batch against a deferred population that grows
        // with the load, all of it under the flow's advisory lock.
        Map<UUID, Instant> waiting = deferredOperations.oldestUnresolvedByPair(dsl, flowId);
        List<EntityPair> resumed = new ArrayList<>();
        for (EntityPair pair : pairs.findByState(dsl, flowId, PairState.DEFERRED)) {
            if (!waiting.containsKey(pair.id())) {
                resumed.add(apply(dsl, pair, pair.deferredFrom(), null, null));
            }
        }
        return List.copyOf(resumed);
    }

    /**
     * Expires this flow's deferred pairs whose wait exceeded {@code ttl} (D30).
     *
     * <p>The clock is the pair's <em>oldest unresolved</em> operation, not its
     * entry into {@code DEFERRED}. A pair accumulates and sheds dependencies
     * without transitioning, so an entry-time clock would expire a pair every
     * one of whose live waits is still well inside the TTL — the same
     * disagreement between a pair and its operations that D30 collapses the two
     * TTL <em>values</em> to prevent, reintroduced through the clock.
     *
     * <p>Expiring closes <em>every</em> operation the pair still has, marking
     * them abandoned. A younger row left recorded against a pair now in
     * {@code ERROR} claims a wait nothing will ever honor, since resumption
     * acts only on a deferred pair; and it loses nothing by being closed,
     * because the D69 retry records its dependencies afresh once the pair is
     * back in a working state.
     *
     * <p>Both writes are one unit of work, per pair. A closed-but-not-expired
     * pair is the outcome {@link DeferredOperations#closeAsAbandoned} exists to
     * forbid — {@code DEFERRED} with nothing unresolved, which the next tick
     * resumes as though the dependency had arrived.
     *
     * @return what expired, and what each pair had been waiting on. The
     *         dependencies are read <em>before</em> the rows are abandoned and
     *         handed back rather than left for the caller to look up: after
     *         this returns there is nothing unresolved to look up, and an
     *         incident that could not say what the pair waited for would send
     *         an operator to a pair with no clue why (D30, OPS-6.2)
     */
    public List<ExpiredDeferral> expireDeferredPairs(DSLContext dsl, UUID flowId, Duration ttl) {
        Objects.requireNonNull(ttl, "ttl");
        Instant now = clock.instant();
        Instant cutoff = now.minus(ttl);
        List<ExpiredDeferral> expired = new ArrayList<>();

        Map<UUID, Instant> waiting = deferredOperations.oldestUnresolvedByPair(dsl, flowId);
        for (EntityPair pair : pairs.findByState(dsl, flowId, PairState.DEFERRED)) {
            Instant oldestUnresolved = waiting.get(pair.id());
            if (oldestUnresolved == null || !oldestUnresolved.isBefore(cutoff)) {
                continue;
            }
            // One event, not two verdicts about the same wait: the pair's
            // expiry and the abandonment of its operations happen together.
            // Ordered transition-first inside that unit for the same reason
            // the unit exists — should the two ever come apart, an ERROR pair
            // with stale rows is recoverable, whereas a pair still DEFERRED
            // with nothing unresolved is resumed by the next tick as though
            // every dependency had appeared.
            List<String> dependencies = deferredOperations.unresolvedFor(dsl, pair.id()).stream()
                    .map(DeferredOperation::dependency)
                    .toList();
            EntityPair errored = inOneUnitOfWork(dsl, unit -> {
                EntityPair moved = apply(unit, pair, PairState.ERROR, null, null);
                deferredOperations.closeAsAbandoned(unit, pair.id(), now);
                return moved;
            });
            expired.add(new ExpiredDeferral(errored, dependencies, oldestUnresolved));
            LOG.warn("Deferred pair {} of flow {} exceeded the deferred-work TTL of {} and was"
                            + " abandoned; waiting on {} (D30)",
                    pair.id(), flowId, ttl, dependencies);
        }
        return List.copyOf(expired);
    }

    /**
     * Runs {@code work} as one unit, on the caller's own connection.
     *
     * <p>{@link org.tasksyncronizer.core.orchestration.FlowLock} hands a
     * handler a plain connection, not a transaction, so two writes issued
     * through it commit independently unless something scopes them. Where this
     * capability writes an {@code entity_pair} row and a deferred-operation row
     * for the same event, that scope is here rather than left to the caller.
     * Nesting is fine: a handler that already opened a transaction gets a
     * savepoint, and the flow's advisory lock is session-scoped, so it is
     * unaffected either way.
     */
    private <T> T inOneUnitOfWork(DSLContext dsl, Function<DSLContext, T> work) {
        return dsl.transactionResult(configuration -> work.apply(DSL.using(configuration)));
    }

    private EntityPair require(DSLContext dsl, UUID pairId) {
        return pairs.find(dsl, pairId).orElseThrow(() -> new UnknownEntityPairException(pairId));
    }

    private EntityPair apply(
            DSLContext dsl, EntityPair pair, PairState target,
            PairState deferredFrom, Long skipConfigVersion) {

        PairTransitions.requireAllowed(pair.state(), target);
        Optional<EntityPair> written = pairs.updateState(
                dsl, pair.id(), pair.state(), target, deferredFrom, skipConfigVersion, clock.instant());
        // Every move of the D12 machine passes here, which is why the line is
        // here and not at each of the dozen callers that reach one. It is the
        // platform's central invariant and was, until this, entirely invisible:
        // a pair that ended a day in NEEDS_ATTENTION left no record of what it
        // had been before, so "when did this stop working" was answerable only
        // from `state_entered_at` — one timestamp, overwritten by the next
        // move.
        //
        // DEBUG rather than INFO: a backfill moves a pair per record, so this
        // is per-record volume, and the states worth an operator's attention
        // announce themselves as incidents instead. Turned on for one flow,
        // this is the flow's own trace.
        written.ifPresent(after -> LOG.debug("Pair {} of flow {}: {} -> {}{}",
                after.id(), after.flowId(), pair.state(), target,
                deferredFrom == null ? "" : " (returning to " + deferredFrom + ")"));
        return written.orElseThrow(() -> new IllegalStateException(
                "entity_pair " + pair.id() + " left " + pair.state() + " between reading it and"
                        + " writing its transition to " + target + "; only this flow's locked job"
                        + " may write it (D34), so another writer is outside the lock"));
    }
}
