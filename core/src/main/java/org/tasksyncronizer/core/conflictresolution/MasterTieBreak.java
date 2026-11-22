package org.tasksyncronizer.core.conflictresolution;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.changeapplication.MasterRule;
import org.tasksyncronizer.core.links.LinkWriteConfirmations;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;

/**
 * What this capability answers the applying half: which side breaks a tie, and
 * where the value it destroys is kept (CR-7, CR-8, CR-10).
 *
 * <p>Two things and no third. It does not compare, does not write to an
 * external system and does not move a pair: the comparison is
 * {@code change-application}'s (APL-1), the write travels the one path a change
 * travels (CR-7), and the escalation of what the rule does not settle is the
 * branch that was already there (APL-5). What is genuinely new is the tie-break
 * itself and the journal, and those are the only two things here.
 */
public final class MasterTieBreak implements MasterRule, LinkWriteConfirmations {

    private static final Logger LOG = LoggerFactory.getLogger(MasterTieBreak.class);

    private final DiscardedValueRepository journal;

    public MasterTieBreak(DiscardedValueRepository journal) {
        this.journal = Objects.requireNonNull(journal, "journal");
    }

    @Override
    public Optional<SideLabel> declaredBy(JsonNode document) {
        return MasterSettings.from(document);
    }

    @Override
    public void recordDiscarded(DSLContext dsl, DiscardedValue discarded) {
        // A stopped batch is written confirmed (RR-6.1): its writing is the
        // event, so this is where the threshold is asked about it (OCC-2).
        if (journal.record(dsl, discarded) && discarded.confirmed()
                && countsPerField(discarded)) {
            MasterAlertWarning.afterConfirmed(
                    dsl, LOG, discarded.flowId(), Set.of(discarded.canonField()));
        }
    }

    @Override
    public void confirmDiscarded(DSLContext unit, Collection<DiscardedValue> discarded) {
        if (journal.confirm(unit, discarded) == 0) {
            return;
        }
        Map<UUID, Set<String>> fieldsByFlow = new LinkedHashMap<>();
        discarded.stream().filter(MasterTieBreak::countsPerField).forEach(row ->
                fieldsByFlow.computeIfAbsent(row.flowId(), flow -> new LinkedHashSet<>())
                        .add(row.canonField()));
        fieldsByFlow.forEach((flowId, fields) ->
                MasterAlertWarning.afterConfirmed(unit, LOG, flowId, fields));
    }

    /**
     * A carried deletion is an event of the record and not of a field (CR-14.3),
     * so it never takes a field over the per-field threshold; and what an
     * operator's decision destroyed is not the rule outweighing anybody, so it
     * never does either (DEC-8, D153).
     */
    private static boolean countsPerField(DiscardedValue row) {
        return row.kind() == DiscardedValue.Kind.MASTER_RESOLUTION
                || row.kind() == DiscardedValue.Kind.REPLAY_STOPPED;
    }

    /**
     * A master's win on a link field is written by the link pass, not by the
     * applier, so its row is confirmed there (LINK-14, CR-8.2).
     */
    @Override
    public void confirmed(DSLContext unit, UUID pairId, Set<String> fields) {
        if (journal.confirmOutstanding(unit, pairId, fields) > 0) {
            MasterAlertWarning.afterConfirmedOnPair(unit, LOG, pairId, fields);
        }
    }
}
