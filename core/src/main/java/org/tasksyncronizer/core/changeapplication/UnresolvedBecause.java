package org.tasksyncronizer.core.changeapplication;

/**
 * Why a divergence of both sides was left where it stood (CR-13, OPS-7).
 *
 * <p><b>A classified field of the incident detail, and never an explanation in
 * its text.</b> The detail is hashed whole into the fingerprint the threshold
 * groups by (OPS-4), so an explanation that will one day be reworded splits one
 * cause into two: the row raised under the old wording stays open beside the
 * new one, on the same pair and the same cause, and the threshold — which
 * counts distinct pairs <em>within</em> a fingerprint — counts them apart. The
 * flow at its threshold then stops later, or never, and nothing reports it. The
 * form is {@code REVISION_REPLAY_BLOCKED}'s {@code errorType}, for the same
 * reason.
 *
 * <p><b>Two are residues of the master rule, and each is somebody else's
 * unfinished work or the flow's own decision — never a defect of the rule.</b>
 * The other two are the absence of the rule itself and the absence of anything
 * to compare against: a pair whose links have no baseline (LINK-20.6). "Master
 * edited while the slave's record went" is not among them: it is a question
 * about the record's existence, decided once for the record by the restore
 * ({@code entity-restore}) and presented, where the flow does not declare one,
 * as a contested deletion (CR-5, CR-13.4).
 */
public enum UnresolvedBecause {

    /**
     * This flow declares no master, so there is nothing to ask (CR-10.3).
     *
     * <p>Not a residue of the rule but its absence, and the behaviour is
     * exactly what it was before {@code conflict-resolution} existed (APL-5).
     */
    NO_MASTER_DECLARED("NoMasterDeclared"),

    /**
     * The pair has no baseline for its links, and its sides name different
     * sets (LINK-20.6, CR-13).
     *
     * <p>Without a baseline what one side removed cannot be told from what the
     * other added, so neither the elementwise merge (LINK-15) nor the master
     * rule (LINK-14) has anything to decide — whatever the field's cardinality
     * or strategy. Taking the empty set for a baseline is what CANON-10 forbids,
     * and taking the intersection of the two sets is the same substitution, only
     * subtler: an element of one side reads as added although the other may have
     * removed it.
     */
    NO_LINK_BASELINE("NoLinkBaseline"),

    /**
     * Master's win is expressed as an absence: the field is gone on master's
     * side, or master's whole record is (CR-16.2, CR-6.2).
     *
     * <p>Executing it would mean clearing the field on the slave, or deleting
     * its record, and carrying the disappearance of a field belongs to
     * {@code deletions} (APL-3.3) — whose transfer this flow has not declared
     * (DEL-13). The asymmetry with {@link #NO_MASTER_DECLARED}'s mirror case is
     * inherited rather than invented: the rule runs exactly to the edge of what
     * is implemented.
     */
    MASTER_WINS_BY_ABSENCE("MasterWinsByAbsence"),

    /**
     * The way master's value would travel is closed on this record (CR-7.2,
     * APL-13).
     *
     * <p>Three things close it before anything is attempted, and they are one
     * answer: a skip rule suppresses the operation on this record, the polling
     * flag has closed the direction, or the receiving side declares no
     * {@code write} for this field. A fourth closes it only once the patch has
     * been computed, and lands here for the same reason rather than as a fifth
     * cause: the receiving side's {@code write} entry <em>is</em> declared but
     * did not fire on this record, or the mapping could not resolve a value for
     * it, so {@code patchOf} dropped the field and nothing reached that system
     * (APL-6.4). The declaration is structural and the patch is not, and the
     * difference is only visible after the write.
     *
     * <p>What must not happen in any of them is that the <em>other</em> side's
     * value is carried instead — choosing the winner by whose direction happens
     * to be open is a master declared outside the section master is declared in
     * (CR-10).
     */
    DIRECTION_SUPPRESSED("DirectionSuppressed");

    private final String errorType;

    UnresolvedBecause(String errorType) {
        this.errorType = errorType;
    }

    /** The value the incident detail's {@code errorType} carries. */
    public String errorType() {
        return errorType;
    }
}
