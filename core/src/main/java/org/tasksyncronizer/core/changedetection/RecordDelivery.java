package org.tasksyncronizer.core.changedetection;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.comments.CommentIntake;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.OwedReread;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The one entry a record a tick read reaches — whether a listing delivered it
 * from the overlap window or a verdict's debt had it read by address (CD-23,
 * D135).
 *
 * <p><b>One entry, so there is no second computation.</b> A record no pair
 * names goes to the creation path; one that has a pair is marked for its
 * comments and handed to the applying half, with everything that stands in
 * front of it. A re-read that took a shorter road — straight to the applier, or
 * through «re-evaluate the field the incident was about» — would part company
 * with the window's road on the first record where somebody had changed
 * something, and nothing would notice.
 *
 * <p><b>And the one place a debt is spent by delivery.</b> A record of the
 * owed side that passed through here settles the debt, provided it was read no
 * earlier than the debt was set (CD-23.7, CD-23.8): whatever carried it here,
 * the verdict's question — what does this record become now — has been
 * answered, and a second, addressed read of it under the flow's lock would be a
 * call for nothing. The debts are read once per tick, like the pairs with open
 * incidents are (OPS-9): in a flow nobody decided anything about the map is
 * empty and the test per record is free.
 */
final class RecordDelivery {

    private final LoadedRecordSink sink;
    private final ChangeApplication application;
    private final CommentIntake comments;
    private final EntityPairRepository pairs;

    RecordDelivery(
            LoadedRecordSink sink,
            ChangeApplication application,
            CommentIntake comments,
            EntityPairRepository pairs) {

        this.sink = Objects.requireNonNull(sink, "sink");
        this.application = Objects.requireNonNull(application, "application");
        this.comments = Objects.requireNonNull(comments, "comments");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
    }

    /**
     * Opens the tick's delivery, reading the flow's debts as they stand.
     *
     * <p>After the decisions and the pull, which are what owe them: opened
     * before, a debt the tick itself set would not be settled by the window
     * that answers it in the same tick.
     */
    Session open(DSLContext lockedContext, UUID flowId) {
        Map<Key, OwedReread> owed = new HashMap<>();
        for (OwedReread debt : pairs.allOwedRereads(lockedContext, flowId)) {
            owed.put(new Key(debt.pair().identity().selection(), debt.side(), debt.externalId()), debt);
        }
        return new Session(owed);
    }

    /** Which side of which record a debt is about. */
    private record Key(String selection, SideLabel side, String externalId) {
    }

    /** One tick's delivery. Not thread-safe and not needing to be: a tick runs on one thread (D34). */
    final class Session {

        private final Map<Key, OwedReread> owed;

        private Session(Map<Key, OwedReread> owed) {
            this.owed = owed;
        }

        /**
         * Hands a live record to the creation path or, if it has a pair, to the
         * applying half, and settles its side's debt.
         *
         * @param readAt when the record was read — the start of the page for a
         *               listing, the moment of the call for an addressed read
         * @return whether a counterpart was created for it
         */
        boolean deliver(
                StoredFlowConfig stored,
                LoadedRecord record,
                Connector connector,
                Supplier<ConfiguredSelection> configured,
                Instant readAt,
                DSLContext lockedContext) {

            if (sink.accept(record, lockedContext)) {
                return true;
            }
            // The sink created nothing, so this record either already has a pair
            // or was not to be created at all. Which of the two it is, and what
            // is owed to it, is the applier's to decide — it reads the pair
            // itself rather than being told, so that the one place that knows
            // what a pair's state means stays one place (CD-19, APL-8).
            comments.delivered(lockedContext, record.flowId(), stored.document(), record.selection(),
                    record.side(), connector, record.entity());
            application.apply(record, configured.get(), lockedContext);
            settle(record, readAt, lockedContext);
            return false;
        }

        /**
         * Hands the applying half a side that no longer serves its record — the
         * form in which an addressed read's «there is no such record» reaches it
         * on a flow that carries deletions, exactly as DEL-8's confirming read
         * does. What becomes of the pair is DEL-7's, decided in one place.
         */
        void deliverAbsence(
                LoadedRecord tombstone, ConfiguredSelection configured, Instant readAt,
                DSLContext lockedContext) {

            application.apply(tombstone, configured, lockedContext);
            settle(tombstone, readAt, lockedContext);
        }

        /**
         * Settles a debt whose question an addressed read answered without the
         * record going through: a named refusal, an absence nothing concludes
         * from, a side nobody reads any more (CD-23).
         */
        void answered(OwedReread debt, Instant at, DSLContext lockedContext) {
            owed.remove(new Key(debt.pair().identity().selection(), debt.side(), debt.externalId()));
            pairs.settleReread(lockedContext, debt.pair().id(), debt.side(), at);
        }

        /** Whether this debt is still standing in this tick — a window may have answered it since it was read. */
        boolean stillOwed(OwedReread debt) {
            return owed.containsKey(new Key(debt.pair().identity().selection(), debt.side(), debt.externalId()));
        }

        private void settle(LoadedRecord record, Instant readAt, DSLContext lockedContext) {
            if (owed.isEmpty()) {
                return;
            }
            Key key = new Key(record.selection(), record.side(), record.entity().id());
            OwedReread debt = owed.get(key);
            if (debt == null || readAt.isBefore(debt.owedSince())) {
                return;
            }
            if (pairs.settleReread(lockedContext, debt.pair().id(), debt.side(), readAt)) {
                owed.remove(key);
            }
        }
    }
}
