package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.PageCursor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Where a listing resumes: the change time it is anchored on, and <b>which
 * entities were already handed out at exactly that change time</b>.
 *
 * <p><b>A value, never an offset.</b> sferaTasks' {@code page} parameter is
 * right there and inviting, and carrying it here would be wrong in the case
 * that matters: an entity updated while the load runs moves to the end of an
 * ascending {@code updateDate} ordering, every entity after it shifts one
 * position toward the front, and the next page then starts one record too late.
 * That record is skipped, and nothing afterwards can tell. D119 is about
 * exactly this, and D4 is why the opposite error is acceptable — a record read
 * twice is idempotent, a record never read is lost.
 *
 * <p><b>A set, because there is no tiebreak to compare against</b> (D-SF6).
 * sferaTasks ignores a second sort key, refuses ordering comparisons on
 * {@code number}, and accepts an {@code id} filter that answers {@code 200} and
 * matches nothing — so no order within one change time can be requested, and
 * none is promised. Discarding an already-read prefix by comparing identities
 * would assume one: the moment the API returned that group differently, the
 * records sorting "below" the last one read would be dropped, silently. The set
 * costs one page of re-reads per resumption and skips nothing.
 *
 * <p>The anchor is <b>inclusive</b> on its change time. A strict {@code >}
 * would drop every entity sharing the anchor's second that had not been read
 * yet, including across a restart — and the second is a wide window here, since
 * this API serializes change times truncated to it (D-SF14).
 *
 * <p>Opaque to the core (D119), which stores and returns it verbatim; the
 * Base64 wrapper is what makes "opaque" true in practice rather than by
 * convention. The encoded form names its own shape, so the shape after this one
 * can recognize this one — see {@link #decode(PageCursor)}.
 *
 * @param anchor    the change time the next listing filters from, inclusive
 * @param handedOut the identities already returned at exactly {@code anchor}
 */
public record SferaTasksCursor(Instant anchor, Set<String> handedOut) {

    /** The shape marker in the encoded form; the shape before this one was {@code (updateDate, id)}. */
    private static final int SHAPE = 2;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final char PREVIOUS_SHAPE_SEPARATOR = ' ';

    /**
     * <b>The anchor is normalized to the second this cursor is actually
     * filtered by</b>, and the seen set keeps its insertion order.
     *
     * <p>Truncating is not cosmetic. The query {@code listingPath} issues is
     * {@code updateDate >= <anchor truncated to the second>}, because that is
     * the precision this API speaks in (D-SF14) — so a cursor holding a
     * fractional anchor would ask sferaTasks for a second it then discarded
     * client-side, {@link #alreadyHandedOut} answering true for every record at
     * {@code .000Z} though the seen set names none of them. That is reachable:
     * a cursor decoded from the previous {@code (updateDate, id)} shape may
     * carry a fraction, and this connector promises that such a cursor re-reads
     * its second rather than losing it. Normalizing here makes the bound the
     * query uses and the bound the discard uses the same value, once, rather
     * than two truncations that can drift apart.
     *
     * <p>The set stays ordered because {@link #encode()} writes it out: an
     * immutable hash set would emit the identities in an order that depends on
     * a per-JVM salt, so two connectors at the same logical position would mint
     * different cursor strings.
     */
    public SferaTasksCursor {
        Objects.requireNonNull(anchor, "anchor");
        anchor = anchor.truncatedTo(ChronoUnit.SECONDS);
        handedOut = Collections.unmodifiableSet(
                new LinkedHashSet<>(Objects.requireNonNull(handedOut, "handedOut")));
    }

    /** The inclusive lower bound this cursor asks sferaTasks to filter on. */
    public Instant filterFrom() {
        return anchor;
    }

    /**
     * Whether a record read back under {@link #filterFrom()} was already handed
     * out — the client-side half of a keyset predicate this API cannot express,
     * since it offers no usable comparison on any identity-bearing field.
     *
     * <p>Compared against the same bound {@link #filterFrom()} put on the wire,
     * which is what the constructor's normalization guarantees.
     */
    public boolean alreadyHandedOut(Instant candidateChangedAt, String candidateNumber) {
        int byTime = candidateChangedAt.truncatedTo(ChronoUnit.SECONDS).compareTo(anchor);
        if (byTime != 0) {
            return byTime < 0;
        }
        return handedOut.contains(candidateNumber);
    }

    public PageCursor encode() {
        ObjectNode encoded = MAPPER.createObjectNode();
        encoded.put("v", SHAPE);
        encoded.put("anchor", anchor.toString());
        ArrayNode seen = encoded.putArray("seen");
        handedOut.forEach(seen::add);
        return new PageCursor(Base64.getUrlEncoder().withoutPadding()
                .encodeToString(encoded.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Reads back a cursor this connector minted, in this shape or the previous
     * one.
     *
     * <p><b>The previous shape degrades rather than failing</b> (task 3.12).
     * {@code load_progress.page_cursor} stores the encoded value opaquely and
     * never parses it (V7), and V11 restarts a side's load only when that
     * side's selection changes — so a value written in the earlier
     * {@code (updateDate, id)} shape survives the deploy that replaces the
     * shape. It is read as its anchor with an <em>empty</em> seen set: the
     * anchor's second is re-read whole, and a re-read record is idempotent
     * (D4), whereas refusing it would leave the flow standing until someone
     * cleaned out the progress row by hand.
     *
     * @throws ConnectorException if the token is neither shape. Starting over
     * from the beginning instead would re-read a whole backfill and, for a load
     * already past its match-index pass, create a second counterpart for every
     * record it re-read. Degrading is for a shape that was once produced here;
     * it is not for rubbish.
     */
    public static SferaTasksCursor decode(PageCursor cursor) {
        Objects.requireNonNull(cursor, "cursor");
        String raw;
        try {
            raw = new String(Base64.getUrlDecoder().decode(cursor.value()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new ConnectorException("Not a sferaTasks page cursor", e);
        }
        return raw.startsWith("{") ? currentShape(raw) : previousShape(raw);
    }

    private static SferaTasksCursor currentShape(String raw) {
        JsonNode decoded;
        try {
            decoded = MAPPER.readTree(raw);
        } catch (IOException e) {
            throw new ConnectorException("Not a sferaTasks page cursor", e);
        }
        if (decoded.path("v").asInt() != SHAPE) {
            throw new ConnectorException(
                    "sferaTasks page cursor of unknown shape " + decoded.path("v") + "; this connector"
                            + " produces shape " + SHAPE);
        }
        Set<String> handedOut = new LinkedHashSet<>();
        decoded.path("seen").forEach(seen -> handedOut.add(seen.asText()));
        return new SferaTasksCursor(instantIn(decoded.path("anchor").asText()), handedOut);
    }

    private static SferaTasksCursor previousShape(String raw) {
        // The id may itself contain anything, so the split is on the first
        // separator only — the same rule the shape it is being read out of used.
        int boundary = raw.indexOf(PREVIOUS_SHAPE_SEPARATOR);
        if (boundary < 0) {
            throw new ConnectorException("Not a sferaTasks page cursor");
        }
        return new SferaTasksCursor(instantIn(raw.substring(0, boundary)), Set.of());
    }

    private static Instant instantIn(String value) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            throw new ConnectorException("Not a sferaTasks page cursor", e);
        }
    }
}
