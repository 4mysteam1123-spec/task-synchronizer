package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Draft202012;
import com.networknt.schema.keyword.NonValidationKeyword;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The one place JSON Schema validation is performed, so that the envelope and
 * every registered section are judged by identical machinery — and the one
 * place a schema resource is read, so that every capability shipping one next
 * to its code reports a missing or unreadable resource the same way.
 *
 * <p>The validator library speaks Jackson 3 ({@code tools.jackson}) while the
 * rest of the core speaks Jackson 2 ({@code com.fasterxml}). Documents cross
 * that boundary as JSON text rather than by node conversion: text is the one
 * representation both versions agree on, and a converter between two Jackson
 * trees is exactly the kind of quiet lossiness (number widening, node identity)
 * that would make a validation result depend on which library saw the document.
 */
public final class JsonSchemas {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Draft 2020-12 plus this platform's own two keywords, declared as
     * carrying no validation aspect (FC-9).
     *
     * <p>Saying so out loud changes no outcome — an undeclared keyword is
     * ignored just the same — but an undeclared one is ignored <em>with a
     * warning</em>, and this deployment compiles its schemas at every start:
     * two lines per start, for ever, saying that a keyword the platform put
     * there on purpose is unknown to the validator. A reader who learns to
     * skip them skips the next unknown keyword too, which will be a typo.
     *
     * <p>What this must not become is a second home for the keywords. Where
     * they may appear is still declared by a section's own schema and by
     * nothing else ({@link NativeFieldMarks}); this only tells the validator
     * that neither of them judges a document.
     */
    private static final Dialect DIALECT = Dialect.builder(Draft202012.getInstance())
            .keyword(new NonValidationKeyword(NativeFieldMarks.NATIVE_FIELD))
            .keyword(new NonValidationKeyword(NativeFieldMarks.FLOW_SIDE))
            .build();

    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(DIALECT);

    private JsonSchemas() {
    }

    /**
     * @throws IllegalArgumentException if the schema itself is not a usable
     * JSON Schema — a capability registering a broken schema fails at
     * registration, not on the first document that happens to exercise it
     */
    static Schema compile(String schemaJson) {
        Objects.requireNonNull(schemaJson, "schemaJson");
        try {
            return REGISTRY.getSchema(schemaJson, InputFormat.JSON);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Not a usable JSON Schema: " + e.getMessage(), e);
        }
    }

    /**
     * Reads a schema shipped as a classpath resource — the normal way a
     * capability supplies the text {@link SectionDescriptor} wants.
     *
     * @throws IllegalStateException if no such resource is on the classpath: a
     * capability whose schema did not make it into the build has to fail at
     * registration, not answer with an empty schema that accepts everything
     */
    public static String readResource(String resourcePath) {
        try (InputStream stream = JsonSchemas.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IllegalStateException("Missing schema resource: " + resourcePath);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * @param source     what to attribute a failure to — {@link
     *                   ConfigViolation#ENVELOPE} or a section key
     * @param pathPrefix JSON pointer of {@code instance} within the whole
     *                   document, so a section's error still locates itself in
     *                   the document the author wrote
     * @return every violation, never only the first (D11 — a document is
     * corrected in one pass)
     */
    static List<ConfigViolation> validate(Schema schema, JsonNode instance, String source, String pathPrefix) {
        List<ConfigViolation> violations = new ArrayList<>();
        for (Error error : schema.validate(toJson(instance), InputFormat.JSON)) {
            violations.add(new ConfigViolation(source, pathPrefix + pointerOf(error), error.getMessage()));
        }
        return violations;
    }

    /**
     * The validator already reports an instance location as a JSON pointer
     * ({@code /sides/C}, {@code /scopes/0/name}), which is the document's own
     * addressing — so it is appended verbatim.
     *
     * <p>Nothing is translated here, and deliberately so: any rewriting of the
     * pointer corrupts the locations that matter most. Stripping the leading
     * {@code /} makes a root-relative location cease to be a pointer; splitting
     * on {@code .} tears apart a property name that legitimately contains one
     * (the envelope permits a selection like {@code custom.type}); and both
     * glue a section's prefix straight onto the first path step. A violation is
     * read next to the document it describes, so its location is the one field
     * that has to be exact.
     *
     * <p>The root location is the empty string, which appends to the prefix
     * unchanged — a violation about the section as a whole locates the section.
     */
    private static String pointerOf(Error error) {
        return error.getInstanceLocation().toString();
    }

    private static String toJson(JsonNode node) {
        try {
            return MAPPER.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }
}
