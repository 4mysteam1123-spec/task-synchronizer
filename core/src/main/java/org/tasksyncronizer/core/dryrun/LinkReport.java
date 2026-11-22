package org.tasksyncronizer.core.dryrun;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One target of one link field, and what the flow's pairs say about it (DRY-7).
 *
 * @param counterpart the id the receiving system knows the target by, or
 *                    {@code null} while nothing names it
 * @param selections  the selections that claimed the identifier, when more than
 *                    one pair did (D-U3); empty otherwise
 */
public record LinkReport(
        String canonField,
        String target,
        LinkStatus status,
        String counterpart,
        List<String> selections) {

    public LinkReport {
        Objects.requireNonNull(canonField, "canonField");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(status, "status");
        selections = List.copyOf(Objects.requireNonNull(selections, "selections"));
    }

    public Optional<String> counterpartIfKnown() {
        return Optional.ofNullable(counterpart);
    }
}
