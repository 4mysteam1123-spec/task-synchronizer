package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.PageCursor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;

/**
 * Where a listing resumes: <b>a value, never an offset</b> (D119, D-T6).
 *
 * <p>TFS's WIQL result is paged by {@code $top}, and an offset over it is right
 * there and inviting. It is wrong in the case that matters: a work item edited
 * while a load paginates moves to the end of an ascending
 * {@code System.ChangedDate} ordering, every work item after it shifts one
 * position toward the front, and the next page then starts one record too late.
 * That record is skipped and nothing afterwards can tell. D4 is why the
 * opposite error is acceptable — a record read twice is idempotent, a record
 * never read is lost.
 *
 * <p><b>Two shapes, because the two listings are ordered differently.</b>
 * {@code listChanged} is ordered {@code (System.ChangedDate, System.Id)} and
 * resumes on both; {@code listIds} takes no watermark and is ordered by
 * {@code System.Id} alone, so its cursor carries the id alone. A WIQL result
 * carries references only — {@code {id, url}}, whatever the {@code SELECT}
 * names — so an id listing has no change time to record without a second read
 * it has no reason to make. A cursor of the wrong kind is <b>refused by
 * name</b>: read as the other kind it would resume an ordering it was never
 * minted under, which is a skip rather than an error.
 *
 * <p>Opaque to the core (D119), which stores and returns it verbatim; the
 * Base64 wrapper is what makes "opaque" true in practice rather than by
 * convention. The encoded form names its own shape, so a later shape can
 * recognize this one.
 *
 * @param changedAt the change time the next page filters from, present only for
 *                  a {@code listChanged} cursor
 * @param id        the last work item id handed out
 */
public record MsTfsCursor(Optional<Instant> changedAt, long id) {

    /** The shape marker in the encoded form. */
    private static final int SHAPE = 1;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public MsTfsCursor {
        Objects.requireNonNull(changedAt, "changedAt");
    }

    /** The keyset position of a {@code listChanged} page: change time and id. */
    public static MsTfsCursor afterChanged(Instant changedAt, long id) {
        return new MsTfsCursor(Optional.of(Objects.requireNonNull(changedAt, "changedAt")), id);
    }

    /** The keyset position of a {@code listIds} page: the id alone. */
    public static MsTfsCursor afterId(long id) {
        return new MsTfsCursor(Optional.empty(), id);
    }

    /** Whether this position was minted under the {@code (ChangedDate, Id)} ordering. */
    public boolean ordersByChangeTime() {
        return changedAt.isPresent();
    }

    /**
     * Whether a record read back under an inclusive anchor was already handed
     * out — the client-side half of the keyset predicate, used when the server
     * cannot express the exact one or evaluates change times at coarser
     * precision than this cursor records (TFS-4.4).
     *
     * <p>Ordered the way the server orders: by change time, then by id.
     */
    public boolean alreadyHandedOut(Instant candidateChangedAt, long candidateId) {
        if (changedAt.isEmpty()) {
            return candidateId <= id;
        }
        int byTime = candidateChangedAt.compareTo(changedAt.get());
        return byTime < 0 || (byTime == 0 && candidateId <= id);
    }

    public PageCursor encode() {
        ObjectNode encoded = MAPPER.createObjectNode();
        encoded.put("v", SHAPE);
        changedAt.ifPresent(instant -> encoded.put("t", instant.toString()));
        encoded.put("id", id);
        return new PageCursor(Base64.getUrlEncoder().withoutPadding()
                .encodeToString(encoded.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Reads back a cursor this connector minted.
     *
     * @param ordersByChangeTime what the caller's listing is ordered by, so a
     *                           cursor from the other listing is refused rather
     *                           than silently resuming an ordering it was never
     *                           minted under
     * @throws ConnectorException if the token is not this connector's, or is of
     *                            the wrong kind. Starting over from the
     *                            beginning instead would re-read a whole
     *                            backfill and, for a load already past its
     *                            match-index pass, create a second counterpart
     *                            for every record it re-read
     */
    public static MsTfsCursor decode(PageCursor cursor, boolean ordersByChangeTime) {
        Objects.requireNonNull(cursor, "cursor");
        String raw;
        try {
            raw = new String(Base64.getUrlDecoder().decode(cursor.value()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new ConnectorException("Not an ms-tfs page cursor", e);
        }
        JsonNode decoded;
        try {
            decoded = MAPPER.readTree(raw);
        } catch (IOException e) {
            throw new ConnectorException("Not an ms-tfs page cursor", e);
        }
        if (decoded.path("v").asInt() != SHAPE) {
            throw new ConnectorException(
                    "ms-tfs page cursor of unknown shape " + decoded.path("v") + "; this connector"
                            + " produces shape " + SHAPE);
        }
        if (!decoded.path("id").isIntegralNumber()) {
            throw new ConnectorException("Not an ms-tfs page cursor: it names no work item id");
        }
        MsTfsCursor position = decoded.has("t")
                ? afterChanged(instantIn(decoded.path("t").asText()), decoded.path("id").asLong())
                : afterId(decoded.path("id").asLong());
        if (position.ordersByChangeTime() != ordersByChangeTime) {
            throw new ConnectorException(
                    "This ms-tfs page cursor was minted under the "
                            + (position.ordersByChangeTime() ? "(ChangedDate, Id)" : "(Id)")
                            + " ordering and cannot resume a listing ordered by "
                            + (ordersByChangeTime ? "(ChangedDate, Id)" : "(Id)")
                            + "; resuming it there would skip every record between the two positions");
        }
        return position;
    }

    private static Instant instantIn(String value) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            throw new ConnectorException("Not an ms-tfs page cursor: unreadable change time", e);
        }
    }
}
