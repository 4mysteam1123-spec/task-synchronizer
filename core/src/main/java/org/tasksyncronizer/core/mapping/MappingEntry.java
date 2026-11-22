package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One entry of one directional section: where a canonical field is read from or
 * written to, and when this entry is the one that applies (MAP-18, MAP-19).
 *
 * <p>Several entries may claim one canonical field, each naming a different
 * native field — that is how "the due date lives in a different field for each
 * category of work item" is said in configuration rather than in a connector's
 * code. Which one applies is decided by {@link #when()} over the record of this
 * direction's own representation, first match wins, and the one entry without a
 * condition is the default that has to come last (MAP-19.4, MAP-19.5).
 *
 * <p><b>An entry with no expression reads its native field directly.</b> Not
 * "an expression compiled from the name": a native name with a dot in it —
 * every TFS field has one — would parse as a path into an object and evaluate
 * to nothing. The same two-form shape — a name <em>or</em> an expression —
 * used to be a match key's as well; that mechanism is gone (IL-18), and this is
 * now the only place the distinction is drawn.
 *
 * @param nativeFields the native fields this entry addresses. Exactly one for a
 *                     write, since a write has one address (MAP-8.5); one or
 *                     more for a read, since a composite key or a glued display
 *                     name legitimately draws on several
 * @param when         the applicability condition, or {@code null} for the
 *                     unconditional default
 * @param expression   the transformation, or {@code null} for direct access to
 *                     the single named field
 * @param onUnmapped   this entry's unresolved-value policy, or {@code null} to
 *                     take the declaration's (MAP-3.6)
 */
public record MappingEntry(
        List<String> nativeFields,
        MappingExpression when,
        MappingExpression expression,
        UnmappedPolicy onUnmapped) {

    public MappingEntry {
        nativeFields = List.copyOf(Objects.requireNonNull(nativeFields, "nativeFields"));
        if (nativeFields.isEmpty()) {
            throw new IllegalArgumentException("a mapping entry addresses at least one native field");
        }
        if (expression == null && nativeFields.size() > 1) {
            throw new IllegalArgumentException(
                    "direct access reads one native field; several have no reading without an expression");
        }
    }

    /**
     * Reads one entry of a directional section, in either the object form or
     * the string shortcut of MAP-18.6.
     */
    static MappingEntry of(JsonNode entry) {
        Objects.requireNonNull(entry, "entry");
        if (entry.isTextual()) {
            return new MappingEntry(List.of(entry.asText()), null, null, null);
        }
        return new MappingEntry(
                nativeFieldsOf(entry),
                compiled(entry.get(MappingKeys.WHEN)),
                compiled(entry.get(MappingKeys.EXPRESSION)),
                entry.hasNonNull(MappingKeys.ON_UNMAPPED)
                        ? UnmappedPolicy.of(entry.get(MappingKeys.ON_UNMAPPED), null)
                        : null);
    }

    /**
     * The entries declared for one canonical field, in the order they were
     * written — the order <em>is</em> the selection rule (MAP-19), so nothing
     * here may sort or deduplicate them.
     */
    static List<MappingEntry> listOf(JsonNode entries) {
        if (entries.isTextual()) {
            return List.of(of(entries));
        }
        List<MappingEntry> parsed = new ArrayList<>();
        entries.forEach(entry -> parsed.add(of(entry)));
        return List.copyOf(parsed);
    }

    /** The one native field a write addresses, or a read's first source. */
    public String nativeField() {
        return nativeFields.get(0);
    }

    /** Whether this entry applies to every record — the default of MAP-19. */
    public boolean unconditional() {
        return when == null;
    }

    /**
     * Whether this entry takes the value straight out of its native field
     * rather than computing it (MAP-18.6).
     */
    public boolean readsDirectly() {
        return expression == null;
    }

    private static List<String> nativeFieldsOf(JsonNode entry) {
        JsonNode plural = entry.get(MappingKeys.NATIVE_FIELDS);
        if (plural == null) {
            return List.of(entry.path(MappingKeys.NATIVE_FIELD).asText());
        }
        List<String> names = new ArrayList<>();
        plural.forEach(name -> names.add(name.asText()));
        return names;
    }

    private static MappingExpression compiled(JsonNode expression) {
        return expression == null || !expression.isTextual()
                ? null
                : MappingExpression.compile(expression.asText());
    }
}
