package org.tasksyncronizer.core.restore;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.changeapplication.Restoration;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.CounterpartNotAttemptedException;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.RestoreReason;

import java.util.Objects;

/**
 * The executor of a restore: a pair made creatable again, and the one creation
 * path there is (D152, RST-4, RST-5).
 *
 * <p><b>Not an executor of its own beside the creation path.</b> Everything the
 * creation door knows about interruptions — the pair written before its
 * counterpart, the permit taken away before {@code create}, the uncertainty of
 * an unnamed outcome, the first snapshot out of what was applied, the
 * attachment references in the same commit — is inherited by rebinding the pair
 * into a reservation and handing its surviving record to that door (D135). A
 * second executor would state those orderings a second time, and the first
 * statement already cost a review to find its only safe order.
 *
 * <p><b>In the same tick</b> (RST-5.1), the form {@code CD-5} gives a pair the
 * D69 sweep releases. What the hand-over does not finish, the pass creating
 * permitted pairs does (IL-21): the rebinding committed with the permit, so a
 * failure after it leaves exactly the pair that pass selects.
 */
public final class EntityRestore implements Restoration {

    private static final Logger LOG = LoggerFactory.getLogger(EntityRestore.class);

    private final PairLifecycle lifecycle;
    private final LoadedRecordSink door;

    /**
     * @param door the one door for a record whose pair exists (IL-8, D135) — the
     *             same {@code LoadMatcher} every other delivery reaches
     */
    public EntityRestore(PairLifecycle lifecycle, LoadedRecordSink door) {
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.door = Objects.requireNonNull(door, "door");
    }

    @Override
    public boolean enabledFor(JsonNode document) {
        return RestoreSettings.from(document).enabled();
    }

    @Override
    public void restore(DSLContext lockedContext, EntityPair pair, SideLabel lost, RestoreReason reason,
                        LoadedRecord surviving) {
        Objects.requireNonNull(surviving, "surviving");
        if (surviving.side() != lost.other()) {
            throw new IllegalArgumentException(
                    "the record a restore is created from is the surviving side's (" + lost.other()
                            + "), and this one was read from side " + surviving.side());
        }
        lifecycle.rebindForRestore(lockedContext, pair.id(), lost, reason);
        try {
            door.accept(surviving, lockedContext);
        } catch (CounterpartNotAttemptedException | TransientConnectorException e) {
            // Nothing was written, and the door said so: the pair is in PENDING
            // with its permit, and the pass creating permitted pairs picks it up
            // (IL-21, RST-5.2). Let out of here, the failure would stop the
            // detection of the whole (selection, side) this record came from,
            // over a creation that has somewhere else to happen.
            LOG.warn("Flow {}: pair {} was rebound for a restore on side {} and its creation did not"
                            + " happen in this tick ({}); the pass creating permitted pairs will create it",
                    pair.flowId(), pair.id(), lost, e.getClass().getSimpleName(), e);
        }
    }
}
