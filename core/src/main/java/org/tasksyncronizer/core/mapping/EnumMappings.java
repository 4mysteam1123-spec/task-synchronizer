package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Where one side's {@code enum} fields resolve: the correspondences the flow's
 * document declares inline, and the connector pair's dictionary behind them
 * (D45 as rewritten, D136).
 *
 * <p><b>Addressed by canonical field code.</b> Named tables are gone — a name
 * that had to be invented, kept in step with the field it served, and repeated
 * in every expression that used it. The field code is the one name in the chain
 * that both sides already have to agree on (MAP-20), which is exactly what
 * makes it usable as an address.
 *
 * <p><b>Two places, never merged.</b> A canonical field's correspondences are
 * declared inline or in the pair's dictionary, and declaring both is a
 * configuration fault refused from both directions (MAP-3.9). The inline
 * section is therefore consulted first — not as a precedence rule, but because
 * a document is the place the save path has already checked, so a collision
 * that only a hand-written {@code INSERT} could have produced resolves the way
 * the validated declaration says.
 */
public final class EnumMappings {

    private static final EnumMappings EMPTY = new EnumMappings(Map.of(), EnumDictionary.empty());

    private final Map<String, EnumTranslation> inline;
    private final EnumDictionary dictionary;

    private EnumMappings(Map<String, EnumTranslation> inline, EnumDictionary dictionary) {
        this.inline = inline;
        this.dictionary = dictionary;
    }

    /** A side that declares nothing inline and reaches no dictionary. */
    public static EnumMappings empty() {
        return EMPTY;
    }

    /** @param byCanonField correspondences per canonical field code, native value → canonical */
    public static EnumMappings inline(Map<String, Map<String, String>> byCanonField) {
        Objects.requireNonNull(byCanonField, "byCanonField");
        Map<String, EnumTranslation> parsed = new LinkedHashMap<>();
        byCanonField.forEach((canonField, entries) ->
                parsed.put(canonField, EnumTranslation.of(entries)));
        return new EnumMappings(Map.copyOf(parsed), EnumDictionary.empty());
    }

    /** Reads the {@code enumMap} subtree of one side's mappings section. */
    static EnumMappings of(JsonNode enumMap) {
        Map<String, Map<String, String>> byCanonField = new LinkedHashMap<>();
        enumMap.properties().forEach(field -> {
            Map<String, String> entries = new LinkedHashMap<>();
            field.getValue().properties().forEach(entry ->
                    entries.put(entry.getKey(), entry.getValue().asText()));
            byCanonField.put(field.getKey(), entries);
        });
        return inline(byCanonField);
    }

    /**
     * The same inline declarations with this side's half of the pair dictionary
     * behind them.
     *
     * <p>A new instance per pass rather than a field the side keeps: the
     * dictionary is loaded lazily and must not outlive the tick that loaded it,
     * which is what makes a value added between two ticks visible to the second
     * one (ENM-9).
     */
    public EnumMappings behind(EnumDictionary pairDictionary) {
        Objects.requireNonNull(pairDictionary, "pairDictionary");
        return new EnumMappings(inline, pairDictionary);
    }

    /**
     * Whether a correspondence is recorded for {@code value} in this direction
     * — the question asked <em>about</em> a value rather than of one (COV-5).
     *
     * <p>Answered here rather than by catching what {@link #translate} raises:
     * the exception is a decision point of an evaluation, and a reader asking
     * "is this covered" is evaluating nothing. Both consult the same two
     * places, in the same order, which is what keeps the report's verdict and
     * the transfer's the same verdict.
     */
    public boolean covers(String canonField, String value, boolean reversed) {
        Objects.requireNonNull(canonField, "canonField");
        Objects.requireNonNull(value, "value");
        EnumTranslation translation = inline.get(canonField);
        if (translation == null) {
            translation = dictionary.translationOf(canonField);
        }
        return translation.resolve(value, reversed) != null;
    }

    /**
     * @throws UnresolvedValueException if nothing is recorded for this value —
     * never a silent default (D70)
     */
    String translate(String canonField, String value, boolean reversed) {
        EnumTranslation translation = inline.get(canonField);
        if (translation == null) {
            translation = dictionary.translationOf(canonField);
        }
        String resolved = translation.resolve(value, reversed);
        if (resolved != null) {
            return resolved;
        }
        throw new UnresolvedValueException(UnresolvedValueException.Cause.VALUE_NOT_MAPPED,
                translation.isEmpty()
                        ? "no correspondence is recorded for canonical field '" + canonField
                                + "', neither inline on this side nor in this pair of systems'"
                                + " dictionary (D45, D136)"
                        : "canonical field '" + canonField + "' has no correspondence for '" + value
                                + "'" + (reversed ? " in the direction used on write" : ""));
    }
}
