package org.tasksyncronizer.core.attachments;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import java.util.Objects;
import java.util.UUID;

/**
 * What the attachment job publishes about its own work (LINK-33).
 *
 * <p>A flow whose attachments are not moving is otherwise indistinguishable
 * from a flow that has none: both look like an attachment job that carries
 * nothing every tick.
 *
 * <p><b>Nothing in this artifact creates a {@link MeterRegistry}</b>, so in the
 * deployable jar these go nowhere — which is why the tick also says its counts
 * in a log line. A number published only as a metric is published nowhere.
 */
public interface AttachmentMetrics {

    /** Attachments carried, and the bytes they came to. */
    void carried(UUID flowId, int attachments, long bytes);

    /** Rows this tick passed over because an open incident holds their pair. */
    void blocked(UUID flowId, int rows);

    /** Rows this tick closed because the deployment's size limit refuses them. */
    void closedByTheLimit(UUID flowId, int rows);

    /** For a deployment with no registry — the job runs, unreported. */
    static AttachmentMetrics none() {
        return new AttachmentMetrics() {
            @Override
            public void carried(UUID flowId, int attachments, long bytes) {
            }

            @Override
            public void blocked(UUID flowId, int rows) {
            }

            @Override
            public void closedByTheLimit(UUID flowId, int rows) {
            }
        };
    }

    /** Counters on a registry, tagged by flow. */
    static AttachmentMetrics on(MeterRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        return new AttachmentMetrics() {
            @Override
            public void carried(UUID flowId, int attachments, long bytes) {
                if (attachments > 0) {
                    registry.counter("attachments.carried", tags(flowId)).increment(attachments);
                    registry.counter("attachments.bytes", tags(flowId)).increment(bytes);
                }
            }

            @Override
            public void blocked(UUID flowId, int rows) {
                if (rows > 0) {
                    registry.counter("attachments.blocked", tags(flowId)).increment(rows);
                }
            }

            @Override
            public void closedByTheLimit(UUID flowId, int rows) {
                if (rows > 0) {
                    registry.counter("attachments.closed_by_limit", tags(flowId)).increment(rows);
                }
            }

            private Tags tags(UUID flowId) {
                return Tags.of("flow", flowId.toString());
            }
        };
    }
}
