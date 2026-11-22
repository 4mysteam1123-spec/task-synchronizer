package org.tasksyncronizer.core.changeapplication;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

/**
 * An operator's decision about one pair that a tick has taken and nobody has
 * carried out yet, as the applying half reads it (D153, DEC-1).
 *
 * <p>Declared beside the port that hands it over, in the vocabulary of this
 * half, for the reason {@link DiscardedValue} is: the applying half says what it
 * executes without depending on who stores the decision.
 *
 * @param canonField    the field a {@link Form#TAKE_SIDE} is about
 * @param side          the side taken, or the surviving side of a carried deletion
 * @param snapshotHash  what the comparison block showed of the snapshot (DEC-6)
 * @param hashA         what it showed of side A, {@code null} where A held no value
 * @param hashB         what it showed of side B
 * @param survivorHash  what it showed of the surviving record, for a carried deletion
 */
public record OperatorDecision(
        UUID id,
        Form form,
        String canonField,
        SideLabel side,
        String snapshotHash,
        String hashA,
        String hashB,
        String survivorHash) {

    /** The three forms an executor of this half carries out (DEC-2, DEC-3, DEC-4). */
    public enum Form {
        TAKE_SIDE,
        CARRY_DELETION,
        RESTORE_RECORD
    }

    public OperatorDecision {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(form, "form");
    }

    /** What the operator was shown of {@code side}'s corner. */
    public String shownOn(SideLabel corner) {
        return corner == SideLabel.A ? hashA : hashB;
    }
}
