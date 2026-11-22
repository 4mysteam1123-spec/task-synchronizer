package org.tasksyncronizer.core.changeapplication;

import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CanonFieldDeclaration;
import org.tasksyncronizer.core.mapping.MergeStrategy;
import org.tasksyncronizer.core.connector.Cardinality;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SideMapping;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Which canonical fields a three-way comparison covers, read off the flow's
 * document (APL-1.3, APL-1.5).
 *
 * <p>Here rather than inside the one caller it started in, because there is now
 * more than one: the applying half compares a record against the pair's
 * snapshot, and the steady-state replay compares each revision of a history
 * against it. Two copies of "which fields take part" would not fail anything —
 * they would simply answer differently about one field, on one flow, with
 * nothing saying which answer the pair was judged by.
 */
public final class ComparedFields {

    private ComparedFields() {
    }

    /**
     * The canonical fields the comparison of <em>values</em> does not cover, for
     * two unrelated reasons (APL-1.3, APL-1.5).
     *
     * <p>Link fields, because a link is not a value: its identifier is by
     * construction different on the two sides (D121), so compared as a scalar
     * every pair would read as diverged on every tick. They have a comparison of
     * their own against a baseline of their own ({@link LinkComparison},
     * CANON-10).
     *
     * <p>Attachment references, for the same reason and with no comparison of
     * their own at all: what an attachment reference names is one system's blob
     * — a sferaTasks {@code storageId} is a fresh random value per upload — so
     * the two sides carrying the same file carry two identifiers that will never
     * be equal, and read as a value that is a divergence on every tick, every
     * such record in {@code NEEDS_ATTENTION} and, at a declared threshold, a
     * stopped flow (APL-12). What the two sides actually hold is the attachment
     * carrier's answer, reached by comparing content hashes (LINK-28), and the
     * field's absence from a patch says nothing about it either way.
     *
     * <p><b>By {@code kind}, and deliberately not as a consequence of the rule
     * below.</b> An attachment reference field declares no {@code write}
     * anywhere today, so the "no direction can carry it" rule already excludes
     * it — and would stop excluding it, silently, the day a document declared
     * one. {@code MAP-23} refuses such a document at the save path and this
     * refuses to compare it; neither is left as the only answer.
     *
     * <p>And fields no direction of this flow can carry — the receiving side of
     * every direction that could move them declares no {@code write}, or the
     * direction's source is declared unpolled (APL-13.4) — because
     * the only outcome they can ever produce is "nothing was done": the external
     * side of the flows in this repository declares nineteen fields the own side
     * neither reads nor writes, all of them stamped by that system on every
     * edit, and compared they would answer on every cycle for ever. "Can
     * carry" is {@link SelectionMapping#carriesAnywhere}'s answer, not a rule
     * of this class's own.
     *
     * <p>Not the set the deletion check reads: that one keeps the fields only
     * a closed direction could carry ({@link #outsideTheDeletionCheck}).
     */
    public static Set<String> outsideTheComparison(SelectionMapping mapping) {
        SideMapping a = mapping.side(SideLabel.A);
        SideMapping b = mapping.side(SideLabel.B);
        Set<String> excluded = new LinkedHashSet<>();
        for (SideMapping side : List.of(a, b)) {
            for (CanonFieldDeclaration declaration : side.declarations()) {
                String field = declaration.canonField();
                if (declaration.kind() == FieldKind.LINK
                        || declaration.kind() == FieldKind.ATTACHMENT_REF
                        || !mapping.carriesAnywhere(field)) {
                    excluded.add(field);
                }
            }
        }
        return excluded;
    }

    /**
     * The link fields this flow can actually carry, which are the only ones
     * compared at all (APL-1.5).
     *
     * <p>The rule is the scalar one applied to a link, and the reason to extend
     * it rather than to except it is that a link costs more: a field no
     * direction can carry does not end in an empty patch but in a pair deferred
     * on a target, a TTL and {@code ERROR} — the record stops synchronizing
     * altogether over a field nothing could ever have written.
     */
    public static Set<String> linkFieldsInTheComparison(SelectionMapping mapping) {
        SideMapping a = mapping.side(SideLabel.A);
        SideMapping b = mapping.side(SideLabel.B);
        Set<String> included = new LinkedHashSet<>();
        for (SideMapping side : List.of(a, b)) {
            for (CanonFieldDeclaration declaration : side.declarations()) {
                if (declaration.kind() == FieldKind.LINK && mapping.carriesAnywhere(declaration.canonField())) {
                    included.add(declaration.canonField());
                }
            }
        }
        return included;
    }

    /**
     * The link fields both sides' edits of which are merged element by element
     * rather than compared as one value (LINK-15, D107): {@code cardinality:
     * many} declaring no strategy or {@code elementwise}.
     *
     * <p>Read off either side's declaration, since MAP-20 has the two agree on
     * both cardinality and strategy; a field one side does not declare takes
     * the other's word.
     */
    public static Set<String> linkFieldsMergedElementwise(SelectionMapping mapping) {
        Set<String> elementwise = new LinkedHashSet<>();
        for (SideLabel label : SideLabel.values()) {
            for (CanonFieldDeclaration declaration : mapping.side(label).declarations()) {
                if (declaration.kind() == FieldKind.LINK
                        && declaration.cardinality() == Cardinality.MANY
                        && declaration.mergeStrategy() != MergeStrategy.STRICT) {
                    elementwise.add(declaration.canonField());
                }
            }
        }
        return elementwise;
    }

    /**
     * The canonical fields the deletion check does not look at (D76, DEL-7,
     * CD-22) — the comparison's own exclusions less one: a field whose only
     * direction the polling flag has closed <em>is</em> looked at here.
     *
     * <p>The two questions differ. The comparison asks whether there is
     * anything to carry, and a field only a closed direction could carry has
     * nothing to carry while the flag stands — left in, it makes APL-2.1
     * unreachable (APL-13.4). The deletion check asks whether somebody has been
     * working in the surviving record, and an edit to exactly such a field is
     * work the platform is holding outstanding until the flag comes back
     * (D139). Read through the comparison's set, the record would look
     * untouched and the deletion would be carried over that edit — erasing
     * what DEL-7 says the snapshot comparison is there to catch "including on
     * a side that is not polled". So the flag does not narrow this set, and
     * both halves of D76 read it: the snapshot comparison of the surviving
     * side, and the observed-change mark the poll tick leaves for it.
     *
     * <p>What stays out stays out for the comparison's reasons: link and
     * attachment reference fields are not values (APL-1.3, APL-12), and a field
     * no declared direction could carry at all is one the systems stamp on
     * every edit — the platform's own writes included — so compared it would
     * contest every deletion for ever.
     */
    public static Set<String> outsideTheDeletionCheck(SelectionMapping mapping) {
        Set<String> excluded = new LinkedHashSet<>();
        for (SideMapping side : List.of(mapping.side(SideLabel.A), mapping.side(SideLabel.B))) {
            for (CanonFieldDeclaration declaration : side.declarations()) {
                String field = declaration.canonField();
                if (declaration.kind() == FieldKind.LINK
                        || declaration.kind() == FieldKind.ATTACHMENT_REF
                        || !mapping.declaresCarryingAnywhere(field)) {
                    excluded.add(field);
                }
            }
        }
        return excluded;
    }
}
