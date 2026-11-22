package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One selection's mapping, read out of a flow's configuration document: both
 * sides' fields and tables, and the skip rules that decide whether a record is
 * synchronized at all (D78, D100, D106).
 *
 * <p>The entry point everything downstream reads a mapping through. Built from
 * a {@link FlowConfigEnvelope}, so a direction is resolved the one permitted way
 * — {@link FlowConfigEnvelope#sideFor(Direction)}, which reads the flow's own
 * designation. Nothing here derives "which side is external" for itself; a
 * second derivation would disagree with the first flow that declares side
 * {@code B} as its own system.
 */
public final class SelectionMapping {

    private final FlowConfigEnvelope envelope;
    private final String selection;
    private final Map<SideLabel, SideMapping> sides;
    private final SkipRules skipRules;

    private SelectionMapping(
            FlowConfigEnvelope envelope, String selection,
            Map<SideLabel, SideMapping> sides, SkipRules skipRules) {
        this.envelope = envelope;
        this.selection = selection;
        this.sides = sides;
        this.skipRules = skipRules;
    }

    /**
     * @param envelope a document validation has already cleared — the shape
     *                 this reads is the one the section schema and section
     *                 check guarantee
     */
    public static SelectionMapping of(FlowConfigEnvelope envelope, String selection) {
        Objects.requireNonNull(envelope, "envelope");
        Objects.requireNonNull(selection, "selection");

        JsonNode mappings = envelope.section(selection, MappingSections.MAPPINGS_KEY);
        Map<SideLabel, SideMapping> sides = new EnumMap<>(SideLabel.class);
        for (SideLabel side : SideLabel.values()) {
            JsonNode sideSection = mappings == null ? null : mappings.get(side.name());
            sides.put(side, sideSection == null
                    ? SideMapping.empty(side)
                    : SideMapping.of(sideSection, side));
        }
        JsonNode rules = envelope.section(selection, MappingSections.SKIP_RULES_KEY);
        return new SelectionMapping(envelope, selection, sides,
                rules == null ? SkipRules.none() : SkipRules.of(rules));
    }

    public String selection() {
        return selection;
    }

    public SideMapping side(SideLabel side) {
        return sides.get(side);
    }

    /** The side a value written in this direction lands on (D79, D106). */
    public SideMapping sideFor(Direction direction) {
        return sides.get(envelope.sideFor(direction));
    }

    public SkipRules skipRules() {
        return skipRules;
    }

    /**
     * Whether the direction out of {@code source} — into
     * {@code source.other()} — is open: {@code source} is polled <em>and</em>
     * the receiving side declares at least one {@code write} (FC-10, D139).
     *
     * <p><b>The one predicate, and every reader goes through it.</b> The poll
     * tick, the D69 sweep, the applying half (the directions it may write and
     * the fields it compares), the deletion transfer, the comment and
     * attachment jobs, the dry run and the coverage report all ask this
     * question, and four of them used to answer "does the flow write to that
     * side" each in its own words. A reader that adds the polling flag to such
     * a copy of its own is the ninth one to do so, and the tenth forgets it in
     * a line that reads like any other — the same reason a scope is never
     * constructed at a call site.
     *
     * <p>A closed direction carries nothing out of its source: a change found
     * on it by reading the counterpart, its links, attachments, comments and
     * deletions all stay outstanding and travel once the direction opens
     * again. It declares no master: a divergence is still presented while any
     * direction of the pair is open (APL-5.4, CR-10).
     */
    public boolean carriesFrom(SideLabel source) {
        Objects.requireNonNull(source, "source");
        return opens(envelope.polled(source), sides.get(source.other()).writesAnything());
    }

    /**
     * Whether {@code canonField} travels out of {@code source}: the direction
     * is open ({@link #carriesFrom}), {@code source} reads the field and the
     * receiving side writes it (APL-1.5, APL-13.4).
     */
    public boolean carries(SideLabel source, String canonField) {
        Objects.requireNonNull(canonField, "canonField");
        return carriesFrom(source) && declaresCarrying(source, canonField);
    }

    /**
     * Whether some open direction of this selection carries {@code canonField}
     * — {@link #carries} asked of both sides (APL-1.5, APL-13.4). What the
     * comparison and the static half of coverage both call "the field travels",
     * stated here once so the two cannot answer differently about one field.
     */
    public boolean carriesAnywhere(String canonField) {
        return carries(SideLabel.A, canonField) || carries(SideLabel.B, canonField);
    }

    /**
     * Whether the document declares a direction that would carry
     * {@code canonField} — one side reads it and the other writes it —
     * <em>whether or not the polling flag has closed that direction</em>.
     *
     * <p>For one reader only, and deliberately not a second answer to "does it
     * travel", which is {@link #carriesAnywhere}'s: the deletion check (D76,
     * DEL-7, CD-22). That one asks whether somebody has been working in the
     * surviving record, and a field whose only direction is closed is exactly
     * where an edit stands outstanding, waiting for the flag to come back
     * (D139). Narrowed by the flag, the check would read such a record as
     * untouched and carry a deletion over the edit the platform itself has been
     * holding.
     */
    public boolean declaresCarryingAnywhere(String canonField) {
        return declaresCarrying(SideLabel.A, canonField) || declaresCarrying(SideLabel.B, canonField);
    }

    private boolean declaresCarrying(SideLabel source, String canonField) {
        Objects.requireNonNull(canonField, "canonField");
        return sides.get(source).reads(canonField) && sides.get(source.other()).writes(canonField);
    }

    /**
     * Per side, the selections of the flow whose direction out of that side is
     * open — {@link #carriesFrom} asked once per selection and side.
     *
     * <p>For the jobs that narrow a whole flow's work query by direction — the
     * attachment and the comment job — so that "which selections carry out of
     * this side" has one statement and each selection's mapping is read once
     * per tick rather than once per side.
     */
    public static Map<SideLabel, Set<String>> selectionsCarryingFrom(FlowConfigEnvelope envelope) {
        Objects.requireNonNull(envelope, "envelope");
        Map<SideLabel, Set<String>> carrying = new EnumMap<>(SideLabel.class);
        for (SideLabel side : SideLabel.values()) {
            carrying.put(side, new LinkedHashSet<>());
        }
        for (String selection : envelope.selections()) {
            SelectionMapping mapping = of(envelope, selection);
            for (SideLabel side : SideLabel.values()) {
                if (mapping.carriesFrom(side)) {
                    carrying.get(side).add(selection);
                }
            }
        }
        carrying.replaceAll((side, selections) -> Set.copyOf(selections));
        return Map.copyOf(carrying);
    }

    /**
     * The rule itself, stated once — for {@link #carriesFrom} and for the save
     * path's MAP-22, which has to ask it of a document no
     * {@code SelectionMapping} can be built from yet.
     */
    static boolean opens(boolean sourcePolled, boolean receiverWrites) {
        return sourcePolled && receiverWrites;
    }
}
