package org.tasksyncronizer.core.coverage;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What one enumeration answers about a selection (COV-1, COV-4, COV-14).
 *
 * <p><b>Two claims with different prices.</b> "Something uncovered was met" is
 * true from the first page — found is found. "There is nothing uncovered"
 * requires the enumeration to have been carried through, or it is exactly the
 * lie DRY-15.1 forbids a dry run: the coverage of a subset offered as the
 * coverage of a selection. Until then the report says how many records were
 * enumerated and <b>not</b> how many there are: {@code Page<T>} carries no
 * total for any connector, and introducing one for a progress line would mean
 * extending the D8 contract with a flag nobody else would read (COV-4).
 *
 * @param enumeratedAt  when the enumeration ran — without it the report reads
 *                      as a statement about the data now, which it is not
 * @param configVersion the version of the document coverage was computed
 *                      against (COV-14)
 * @param uncoveredValues the values that had no correspondence <b>when this was
 *                      read</b>: the verdict is taken here, so a correction to
 *                      the dictionary or the registry shows without enumerating
 *                      the selection again (COV-5)
 * @param absences      records that carried no value at an address at all
 *                      (COV-7)
 * @param documentSites how often each conditional entry and skip rule fired,
 *                      zero included (COV-9)
 * @param fieldsSubstitutingADefault the fields whose {@code onUnmapped} policy
 *                      substitutes a default: at a running flow such a field
 *                      raises nothing, so its coverage is visible from nowhere
 *                      at all, and the report has to say so (COV-18.2)
 * @param recordsUnmappable how many records the flow's own mapping could not be
 *                      computed for at all (COV-19). They contributed nothing,
 *                      so a report silent about them would offer an all-clear
 *                      over records nothing could even read
 * @param valuesAccumulated how many distinct values the pass accumulated in all
 * @param valuesRead    how many of them this answer carries — the most-met
 *                      first. Values are bounded by the data rather than by the
 *                      document, and the selection that makes them uncountable
 *                      is exactly the one this report is asked about
 */
public record CoverageReport(
        CoverageUnit unit,
        long configVersion,
        Instant enumeratedAt,
        Optional<Instant> completedAt,
        boolean enumerationComplete,
        long recordsEnumerated,
        long recordsSkipped,
        long recordsUnmappable,
        int valuesAccumulated,
        int valuesRead,
        List<CoverageRow> uncoveredValues,
        List<CoverageRow> absences,
        List<CoverageRow> documentSites,
        List<String> fieldsSubstitutingADefault,
        List<CoverageCaveat> caveats) {

    public CoverageReport {
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(enumeratedAt, "enumeratedAt");
        Objects.requireNonNull(completedAt, "completedAt");
        uncoveredValues = List.copyOf(Objects.requireNonNull(uncoveredValues, "uncoveredValues"));
        absences = List.copyOf(Objects.requireNonNull(absences, "absences"));
        documentSites = List.copyOf(Objects.requireNonNull(documentSites, "documentSites"));
        fieldsSubstitutingADefault = List.copyOf(
                Objects.requireNonNull(fieldsSubstitutingADefault, "fieldsSubstitutingADefault"));
        caveats = List.copyOf(Objects.requireNonNull(caveats, "caveats"));
    }

    /** Whether this answer carries every value the pass accumulated. */
    public boolean everyAccumulatedValueRead() {
        return valuesRead >= valuesAccumulated;
    }

    /**
     * Whether the report may say that nothing is uncovered.
     *
     * <p>An empty list is not that claim. On an enumeration still in progress
     * it means "nothing has been met so far", and the two are separated here
     * rather than left to whoever renders the answer — a screen reading an
     * empty list as an all-clear is precisely the failure this asymmetry exists
     * to prevent (COV-4, UI-24).
     *
     * <p>Two further things withhold the claim, and each for the same reason
     * the first does. A pass that could not put every record through the
     * mapping has records that contributed no values at all, and an all-clear
     * over them is an all-clear about what nobody read (COV-19). And an answer
     * carrying the most-met of the accumulated values says nothing about the
     * ones it did not carry — the verdict is taken over what was read.
     */
    public boolean noUncoveredValuesFound() {
        return enumerationComplete
                && uncoveredValues.isEmpty()
                && recordsUnmappable == 0
                && everyAccumulatedValueRead();
    }
}
