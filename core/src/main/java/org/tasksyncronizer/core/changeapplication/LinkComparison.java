package org.tasksyncronizer.core.changeapplication;

import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.UUID;

/**
 * The three-way comparison of §6.1 over a pair's <em>links</em> (APL-1,
 * LINK-20).
 *
 * <p><b>The same algorithm, not a second one.</b> Each corner is a {@link
 * ComparedValue} like any other — the pairs a link field names, canonicalized
 * and hashed — so "changed on one side", "converged" and "diverged" mean here
 * exactly what they mean for a value, and the tie-break {@code
 * conflict-resolution} will add arrives over the same {@code Diverged}. What is
 * different is only what a corner is made of, and that difference is the whole
 * of {@link SideLinks}.
 *
 * <p><b>A record one side no longer serves takes no part at all</b> (D14).
 * Absence is a value of the comparison of <em>values</em>, where it produces a
 * divergence or a field left outstanding; for links it produces neither, because
 * the two readings of an absent side are both wrong. Read as an empty set it is
 * every link the surviving side holds, offered to be stripped; read as a
 * disagreement it is a divergence the platform invented about a record that is
 * gone. What to do about such a pair is {@code deletions}' whole subject.
 *
 * <p><b>A pair with no baseline is aligned, never carried</b> (LINK-20.4,
 * CANON-9). Nothing can be compared against a baseline that was never written,
 * and reading its absence as "this pair holds no links" would strip, on the
 * other side, everything the load's link phase wrote. So both sides are read
 * and, where they already agree, what they agree on is written down; where they
 * do not, nothing is written and the disagreement is presented under
 * {@code NoLinkBaseline} (LINK-20.6): without a baseline what one side removed
 * cannot be told from what the other added, so neither the merge nor master
 * has anything to decide.
 *
 * <p><b>Both sides moving one set is two deltas, not a dispute</b> (LINK-15,
 * D107). A {@code cardinality: many} field merged elementwise — the default —
 * compares each target with the baseline on its own; no element can conflict,
 * since a side can only remove what the baseline held and only add what it did
 * not. What the sides did alike joins the baseline at once, and one side's
 * remaining delta travels by the ordinary one-sided path; the other's is an
 * ordinary one-sided change on the next tick, because the baseline advances by
 * what was carried and nothing else (D151). A single link and a {@code strict}
 * set are one value, and a divergence there goes to the master rule
 * (LINK-14, LINK-17).
 */
public final class LinkComparison {

    private LinkComparison() {
    }

