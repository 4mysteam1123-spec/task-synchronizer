package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Renders the address an operator opens to go and fix a record (D67, OPS-2).
 *
 * <p><b>Rendered when the incident is raised and stored on the row</b>, never
 * recomputed when the row is read. Recomputing would reintroduce exactly the
 * lookup the row is denormalized to avoid — and it would do so on the path an
 * operator takes while something is broken, which is the worst moment for it.
 *
 * <p>The cost is a URL that goes stale if the record's address changes
 * afterwards. That is a documented limitation rather than a defect, and it is
 * bounded by keying the template on a stable external identifier.
 */
public final class RecordUrls {

    /** Where the record's identifier goes in a template. */
    private static final String ID = "{id}";

    /** RFC 3986's unreserved set: what needs no escaping anywhere in a URL. */
    private static final String UNRESERVED =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~";

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private final JsonNode section;

    private RecordUrls(JsonNode section) {
        this.section = section;
    }

    /** What {@code document} declares, or a renderer that declares nothing. */
    public static RecordUrls from(JsonNode document) {
        Objects.requireNonNull(document, "document");
        return new RecordUrls(document.path(OperatorConsoleSections.RECORD_URLS_KEY));
    }

    /**
     * The address of {@code externalId} on {@code side}, or null where either
     * the flow declares no template for that side or there is no record to
     * address.
     *
     * <p>Null rather than a half-rendered address: a link that opens the
     * collection's root, or one with a literal {@code {id}} in it, sends the
     * operator somewhere and tells them nothing — worse than no link, which at
     * least leaves the identifier beside it to search by. A template written
     * without {@code {id}} is refused by this section's schema, so the check
     * here is what survives a document stored before it was.
     *
     * <p><b>The identifier is percent-encoded, and that is not politeness.</b>
     * An external identifier is an unconstrained string — the same fact that
     * makes {@code LinkDependency} escape one before putting it in a key — and
     * substituted raw, an id carrying {@code #} truncates the address at the
     * fragment, one carrying {@code ?} turns the rest of the path into a query,
     * and a space or a {@code %} makes the link invalid outright. The operator
     * lands somewhere else and nothing says the address was spoilt, while the
     * whole point of the field is to lead to the record (D67).
     */
    public String of(SideLabel side, String externalId) {
        if (side == null || externalId == null) {
            return null;
        }
        JsonNode template = section.path(side.name()).path("template");
        if (!template.isTextual() || !template.asText().contains(ID)) {
            return null;
        }
        return template.asText().replace(ID, encoded(externalId));
    }

    /**
     * RFC 3986 percent-encoding down to the unreserved set.
     *
     * <p>Deliberately not {@code URLEncoder}, which is {@code
     * application/x-www-form-urlencoded} and writes a space as {@code +} — right
     * in a query value, wrong in a path segment, and the template decides which
     * of the two this is. Escaping everything but the unreserved characters is
     * correct in both places, at the cost of encoding a few characters that
     * would have been safe.
     */
    private static String encoded(String externalId) {
        StringBuilder encoded = new StringBuilder(externalId.length());
        for (byte octet : externalId.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (octet & 0xFF);
            if (UNRESERVED.indexOf(c) >= 0) {
                encoded.append(c);
            } else {
                encoded.append('%').append(HEX[(octet >> 4) & 0xF]).append(HEX[octet & 0xF]);
            }
        }
        return encoded.toString();
    }
}
