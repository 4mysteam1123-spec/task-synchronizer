package org.tasksyncronizer.api.conflictconsole;

import io.swagger.v3.oas.annotations.Operation;
import org.jooq.DSLContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.api.MalformedPeriodException;
import org.tasksyncronizer.core.conflictconsole.DiscardedEntry;
import org.tasksyncronizer.core.conflictconsole.DiscardedValueRead;
import org.tasksyncronizer.core.conflictconsole.FlowDiscards;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The conflict console over HTTP (OCC-1): what the platform destroyed, by pair
 * and by flow.
 *
 * <p>Every path here reads. Decisions about what to do with a conflict belong to
 * {@code conflict-decisions} (D153), and the journal's one writer is the tick
 * (CR-8). Up on the console's own flag, and bringing no security filter chain of
 * its own: which paths are open is declared by the module that owns the chain
 * (OPS-17.2).
 */
@RestController
@RequestMapping("/api/console")
public class ConflictConsoleController {

    /** The period the flow's list covers when none is named. */
    static final Duration DEFAULT_PERIOD = Duration.ofDays(30);

    private final DSLContext dsl;
    private final DiscardedValueRead journal;
    private final Clock clock;

    public ConflictConsoleController(DSLContext dsl, DiscardedValueRead journal, Clock clock) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Operation(summary = "What the platform destroyed on this pair, newest first",
            description = "Rows of the journal of discarded values (D52, CR-8). A row whose"
                    + " external write was never confirmed is a decision taken, not a value"
                    + " lost (CR-8.2). An empty list means the platform discarded nothing of"
                    + " this pair.")
    @GetMapping("/pairs/{pairId}/discarded")
    public List<DiscardedEntry> ofPair(@PathVariable UUID pairId) {
        return journal.ofPair(dsl, pairId);
    }

    @Operation(summary = "What the platform destroyed in this flow over a period, by field",
            description = "Rows outlive their pair (CR-8.3): a row whose pair is gone says so"
                    + " and names the pair's identifier. The period runs from `since` to now,"
                    + " thirty days by default; the counts per field are over the whole period"
                    + " and the answer says when its rows were cut short.")
    @GetMapping("/flows/{flowId}/discarded")
    public FlowDiscards ofFlow(
            @PathVariable UUID flowId,
            @RequestParam(required = false) String since,
            @RequestParam(defaultValue = "200") int limit) {

        return journal.ofFlow(dsl, flowId, periodStart(since), limit);
    }

    private Instant periodStart(String since) {
        if (since == null || since.isBlank()) {
            return clock.instant().minus(DEFAULT_PERIOD);
        }
        try {
            return Instant.parse(since);
        } catch (DateTimeParseException e) {
            throw new MalformedPeriodException(since);
        }
    }
}