    /**
     * @param a       side A's links, as pairs
     * @param b       side B's links, as pairs
     * @param present whether each side served the record at all — a side that
     *                did not takes this pair's links out of the comparison
     *                entirely, see below
     * @param raw     each side's targets in its <em>own</em> identifiers, which
     *                is what the carrier stores (LINK-24) — the resolved answer
     *                did not exist for the targets that still need waiting for
     * @param inScope the link fields some direction of this flow can carry; a
     *                field no direction can carry takes no part at all
     *                (APL-1.5), its only possible outcome being "nothing was
     *                done", repeated for ever
     * @param elementwise the link fields merged element by element when both
     *                sides moved them (LINK-15): {@code cardinality: many}
     *                declaring no strategy or {@code elementwise}. Every other
     *                link field is one value, and its divergence is contested
     * @param openFrom whether the direction out of a side is open (FC-10,
     *                D139) — the platform's one predicate; a change on a side
     *                whose direction is closed stays outstanding silently
     *                (APL-13.5) and never reaches the question below
     * @param writes  whether a side declares a {@code write} for a field —
     *                which decides, for a change arising on the other side,
     *                whether there is any direction to carry it in at all
     *                (APL-11)
     */
    public static LinkChangeVerdict of(
            EntityPairSnapshot snapshot,
            SideLinks a,
            SideLinks b,
            Map<SideLabel, Boolean> present,
            Map<SideLabel, Map<String, List<String>>> raw,
            Set<String> inScope,
            Set<String> elementwise,
            Predicate<SideLabel> openFrom,
            BiPredicate<SideLabel, String> writes) {

        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(elementwise, "elementwise");
        Set<String> fields = new LinkedHashSet<>(SideLinks.fieldsOf(a, b));
        fields.retainAll(inScope);
        if (fields.isEmpty()) {
            return LinkChangeVerdict.nothing();
        }
        if (!present.getOrDefault(SideLabel.A, true) || !present.getOrDefault(SideLabel.B, true)) {
            // A side that does not serve the record at all has no links rather
            // than an empty set of them, and what to do about a record one side
            // no longer has is `deletions`' (D14, D15) — exactly the answer the
            // comparison of values gives such a field, which it leaves
            // outstanding rather than carrying (APL-3.3).
            //
            // Read as "this side holds none", the absent side turns every link
            // the surviving one holds into an element to strip, or — with no
            // baseline to compare against — into a divergence the platform made
            // itself. The second is not a corner: every pair from before V29
            // carries no baseline, so the first tick after the upgrade would
            // take every pair whose counterpart is gone to NEEDS_ATTENTION at
            // once, and with a threshold declared (OPS-11) stop the flow.
            return LinkChangeVerdict.nothing();
        }
        if (!snapshot.links().written()) {
            return align(a, b, fields);
        }
        return compare(snapshot.links(), a, b, present, raw, fields, elementwise, openFrom, writes);
    }

    /**
     * A pair whose links were never written: both sides are read and the
     * baseline is taken from what they already agree on (LINK-20.4).
     *
     * <p>All of the fields or none of them. A baseline established for some
     * fields and not others would read, on the very next tick, as "this pair
     * holds no links in the rest" — which is the reading the whole {@code NULL}
     * distinction exists to prevent, arriving through the back door.
     *
     * <p>A field only one side reads takes that side's answer: there is no
     * second opinion to disagree with it, and leaving it out would have the
     * next tick read it as newly added and carry it — a transfer produced by
     * the act of aligning, which CANON-9 forbids.
     */
    private static LinkChangeVerdict align(SideLinks a, SideLinks b, Set<String> fields) {
        Map<String, Set<UUID>> agreed = new LinkedHashMap<>();
        Set<String> contested = new LinkedHashSet<>();
        for (String field : fields) {
            boolean readsA = a.reads().contains(field) && !a.unusable().contains(field);
            boolean readsB = b.reads().contains(field) && !b.unusable().contains(field);
            if (!readsA && !readsB) {
                // Nothing was read about this field on this tick — an ambiguous
                // identifier, most likely. Establishing a baseline without it
                // would record "no links here", and the next tick would carry
                // that emptiness to whichever side does hold them.
                return LinkChangeVerdict.nothing();
            }
            if (!readsA || !readsB) {
                agreed.put(field, readsA ? a.targetsOf(field) : b.targetsOf(field));
                continue;
            }
            if (!a.targetsOf(field).equals(b.targetsOf(field))) {
                contested.add(field);
                continue;
            }
            agreed.put(field, a.targetsOf(field));
        }
        if (!contested.isEmpty()) {
            return new LinkChangeVerdict(
                    Optional.empty(), Map.of(), null, Map.of(), Set.of(), Set.of(), contested);
        }
        return new LinkChangeVerdict(Optional.of(SnapshotLinks.of(agreed)),
                Map.of(), null, Map.of(), Set.of(), Set.of(), Set.of());
    }

