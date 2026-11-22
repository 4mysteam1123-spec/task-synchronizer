package org.tasksyncronizer.core.mapping;

import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;

/**
 * The two parts of a flow's configuration document this capability owns
 * ({@code mappings} and {@code skipRules}), registered with flow-config's
 * section registry (F3, D100, D106).
 *
 * <p>Both attach at the selection level: a mapping is written for the records
 * one selection covers, and a skip rule reads fields of the record it decides
 * about.
 *
 * <p>The mapping section is a factory rather than a constant: its rules include
 * one about the connector pair's enum dictionary, which is another capability's
 * store (MAP-3.9). The skip-rule section has no such dependency and stays a
 * constant.
 *
 * <p>Nothing here defines the enclosing document. The envelope — the two sides
 * and the selections — is flow-config's, and a mapping addresses a side by
 * the same {@code A}/{@code B} labels the pair table uses (D79), so no second
 * naming of the sides exists to disagree with it.
 */
public final class MappingSections {

    /** The key this capability reserves for per-side field mappings. */
    public static final String MAPPINGS_KEY = "mappings";

    /** The key this capability reserves for conditional record-skipping. */
    public static final String SKIP_RULES_KEY = "skipRules";

    /**
     * The two directional sections of one side's mapping, re-exported for a
     * reader outside this package that has to address a place in the document —
     * a dry run pointing an analyst at the entry that fired (DRY-4).
     *
     * <p>Re-exported rather than restated: a second spelling of {@code "read"}
     * elsewhere in the tree is a name that goes stale the moment this one is
     * renamed, and it goes stale by pointing somewhere plausible.
     */
    public static final String READ_SECTION = MappingKeys.READ;

    public static final String WRITE_SECTION = MappingKeys.WRITE;

    /**
     * Per-side field mappings and the side's short inline enum correspondences
     * (D100, D45).
     *
     * <p>Built rather than declared as a constant, because one of its rules
     * reaches outside the document: correspondences live inline <em>or</em> in
     * the connector pair's dictionary, never both, and only the dictionary can
     * say which canonical fields it already carries (MAP-3.9).
     *
     * @param dictionaryFields what the pair's dictionary already records; pass
     *                         {@link EnumDictionaryFields#none()} for a
     *                         deployment that wires no dictionary — the answer
     *                         is then "nothing", which is the truth and not a
     *                         weakening
     */
    public static SectionDescriptor mappings(EnumDictionaryFields dictionaryFields) {
        return SectionDescriptor.of(
                MAPPINGS_KEY,
                SectionLevel.SELECTION,
                schema("mappings-schema.json"),
                new MappingSectionCheck(dictionaryFields)::check);
    }

    /** Conditional record-skipping, per direction (F4, D106). */
    public static final SectionDescriptor SKIP_RULES = SectionDescriptor.of(
            SKIP_RULES_KEY,
            SectionLevel.SELECTION,
            schema("skip-rules-schema.json"),
            MappingSectionCheck::checkSkipRules);

    private MappingSections() {
    }

    private static String schema(String resourceName) {
        return JsonSchemas.readResource("/mapping/" + resourceName);
    }
}
