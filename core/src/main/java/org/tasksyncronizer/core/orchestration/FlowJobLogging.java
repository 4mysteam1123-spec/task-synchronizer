package org.tasksyncronizer.core.orchestration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * The one boundary every scheduled job passes through, and the only place this
 * platform writes a flow's identity into the logging context (D34's job is the
 * unit of work, so it is the unit of correlation too).
 *
 * <p><b>Why a context and not a parameter.</b> A tick reaches perhaps thirty
 * classes across six capabilities, and each of them writes lines about pairs,
 * records and fields. Left to repeat {@code "Flow {}"} in every message, some
 * of them do and some do not — the tree has both today — and a line that omits
 * it is unattributable the moment two flows tick at once, which under N11 is
 * the ordinary state of a deployment rather than a corner. {@link #FLOW} and
 * {@link #JOB} are therefore put in the MDC here, where they cannot be
 * forgotten, and the deployment's log pattern renders them on every line
 * (see {@code application.yml}). Messages that already name the flow keep doing
 * so: the two are not a duplication to be tidied away, because a message has to
 * stay readable in a deployment whose pattern was replaced.
 *
 * <p><b>What it says, and at which level.</b> A healthy tick is a routine
 * event whose only interesting property is that it happened at all, so its
 * start and its end are {@code DEBUG} — turned on for one flow while it is
 * being investigated, off in ordinary operation, where the capability's own
 * summary is the line worth having. Two exits are not routine and are louder:
 * a job that threw, and a job whose handler is missing on this node.
 *
 * <p><b>The stack trace is deliberately not here.</b> db-scheduler logs a
 * failed execution at {@code WARN} with the throwable, and a second copy of a
 * trace is worth less than the one line that names the failure in the domain's
 * own terms — which flow, which kind, and how long it ran before falling over.
 * The two are adjacent in the log and are meant to be read together; the
 * runbook says so.
 */
public final class FlowJobLogging {

    private static final Logger LOG = LoggerFactory.getLogger(FlowJobLogging.class);

    /** MDC key carrying the flow a line was written under. */
    public static final String FLOW = "flow";

    /** MDC key carrying the {@link FlowJobKind} a line was written under. */
    public static final String JOB = "job";

    private FlowJobLogging() {
    }

    /**
     * Runs {@code work} with {@code flowId} and {@code kind} in the logging
     * context, and reports how it ended.
     *
     * @param work what the scheduler would have run; {@code false} means the
     *             flow's advisory lock is held by another node and this cycle
     *             was skipped (D34)
     * @return whatever {@code work} returned
     */
    public static boolean around(UUID flowId, FlowJobKind kind, BooleanSupplier work) {
        // The previous values are restored rather than cleared: db-scheduler
        // hands a worker thread back to its pool, and a thread that leaves a
        // stale flow behind would attribute the *next* flow's lines to it —
        // a wrong answer, which is worse than no answer. Nothing nests these
        // today, and restoring costs nothing if nothing ever does.
        String previousFlow = MDC.get(FLOW);
        String previousJob = MDC.get(JOB);
        MDC.put(FLOW, flowId.toString());
        MDC.put(JOB, kind.name());

        long startedAt = System.nanoTime();
        try {
            LOG.debug("{} of flow {} started", kind, flowId);
            boolean ran = work.getAsBoolean();
            if (ran) {
                LOG.debug("{} of flow {} finished in {} ms", kind, flowId, millisSince(startedAt));
            } else {
                // Not a failure and not rare: every node but one skips every
                // tick of every flow it does not hold. DEBUG for that reason,
                // and worth having at all because "this node is doing nothing"
                // and "this node is stuck" look alike from outside.
                LOG.debug("{} of flow {} skipped after {} ms: another node holds the flow",
                        kind, flowId, millisSince(startedAt));
            }
            return ran;
        } catch (RuntimeException | Error failure) {
            // The failure's *type* and never its message. A connector words a
            // refusal about the request it refused: sferaTasks builds it as
            // `method + " " + path`, with the path still carrying the
            // percent-encoded scope predicate its query string is made of, and
            // MsTfsFailures.classify appends up to 512 characters of what the
            // server said — which, behind a gateway that answers an
            // unauthenticated request with a sign-in page, is HTML. Both are
            // exactly what "no request body, no response body and no query
            // string, at any level" puts off limits, and this is the one line
            // every failing job of every flow passes through. What the external
            // system said travels on the exception, which is where the incident
            // and db-scheduler's own stack trace read it from.
            LOG.warn("{} of flow {} failed after {} ms with {} — db-scheduler logs the stack trace"
                            + " and reschedules the execution (D35)",
                    kind, flowId, millisSince(startedAt), failure.getClass().getSimpleName());
            throw failure;
        } finally {
            restore(FLOW, previousFlow);
            restore(JOB, previousJob);
        }
    }

    private static void restore(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }

    private static long millisSince(long startedAt) {
        return Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
    }
}
