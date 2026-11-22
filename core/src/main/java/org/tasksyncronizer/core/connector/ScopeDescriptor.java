package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.erdtman.jcs.JsonCanonicalizer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Objects;

/**
 * A flow-configured filter fragment, carried to {@code listChanged}/{@code
 * listIds} as opaque JSON (D98).
 *
 * <p>"Opaque" is the point, not a caveat: the core passes this through without
 * reading inside it, and the connector alone validates and applies it against
 * its external API. Without the parameter, a flow's multiple named scopes
 * (D78, each with its own watermark) could not be polled differently through
 * one contract method.
 *
 * <p>Value semantics, so a scope can key a watermark: two descriptors built
 * from equal JSON are equal.
 */
public final class ScopeDescriptor {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** @see #everything() */
    private static final ScopeDescriptor EVERYTHING =
            new ScopeDescriptor(JsonNodeFactory.instance.objectNode());

    private final JsonNode value;

    private ScopeDescriptor(JsonNode value) {
        this.value = value;
    }

    /**
     * @param value the flow configuration fragment; must be a JSON object, so
     *              that a connector has named settings to validate rather than
     *              a bare scalar whose meaning it would have to guess
     */
    public static ScopeDescriptor of(JsonNode value) {
        Objects.requireNonNull(value, "value");
        if (!value.isObject()) {
            throw new IllegalArgumentException("scope must be a JSON object, was: " + value.getNodeType());
        }
        return new ScopeDescriptor(value.deepCopy());
    }

    /**
     * The whole of a side: the empty descriptor, which is what every flow has
     * handed its connectors since the contract shipped, and what a side that
     * declares no scope still gets.
     *
     * <p>Not a scope to reach for when a pass needs one — that comes from
     * {@code FlowSelection} alone. It is here so that "no scope declared"
     * has one value rather than a hand-built copy per call site.
     */
    public static ScopeDescriptor everything() {
        return EVERYTHING;
    }

    /**
     * The fragment, for the connector to interpret.
     *
     * <p>A defensive copy each call: the descriptor is passed to third-party
     * connector code, and a connector that mutated the node in place would
     * change what the <em>next</em> flow's poll sees.
     */
    public JsonNode asJson() {
        return value.deepCopy();
    }

    /**
     * A stable text identity of this scope — its RFC 8785 canonical form —
     * for telling one scope from another.
     *
     * <p>Compared, never parsed: the core still reads nothing inside a scope
     * (D98). What this exists for is the one question the core does have to
     * answer about a scope without understanding it — "is this the same scope
     * the persisted cursor was minted under" — since a cursor computed over one
     * filtered listing means nothing against another. Canonical rather than the
     * raw text, so a document whose keys were reordered in storage is still
     * recognized as the same selection.
     */
    public String fingerprint() {
        try {
            return new String(
                    new JsonCanonicalizer(MAPPER.writeValueAsString(value)).getEncodedUTF8(),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to canonicalize scope " + value, e);
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ScopeDescriptor other && value.equals(other.value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return "ScopeDescriptor" + value;
    }
}