    /**
     * A pair with no links baseline whose sides differ, aligned on the
     * operator's word: on each field they took a side for, that side's set
     * stands whole (DEC-2, LINK-20.6, D153).
     *
     * <p><b>All of the fields or none of them, as {@link #align} has it.</b> A
     * baseline established for some fields reads, on the next tick, as "this
     * pair holds no links in the rest" (CANON-10) — so this is asked only where
     * every field the sides disagree on has been decided, and answers
     * {@link LinkChangeVerdict#nothing()} where one has not.
     *
     * <p>The baseline of a decided field is the <em>other</em> side's set, and
     * the decided side's set travels as a one-sided change against it — the
     * same shape as master's win (LINK-14): the pass removes what the other
     * side holds and the decided side does not, and adds the rest. One carrier
     * row has one source, so fields decided for the other side are not carried
     * on this tick; their baseline is the losing set all the same, and the
     * delivery of the winning side the caller owes finds it moved away from
     * that baseline and carries it then — which is when its decision is
     * carried out, and not before.
     *
     * @param taken the side taken, per field
     */
    public static LinkChangeVerdict alignTakingSides(
            SideLinks a,
            SideLinks b,
            Map<SideLabel, Map<String, List<String>>> raw,
            Set<String> inScope,
            Map<String, SideLabel> taken) {

        Set<String> fields = new LinkedHashSet<>(SideLinks.fieldsOf(a, b));
        fields.retainAll(inScope);
        Map<String, Set<UUID>> baseline = new LinkedHashMap<>();
        for (String field : fields) {
            boolean readsA = a.reads().contains(field) && !a.unusable().contains(field);
            boolean readsB = b.reads().contains(field) && !b.unusable().contains(field);
            if (!readsA && !readsB) {
                return LinkChangeVerdict.nothing();
            }
            SideLabel winner = taken.get(field);
            if (winner != null) {
                baseline.put(field, (winner == SideLabel.A ? b : a).targetsOf(field));
                continue;
            }
            if (!readsA || !readsB) {
                baseline.put(field, readsA ? a.targetsOf(field) : b.targetsOf(field));
                continue;
            }
            if (!a.targetsOf(field).equals(b.targetsOf(field))) {
                return LinkChangeVerdict.nothing();
            }
            baseline.put(field, a.targetsOf(field));
        }
        SideLabel source = new java.util.TreeMap<>(taken).values().stream().findFirst().orElse(null);
        Map<String, List<String>> carry = new LinkedHashMap<>();
        new java.util.TreeMap<>(taken).forEach((field, winner) -> {
            if (winner == source && fields.contains(field)) {
                carry.put(field, raw.getOrDefault(winner, Map.of()).getOrDefault(field, List.of()));
            }
        });
        return new LinkChangeVerdict(Optional.of(SnapshotLinks.of(baseline)),
                carry, carry.isEmpty() ? null : source, Map.of(), Set.of(), Set.of(), Set.of());
    }

