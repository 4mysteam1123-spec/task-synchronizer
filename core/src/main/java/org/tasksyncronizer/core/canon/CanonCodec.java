package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.erdtman.jcs.JsonCanonicalizer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Serializes a {@link CanonEntity} to a stable byte form and hashes it.
 *
 * <p>Hashing never goes through default Jackson serialization: unconfigured
 * key ordering is not guaranteed stable across JVM versions, dependency
 * upgrades, or map implementations, and an unstable hash turns every such
 * change into a storm of false conflicts. Instead, the entity is first
 * rendered to a JSON string (ordering irrelevant at this step) and then
 * re-serialized deterministically via RFC 8785 (JSON Canonicalization
 * Scheme) before hashing.
 *
 * <p><b>Numeric fields are canonicalized as IEEE-754 double, per RFC 8785
 * itself</b> — every JSON number is defined by the RFC as an ECMAScript
 * Number value, not an arbitrary-precision decimal. Two consequences follow,
 * neither fixable while staying RFC 8785-compliant (see design.md: a
 * hand-rolled alternative was rejected precisely to avoid reinventing this
 * kind of edge case): an integer beyond 2^53 loses precision on
 * canonicalization, and {@code 5} vs {@code 5.0} canonicalize to the same
 * bytes and hash, so {@link #fromCanonicalJson} cannot promise to hand back
 * the same {@link JsonNode} subtype ({@code IntNode} vs {@code DoubleNode})
 * it was given — only the same numeric value and hash, which is what D44
 * actually requires. A field whose exact integer value must survive the
 * round trip (an id near or beyond 2^53, say) should be carried as a JSON
 * string, not a JSON number.
 */
public final class CanonCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private CanonCodec() {
    }

    /** Renders {@code entity} to RFC 8785 canonical JSON bytes. */
    public static byte[] canonicalize(CanonEntity entity) {
        try {
            String json = MAPPER.writeValueAsString(toJsonNode(entity));
            return new JsonCanonicalizer(json).getEncodedUTF8();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to canonicalize canon entity " + entity.id(), e);
        }
    }

    /** SHA-256 hash of {@code entity}'s canonical form, as lowercase hex. */
    public static String hash(CanonEntity entity) {
        return hash(canonicalize(entity));
    }

    /** SHA-256 hash of already-canonicalized bytes, as lowercase hex. */
    public static String hash(byte[] canonicalBytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonicalBytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is a JDK-guaranteed algorithm", e);
        }
    }

    /**
     * Parses a {@link CanonEntity} back out of bytes produced by
     * {@link #canonicalize(CanonEntity)}. Together with {@code canonicalize},
     * this is the structural round trip the reversibility invariant (D44) is
     * verified against at the canon-model level; a connector's own
     * {@code fromCanon(toCanon(x))} round trip (per mapping-config field
     * {@code kind}) is a separate, connector-owned reversibility contract
     * built on top of this one.
     */
    public static CanonEntity fromCanonicalJson(byte[] canonicalBytes) {
        try {
            JsonNode root = MAPPER.readTree(canonicalBytes);

            Map<String, List<String>> links = new LinkedHashMap<>();
            requiredField(root, "links").properties().forEach(entry -> {
                List<String> targets = new ArrayList<>();
                entry.getValue().forEach(target -> targets.add(target.asText()));
                links.put(entry.getKey(), targets);
            });

            Map<String, JsonNode> fields = new LinkedHashMap<>();
            requiredField(root, "fields").properties().forEach(entry -> fields.put(entry.getKey(), entry.getValue()));

            return new CanonEntity(
                    requiredField(root, "id").asText(),
                    requiredField(root, "type").asText(),
                    Instant.parse(requiredField(root, "updatedAt").asText()),
                    requiredField(root, "deleted").asBoolean(),
                    links,
                    fields,
                    requiredField(root, "canonVersion").asInt());
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to parse canonical JSON", e);
        }
    }

    /**
     * @throws IllegalArgumentException with a diagnosable message if
     * {@code fieldName} is missing — rather than a bare NPE further downstream
     * — so bytes from an unexpected shape (e.g. a future or older canon
     * version) fail clearly instead of cryptically.
     */
    private static JsonNode requiredField(JsonNode root, String fieldName) {
        JsonNode value = root.get(fieldName);
        if (value == null) {
            throw new IllegalArgumentException(
                    "Canonical JSON is missing required field '" + fieldName + "': " + root);
        }
        return value;
    }

    /**
     * Canonical RFC 8785 bytes of a single field value, for per-field
     * hashing. {@link JsonCanonicalizer} only accepts an object or array as
     * the document root, so a scalar field value is wrapped in a
     * single-key object before canonicalizing; the wrapper is fixed and
     * contributes nothing to hash collisions between distinct values.
     */
    public static byte[] canonicalizeFieldValue(JsonNode value) {
        try {
            ObjectNode wrapper = MAPPER.createObjectNode();
            wrapper.set("value", value);
            return new JsonCanonicalizer(MAPPER.writeValueAsString(wrapper)).getEncodedUTF8();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to canonicalize field value", e);
        }
    }

    /** SHA-256 hash of a single field value's canonical form, as lowercase hex. */
    public static String hashFieldValue(JsonNode value) {
        return hash(canonicalizeFieldValue(value));
    }

    /**
     * Per-field hashes of every entry in {@code entity.fields()}, keyed the
     * same. This is the granularity the persisted snapshot (D47) and echo
     * detection compare against — a single changed field must not require
     * re-hashing the whole entity.
     */
    public static Map<String, String> fieldHashes(CanonEntity entity) {
        return fieldHashes(entity.fields());
    }

    /**
     * The same, over a bare map of canonical values — what a caller holding a
     * snapshot's fields rather than a whole entity has in hand.
     *
     * <p>Here rather than at each such caller, and that is not tidiness: a
     * canon version bump changes how a field value is hashed (D47), and a
     * snapshot whose {@code fields} and {@code field_hashes} were produced by
     * two copies of this loop is detectable by nothing at all — the one thing
     * it shows up as is a comparison finding every field changed on every pair.
     */
    public static Map<String, String> fieldHashes(Map<String, JsonNode> fields) {
        Map<String, String> hashes = new LinkedHashMap<>();
        fields.forEach((name, value) -> hashes.put(name, hashFieldValue(value)));
        return hashes;
    }

    private static ObjectNode toJsonNode(CanonEntity entity) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", entity.id());
        node.put("type", entity.type());
        node.put("updatedAt", entity.updatedAt().toString());
        node.put("deleted", entity.deleted());
        node.put("canonVersion", entity.canonVersion());

        ObjectNode linksNode = node.putObject("links");
        for (Map.Entry<String, List<String>> link : entity.links().entrySet()) {
            ArrayNode targets = linksNode.putArray(link.getKey());
            link.getValue().forEach(targets::add);
        }

        ObjectNode fieldsNode = node.putObject("fields");
        entity.fields().forEach(fieldsNode::set);

        return node;
    }
}
