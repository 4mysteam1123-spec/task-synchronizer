package org.tasksyncronizer.core.mapping;

import java.util.ArrayList;
import java.util.List;

/**
 * Collects what the resolve functions resolved while one field was being
 * evaluated (DRY-4).
 *
 * <p>Off by default, and the default is not a micro-optimization: a backfill
 * resolves the same handful of values for every record of a whole selection and
 * reads none of this, while the one reader that does want it — a dry run —
 * evaluates one record on an operator's click.
 *
 * <p>Drained per field rather than per record, by {@link MappingComputer}: a
 * value's provenance belongs to the field it produced, and a single list for
 * the whole record would attribute every resolution to whichever field the
 * reader happened to look at.
 */
public sealed interface ResolutionTrace {

    /** Records one resolution, if this trace is recording at all. */
    void record(Resolution resolution);

    /** What has been recorded since the last drain, clearing it. */
    List<Resolution> drain();

    /** The trace a transfer runs with: nothing is kept and nothing is allocated. */
    static ResolutionTrace off() {
        return Off.INSTANCE;
    }

    /** The trace a dry run runs with. */
    static ResolutionTrace recording() {
        return new Recording();
    }

    final class Off implements ResolutionTrace {

        private static final Off INSTANCE = new Off();

        private Off() {
        }

        @Override
        public void record(Resolution resolution) {
            // Deliberately nothing: a transfer asks no question this answers.
        }

        @Override
        public List<Resolution> drain() {
            return List.of();
        }
    }

    /**
     * Unsynchronized on purpose: a context belongs to one side of one record and
     * its fields are evaluated one after another, so there is no second writer
     * for a lock to keep out.
     */
    final class Recording implements ResolutionTrace {

        private final List<Resolution> resolutions = new ArrayList<>();

        @Override
        public void record(Resolution resolution) {
            resolutions.add(resolution);
        }

        @Override
        public List<Resolution> drain() {
            if (resolutions.isEmpty()) {
                return List.of();
            }
            List<Resolution> drained = List.copyOf(resolutions);
            resolutions.clear();
            return drained;
        }
    }
}