    /**
     * The ordinary case: each field's set against the baseline, and the side
     * that moved is the one the change came from (APL-3).
     *
     * <p>One source side for the whole carrier row, because the row <em>is</em>
     * one side's reading of the record: its targets are that side's
     * identifiers, and a row mixing two sides' identifiers could not be
     * resolved at all. Where both sides moved different fields of the same
     * record — which no system does by itself, but two people can — the first
     * of them is carried and the other is found again on the next tick, its
     * baseline not having moved.
     */
    private static LinkChangeVerdict compare(
            SnapshotLinks baseline,
            SideLinks a,
            SideLinks b,
            Map<SideLabel, Boolean> present,
            Map<SideLabel, Map<String, List<String>>> raw,
            Set<String> fields,
            Set<String> elementwise,
            Predicate<SideLabel> openFrom,
            BiPredicate<SideLabel, String> writes) {

        Set<String> contested = new LinkedHashSet<>();
        Map<String, Set<UUID>> settled = new LinkedHashMap<>();
        Set<String> uncarriable = new LinkedHashSet<>();
        SideLabel source = null;
        Set<String> moved = new LinkedHashSet<>();
        for (String field : fields) {
            ThreeWayOutcome outcome = ThreeWayComparison.compare(
                    SideLinks.asCompared(baseline.targetsOf(field)),
                    a.cornerOf(field, present.getOrDefault(SideLabel.A, true)),
                    b.cornerOf(field, present.getOrDefault(SideLabel.B, true)));
            switch (outcome) {
                case ThreeWayOutcome.InAgreement ignored -> { }
                case ThreeWayOutcome.Converged ignored -> {
                    // Both sides moved to the same set — the ordinary shape of
                    // this platform's own write coming back, and of a mirrored
                    // link the source system wrote itself (SFERA-15). Nothing
                    // to carry, and the baseline catches up here rather than
                    // being left behind: read as "nothing happened" the pair
                    // would be compared afresh on every tick for ever, and the
                    // window between a write and the baseline that follows it
                    // would present two agreeing systems as a conflict.
                    settled.put(field, a.targetsOf(field));
                }
                case ThreeWayOutcome.Diverged ignored -> {
                    if (!elementwise.contains(field)) {
                        contested.add(field);
                        continue;
                    }
                    Merge merge = Merge.of(baseline.targetsOf(field), a, b, field);
                    if (!merge.baseline().equals(baseline.targetsOf(field))) {
                        // What both sides did alike is agreed: the baseline
                        // takes it now, and the delta that travels is only
                        // what one side did alone. Carried, a target both sides
                        // added would be written a second time, which «Сфера»
                        // refuses together with the whole patch (SFERA-22).
                        settled.put(field, merge.baseline());
                    }
                    SideLabel first = merge.firstToCarry(source, openFrom, writes, uncarriable);
                    if (first == null) {
                        continue;
                    }
                    source = first;
                    moved.add(field);
                }
                case ThreeWayOutcome.ChangedOnOneSide changed -> {
                    if (!openFrom.test(changed.side())) {
                        // The direction out of the side that moved is closed by
                        // the document — that side is not polled (APL-13.5,
                        // D139). Nothing is carried and the baseline stays,
                        // exactly as for a direction a rule suppresses, so the
                        // change is outstanding until the direction opens. And
                        // it is not `uncarriable`: that is APL-11's word for a
                        // direction the document left open with nothing to
                        // carry in, which is a defect worth a line — this one
                        // was closed on purpose. Nor may it claim `source`: a
                        // change that can never travel from here would hold the
                        // verdict's one direction on every tick, and the open
                        // direction's link changes would wait behind it for good.
                        continue;
                    }
                    if (!writes.test(changed.side().other(), field)) {
                        // Both sides are polled and only one of them writes this
                        // field, so a change arising on the other has nowhere to
                        // go (APL-11, D142). Nothing is written and — the half
                        // that had to be corrected — the baseline does not move
                        // either.
                        //
                        // It moved once, "by what was read", and that is not
                        // "the edit is not carried" but "the edit is reverted".
                        // One baseline serves both sides: advanced to the set
                        // the moving side now holds, the *other* side reads as
                        // changed on the very next tick — and that direction
                        // does have a `write`, so its stale set is carried back
                        // over the edit, with nothing to report it. Left where
                        // it is, the field simply stays outstanding, which is
                        // what a scalar in the same position does (APL-6.4): the
                        // repeat costs a recomputation, and nothing is deferred
                        // because nothing is carried.
                        uncarriable.add(field);
                        continue;
                    }
                    if (source != null && source != changed.side()) {
                        continue;
                    }
                    source = changed.side();
                    moved.add(field);
                }
            }
        }
        if (moved.isEmpty()) {
            return new LinkChangeVerdict(
                    Optional.empty(), Map.of(), null, settled, uncarriable, contested, Set.of());
        }
        return new LinkChangeVerdict(Optional.empty(), desiredSetOf(raw, source, moved, fields),
                source, settled, uncarriable, contested, Set.of());
    }

