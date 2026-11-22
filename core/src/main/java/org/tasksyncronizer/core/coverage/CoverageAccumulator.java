package org.tasksyncronizer.core.coverage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.Encounter;
import org.tasksyncronizer.core.mapping.EncounteredValues;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Folds one page's records into rows: what was met, where, on how many
 * <b>records</b>, and one of them as an example (COV-5, COV-7, COV-8, COV-9).
 *
 * <p><b>Records and not occurrences.</b> A record naming the same status in two
 * places is one record that met that status; counted twice, the report would
 * grade values by how many fields happen to mention them rather than by how much
 * of the selection they hold up. That is what the per-record set is for, and it
 * is also why the side being written to is accumulated by the same instance:
 * one record produces one read and one write, and both belong to it.
 *
 * <p><b>Mutable, and never shared.</b> It carries the record currently being
 * read in a slot, the same shape and the same hazard as {@code
 * ResolutionContext}'s address: one instance shared between two records would
 * file one record's values under the other's example. One per page, used by one
 * thread, and it says which record it is on before every record.
 */
final class CoverageAccumulator implements EncounteredValues {

    private static final Logger LOG = LoggerFactory.getLogger(CoverageAccumulator.class);

    /** The side the pass reads; its counterpart is the side written to. */
    private final SideLabel readSide;

    private final Map<Key, CoverageRow> rows = new LinkedHashMap<>();

    /** What this record has already contributed, so that it contributes once. */
    private final Set<Key> thisRecord = new LinkedHashSet<>();

    private String externalId;

    CoverageAccumulator(SideLabel readSide) {
        this.readSide = Objects.requireNonNull(readSide, "readSide");
    }

    /** Says which record the encounters that follow belong to. */
    void reading(String externalId) {
        this.externalId = externalId;
        thisRecord.clear();
    }

    @Override
    public void encountered(Encounter encounter) {
        switch (encounter) {
            case Encounter.EnumValue value -> add(CoverageRow.encounteredValue(
                    CoverageForm.ENUM_VALUE, sideOf(value.reversed()), value.canonField(),
                    value.reversed(), "", value.value(), 1, externalId));
            case Encounter.UserIdentifier identity -> add(CoverageRow.encounteredValue(
                    CoverageForm.USER_IDENTIFIER, sideOf(identity.reversed()), identity.canonField(),
                    identity.reversed(), identity.matchType(), identity.value(), 1, externalId));
            // A cross-flow key belongs to no canonical field of this flow and to
            // no side's correspondences: what would cover it is another flow's
            // snapshot. Filed under the side being read so that it has an
            // address at all, and named by the lookup itself.
            //
            // Its value is JSON rather than text a reader looks at, and the
            // report parses it back to ask the source flow about it — so a key
            // too long for the store is left out rather than cut: cut, it is no
            // longer JSON, and the report reading it would answer 500 on every
            // read until somebody threw the whole pass away.
            case Encounter.LookupKey key -> {
                if (CoverageRow.fits(key.join())) {
                    add(CoverageRow.encounteredValue(
                            CoverageForm.LOOKUP_KEY, readSide, "", false,
                            key.flow() + "/" + key.selection() + "/" + key.path(),
                            key.join(), 1, externalId));
                } else {
                    LOG.warn("Coverage: the cross-flow key of {}/{}/{} met on record {} is longer"
                                    + " than the accumulation stores ({} bytes) and is left out of"
                                    + " the report; a key that long is a defect of the joinBy"
                                    + " expression rather than a missing correspondence",
                            key.flow(), key.selection(), key.path(), externalId,
                            CoverageRow.MAX_VALUE_BYTES);
                }
            }
        }
    }

    /** Records that this record carried no value at {@code canonField} on {@code side}. */
    void absent(SideLabel side, String canonField) {
        add(CoverageRow.absence(side, canonField, side != readSide, 1, externalId));
    }

    /** Records that a place in the document fired for this record (COV-9). */
    void fired(SideLabel side, String pointer) {
        add(CoverageRow.documentSite(side, pointer, 1, externalId));
    }

    /**
     * A place in the document that has fired nothing so far.
     *
     * <p>Seeded when the pass begins so that a conditional entry which never
     * fires is a row rather than a silence — the half of COV-9 nothing else in
     * the platform could answer.
     */
    static CoverageRow unfired(SideLabel side, String pointer) {
        return CoverageRow.documentSite(side, pointer, 0, null);
    }

    /** What this page accumulated, ready to be folded into the pass. */
    Collection<CoverageRow> rows() {
        return List.copyOf(rows.values());
    }

    /**
     * Which side's correspondences an encounter addresses: the side being read
     * resolves natively-to-canonically, the side being written the other way
     * round (MAP-18).
     */
    private SideLabel sideOf(boolean reversed) {
        return reversed ? readSide.other() : readSide;
    }

    private void add(CoverageRow row) {
        Key key = Key.of(row);
        if (!thisRecord.add(key)) {
            // Met twice in one record. One record, one count (COV-5).
            return;
        }
        rows.merge(key, row, (existing, fresh) -> existing.plus(fresh.records()));
    }

    private record Key(
            CoverageForm form,
            SideLabel side,
            String canonField,
            boolean reversed,
            String detail,
            String nativeValue,
            String pointer) {

        static Key of(CoverageRow row) {
            return new Key(row.form(), row.side(), row.canonField(), row.reversed(),
                    row.detail(), row.nativeValue(), row.pointer());
        }
    }
}
