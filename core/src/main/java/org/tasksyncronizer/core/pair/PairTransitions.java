package org.tasksyncronizer.core.pair;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.tasksyncronizer.core.pair.PairState.DEFERRED;
import static org.tasksyncronizer.core.pair.PairState.DELETED;
import static org.tasksyncronizer.core.pair.PairState.ERROR;
import static org.tasksyncronizer.core.pair.PairState.NEEDS_ATTENTION;
import static org.tasksyncronizer.core.pair.PairState.PENDING;
import static org.tasksyncronizer.core.pair.PairState.SKIPPED;
import static org.tasksyncronizer.core.pair.PairState.SYNCED;

/**
 * The closed set of transitions D12 defines, and the guard every write of
 * {@code entity_pair.state} passes through.
 *
 * <p>Three properties worth stating out loud, because all three are
 * load-bearing for capabilities that do not exist yet:
 * <ul>
 *   <li>{@code DELETED} is reachable from every resting state but
 *       {@code SKIPPED}. It was drawn from {@code SYNCED} alone until
 *       {@code deletions} raised the extension D12 invited (PAIR-16, DEL-3):
 *       nothing detected a deletion then, and a pair found deleted on both
 *       sides may be resting in any of the four. Routing such a pair through
 *       {@code SYNCED} is not the alternative — it would record "the sides
 *       agree" about a pair neither side has, and present it to the tick as
 *       synchronized for an instant. {@code SKIPPED} stays out: a suppressed
 *       pair has no counterpart, so there is nothing to carry and nothing to
 *       make a tombstone of (DEL-3.4). And {@code DEFERRED -> DELETED}, though
 *       defined here, is closed to {@link PairLifecycle#transition} like every
 *       other exit from {@code DEFERRED}: it goes through the entry point that
 *       owns the pair's operations (PAIR-19.4).</li>
 *   <li>{@code ERROR -> PENDING} exists and {@code NEEDS_ATTENTION -> PENDING}
 *       does not, and the asymmetry is the point: a pair reaches {@code ERROR}
 *       both from {@code SYNCED} and from {@code PENDING}, so it may never have
 *       been created, whereas one in {@code NEEDS_ATTENTION} came from
 *       {@code SYNCED} and therefore has a snapshot. Which of the two a retry
 *       uses is {@link PairLifecycle#retry}'s to decide and no caller's
 *       (PAIR-24).</li>
 *   <li>{@code SYNCED -> SYNCED} is the one self-transition. An unconflicted
 *       single-side change is applied without the pair leaving {@code SYNCED},
 *       so the merge path has a defined answer rather than having to know that
 *       it must not call here at all. A pair accumulating a further dependency
 *       while already {@code DEFERRED} is the opposite case: that is not a
 *       transition, and no {@code DEFERRED -> DEFERRED} exists for it.</li>
 * </ul>
 */
public final class PairTransitions {

    private static final Map<PairState, Set<PairState>> ALLOWED = allowed();

    private PairTransitions() {
    }

    private static Map<PairState, Set<PairState>> allowed() {
        Map<PairState, Set<PairState>> allowed = new EnumMap<>(PairState.class);
        // A new candidate resolves to one of three outcomes, or waits on a
        // dependency its creation needs (F11).
        allowed.put(PENDING, EnumSet.of(SYNCED, SKIPPED, ERROR, DEFERRED));
        // SYNCED -> PENDING, like DEFERRED -> PENDING in its restore sense and
        // DELETED -> PENDING, is the rebinding of a restore alone (PAIR-27,
        // D152): it arrives with the snapshot reset, so the baseline D12 guards
        // by refusing PENDING to a pair that has one is not lost but replaced —
        // the record the pair will name is new. Closed to the general entry
        // point, like every edge that writes more than the state column.
        allowed.put(SYNCED, EnumSet.of(SYNCED, NEEDS_ATTENTION, DEFERRED, DELETED, ERROR, PENDING));
        // Resting, not terminal: the rule that suppressed the pair can stop
        // matching, and then the suppressed operation proceeds (D12 v2.10).
        allowed.put(SKIPPED, EnumSet.of(PENDING));
        // Back to whichever state it was deferred from, or to ERROR on TTL.
        allowed.put(DEFERRED, EnumSet.of(PENDING, SYNCED, ERROR, DELETED));
        // ERROR -> PENDING is the one extension operator-console needed, and
        // the reason it is exactly one: a pair reaches ERROR both from SYNCED
        // (a snapshot exists) and from PENDING (a creation that never
        // completed), and only the second has to go back to the creation path.
        // NEEDS_ATTENTION deliberately gains no such edge — D12 draws it from
        // SYNCED alone, so a pair there has been created and has a snapshot by
        // construction, and sending it to PENDING would create it a second time
        // (PAIR-24).
        allowed.put(ERROR, EnumSet.of(SYNCED, PENDING, DELETED));
        allowed.put(NEEDS_ATTENTION, EnumSet.of(SYNCED, DELETED));
        // A record back under a tombstone (PAIR-18, RST-3): on both sides the
        // pair simply resumes; on one side it is rebound and the other side is
        // created again. DELETED -> NEEDS_ATTENTION is deliberately absent: a
        // pair there has a snapshot, a retry returns it to SYNCED naming a
        // record that is gone, and reconciliation would carry that "deletion"
        // over the record that came back (DEL-7.1). A pair whose restore is off
        // or has nowhere to go stays a tombstone with an incident instead.
        allowed.put(DELETED, EnumSet.of(SYNCED, PENDING));
        // Значения тоже неизменяемы, а не только карта: Map.copyOf копирует
        // карту, но не множества в ней, и вызывающий targetsFrom получал бы
        // живой EnumSet этой таблицы — один add() навсегда переписал бы
        // закрытое множество, ничего при этом не бросив.
        allowed.replaceAll((state, targets) -> Set.copyOf(targets));
        return Map.copyOf(allowed);
    }

    public static boolean isAllowed(PairState from, PairState to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        return ALLOWED.get(from).contains(to);
    }

    /** The states {@code from} can move to — empty for none, never null. */
    public static Set<PairState> targetsFrom(PairState from) {
        Objects.requireNonNull(from, "from");
        return ALLOWED.get(from);
    }

    /**
     * @throws IllegalPairTransitionException if D12 defines no such transition
     */
    public static void requireAllowed(PairState from, PairState to) {
        if (!isAllowed(from, to)) {
            throw new IllegalPairTransitionException(from, to);
        }
    }
}