    /**
     * One link field both sides moved, taken apart element by element
     * (LINK-15).
     *
     * @param baseline what the pair's baseline becomes once what both sides did
     *                 alike is in it — the target both added, less the target
     *                 both removed
     */
    private record Merge(Set<UUID> baseline, SideLinks a, SideLinks b, String field) {

        static Merge of(Set<UUID> before, SideLinks a, SideLinks b, String field) {
            Set<UUID> onA = a.targetsOf(field);
            Set<UUID> onB = b.targetsOf(field);
            Set<UUID> after = new LinkedHashSet<>();
            for (UUID target : before) {
                // Kept unless both removed it: one side's removal is that side's
                // delta, and travels with it.
                if (onA.contains(target) || onB.contains(target)) {
                    after.add(target);
                }
            }
            for (UUID target : onA) {
                if (!before.contains(target) && onB.contains(target)) {
                    after.add(target);
                }
            }
            return new Merge(after, a, b, field);
        }

        /** Whether a side still holds something the agreed baseline does not account for. */
        boolean movedOn(SideLinks side) {
            return !side.targetsOf(field).equals(baseline);
        }

        /**
         * Which side's delta travels on this tick, or {@code null} where none
         * may (LINK-15).
         *
         * <p>Only a side whose direction is open and whose counterpart writes
         * the field can go at all; a closed direction's delta stays outstanding
         * silently (APL-13.5), a direction with nothing to write in is APL-11's.
         * Of the sides that can, the one whose targets all have pairs goes
         * first — the other would defer whole on the target it waits for, and
         * hold back a delta that could have travelled. Equal on that, side
         * {@code A}. And a side already chosen for this record by another field
         * keeps it, because the carrier row is one side's reading (LINK-24).
         */
        SideLabel firstToCarry(
                SideLabel alreadyChosen,
                Predicate<SideLabel> openFrom,
                BiPredicate<SideLabel, String> writes,
                Set<String> uncarriable) {

            List<SideLabel> candidates = new java.util.ArrayList<>();
            for (SideLinks side : List.of(a, b)) {
                if (!movedOn(side) || !openFrom.test(side.side())) {
                    continue;
                }
                if (!writes.test(side.side().other(), field)) {
                    uncarriable.add(field);
                    continue;
                }
                candidates.add(side.side());
            }
            if (candidates.isEmpty()) {
                return null;
            }
            if (alreadyChosen != null) {
                return candidates.contains(alreadyChosen) ? alreadyChosen : null;
            }
            List<SideLabel> resolving = candidates.stream()
                    .filter(side -> (side == SideLabel.A ? a : b).awaitingOf(field).isEmpty())
                    .toList();
            if (resolving.size() == 1) {
                return resolving.get(0);
            }
            return candidates.contains(SideLabel.A) ? SideLabel.A : candidates.get(0);
        }
    }

    /**
     * What the receiving side should end up holding, in the source side's own
     * identifiers.
     *
     * <p><b>The fields that moved, and no others.</b> The pass recomputes the
     * composition against the baseline when it applies, and a field the row does
     * not name is a field the source has no opinion about — so naming only the
     * moved ones is right, and so would be naming a companion field the source
     * does read. What must not happen is the reverse: a field named with an
     * empty set that the source merely does not read, which the pass would carry
     * out as a clearing. {@code fields} bounds the walk to the fields in scope
     * and fixes the order it visits them in.
     */
    private static Map<String, List<String>> desiredSetOf(
            Map<SideLabel, Map<String, List<String>>> raw,
            SideLabel source,
            Set<String> moved,
            Set<String> fields) {

        Map<String, List<String>> sourceLinks = raw.getOrDefault(source, Map.of());
        Map<String, List<String>> desired = new LinkedHashMap<>();
        for (String field : fields) {
            if (!moved.contains(field)) {
                continue;
            }
            desired.put(field, sourceLinks.getOrDefault(field, List.of()));
        }
        return desired;
    }
}
