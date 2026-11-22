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
import java.util.UUID;

/**
 * What a tick owes a pair by way of links, decided and not yet done
 * (LINK-20 … LINK-22).
 *
 * <p>Deciding and writing are apart here for the same reason they are apart in
 * {@code MappingComputer}: what a tick concludes about a record is one thing,
 * and the transaction it commits is another. The writing is the carrier row and
 * the baseline, both of which the applier commits with everything else it did
 * to the pair.
 *
 * @param establish the baseline to write where the pair has none and the two
 *                  sides agree on what it should be (LINK-20.4). Nothing is
 *                  carried in that case: a difference found while a pair is
 *                  being aligned is not a change somebody made (CANON-9)
 * @param carry     the desired set the receiving side is owed, in the
 *                  identifiers of the side the change came from (LINK-24) —
 *                  resolved and written by the pass, not here
 * @param source    the side {@code carry}'s identifiers belong to
 * @param settled   link fields both sides moved to the same set, with that
 *                  set: nothing is written and the baseline catches up, or two
 *                  agreeing systems would be compared afresh for ever
 * @param uncarriable link fields whose change arose on a side whose counterpart
 *                  declares no {@code write}, so no direction of this flow can
 *                  carry it (APL-11, D142). Held apart from {@link #settled}
 *                  and <b>not</b> advancing the baseline: one baseline serves
 *                  both sides, so advancing it by the side that moved makes the
 *                  <em>other</em> side read as changed on the next tick — and
 *                  that side's stale set is then carried back over the edit,
 *                  reverting it. The field is left outstanding, which is what a
 *                  scalar in the same position does (APL-6.4)
 * @param contested link fields both sides moved apart on that are compared as
 *                  one value — {@code cardinality: one}, or {@code many}
 *                  declared {@code strict} — and so go to the master rule
 *                  (LINK-14, LINK-17, CR-17). An elementwise field is never
 *                  here: two edits of one set are two one-sided deltas
 *                  (LINK-15)
 * @param unbaselined link fields of a pair with no baseline whose sides name
 *                  different sets: removed and added cannot be told apart, so
 *                  neither the merge nor master has anything to decide, and
 *                  the pair is presented under {@code NoLinkBaseline}
 *                  (LINK-20.6)
 */
public record LinkChangeVerdict(
        Optional<SnapshotLinks> establish,
        Map<String, List<String>> carry,
        SideLabel source,
        Map<String, Set<UUID>> settled,
        Set<String> uncarriable,
        Set<String> contested,
        Set<String> unbaselined) {

    public LinkChangeVerdict {
        Objects.requireNonNull(establish, "establish");
        Map<String, List<String>> copied = new LinkedHashMap<>();
        Objects.requireNonNull(carry, "carry").forEach(
                (field, targets) -> copied.put(field, List.copyOf(targets)));
        carry = Map.copyOf(copied);
        Map<String, Set<UUID>> settledCopy = new LinkedHashMap<>();
        Objects.requireNonNull(settled, "settled").forEach(
                (field, pairs) -> settledCopy.put(field, Set.copyOf(pairs)));
        settled = Map.copyOf(settledCopy);
        uncarriable = Set.copyOf(Objects.requireNonNull(uncarriable, "uncarriable"));
        contested = Set.copyOf(Objects.requireNonNull(contested, "contested"));
        unbaselined = Set.copyOf(Objects.requireNonNull(unbaselined, "unbaselined"));
        if (!carry.isEmpty()) {
            Objects.requireNonNull(source, "source");
        }
    }

    /** Nothing about this pair's links moved, and nothing is owed. */
    public static LinkChangeVerdict nothing() {
        return new LinkChangeVerdict(
                Optional.empty(), Map.of(), null, Map.of(), Set.of(), Set.of(), Set.of());
    }

    /**
     * This verdict with master's win on one contested field folded in
     * (LINK-14, CR-17).
     *
     * <p>Carried by the ordinary path and not by a second one. The baseline
     * catches up to what the slave holds, and master's set then travels as a
     * one-sided change of master's side: the pass computes the patch against
     * that baseline, so it removes exactly what the slave holds and master does
     * not, and adds what master holds and the slave does not — which is master's
     * set written over the slave's, and nothing of the slave's left behind.
     * Carried against the old baseline instead, a {@code cardinality: one} link
     * the slave re-pointed would keep its new target beside master's.
     *
     * <p>And it is what stops the decision being taken twice. Until the pass
     * writes, the next tick that reads the record finds the slave agreeing with
     * the baseline and master moved away from it — one side's change, no
     * divergence, no second journal row.
     */
    public LinkChangeVerdict settledByMaster(
            String field, SideLabel master, List<String> mastersSet, Set<UUID> slavesSet) {

        if (source != null && source != master) {
            throw new IllegalStateException("The carrier row of this record is side " + source
                    + "'s reading, and master's set of '" + field + "' is side " + master + "'s");
        }
        Map<String, List<String>> carried = new LinkedHashMap<>(carry);
        carried.put(field, mastersSet);
        Map<String, Set<UUID>> caughtUp = new LinkedHashMap<>(settled);
        caughtUp.put(field, slavesSet);
        Set<String> stillContested = new LinkedHashSet<>(contested);
        stillContested.remove(field);
        return new LinkChangeVerdict(
                establish, carried, master, caughtUp, uncarriable, stillContested, unbaselined);
    }

    /** This verdict with these contested fields left for a later tick to decide. */
    public LinkChangeVerdict withoutContested(Set<String> fields) {
        Set<String> stillContested = new LinkedHashSet<>(contested);
        stillContested.removeAll(fields);
        return new LinkChangeVerdict(
                establish, carry, source, settled, uncarriable, stillContested, unbaselined);
    }

    /**
     * Every link field presented or decided rather than carried — what the
     * applier treats as a divergence of both sides (APL-5).
     */
    public Set<String> diverged() {
        Set<String> diverged = new LinkedHashSet<>(contested);
        diverged.addAll(unbaselined);
        return diverged;
    }

    public boolean carriesNothing() {
        return carry.isEmpty();
    }

    /**
     * The snapshot with this verdict's baseline over it, where there is one.
     *
     * <p>Only the establishing case moves the baseline here. What a <em>carry</em>
     * comes to is read back off the receiving side once it has been written, by
     * the pass that writes it (APL-6) — a baseline advanced on the strength of
     * a plan would file as agreed a set the receiver never saw.
     */
    public EntityPairSnapshot over(EntityPairSnapshot snapshot) {
        EntityPairSnapshot established = establish.map(snapshot::withLinks).orElse(snapshot);
        if (settled.isEmpty()) {
            return established;
        }
        SnapshotLinks links = established.links().written()
                ? established.links()
                : SnapshotLinks.of(Map.of());
        for (Map.Entry<String, Set<UUID>> field : settled.entrySet()) {
            links = links.with(field.getKey(), field.getValue());
        }
        return established.withLinks(links);
    }

    /** The fields of {@code carry} that a later reader has to know were held back. */
    public Set<String> carriedFields() {
        return new LinkedHashSet<>(carry.keySet());
    }

    /** Whether anything at all moves the baseline. */
    public boolean movesTheBaseline() {
        return establish.isPresent() || !settled.isEmpty();
    }

    /** The side a carry would be written to, or empty where nothing is carried. */
    public Optional<SideLabel> receivingSide() {
        return carry.isEmpty() ? Optional.empty() : Optional.of(source.other());
    }
}
