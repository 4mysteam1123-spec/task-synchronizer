package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.mapping.MappingTestSides.NO_REGISTRIES;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;
import static org.tasksyncronizer.core.mapping.MappingTestSides.reading;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;

/**
 * Which mapped fields take part in a write, and which never do (MAP-18.2,
 * MAP-10, D118).
 *
 * <p>Two exclusions that look alike and are not: a field with no entries in the
 * write section is written to no side ever, while a {@code kind:
 * crossFlowLookup} field is written from the first {@code update} onward and
 * only missing from {@code create} because its value does not exist before the
 * pair does. Kept apart here because collapsing them would either start writing
 * unwritable fields or stop delivering lookups.
 */
class FieldInclusionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final SideMapping SIDE = side("""
            {
              "canonFields": {
                "title": {"kind": "scalar"},
                "display_name": {"kind": "scalar"},
                "key": {"kind": "scalar"},
                "customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                  "sourceSelection": "customer", "sourcePath": "fields.tier",
                                  "joinBy": "links.customer", "onSourceMissing": {"policy": "defer"}}
              },
              "read": {
                "title": [{"nativeField": "summary", "expression": "fields.summary"}],
                "display_name": [{"nativeFields": ["first_name", "last_name"],
                                  "expression": "fields.first_name & ' ' & fields.last_name"}],
                "key": [{"nativeField": "issueKey", "expression": "fields.issueKey"}]
              },
              "write": {
                "title": [{"nativeField": "summary", "expression": "$"}],
                "customer_tier": [{"nativeField": "tier", "expression": "$"}]
              }
            }
            """);

    /** A canonical record carrying every field, so nothing drops out for want of a value. */
    private static final JsonNode CANON = json("""
            {"title": "t", "display_name": "d", "key": "OPS-1", "customer_tier": "gold"}
            """);

    @Test
    void createExcludesUnwritableAndLookupFields() {
        assertThat(SIDE.fieldsToCreate(CANON, NO_REGISTRIES))
                .as("a field with no write entries has no write channel at all (MAP-18.2); a lookup"
                        + " has no value yet because the pair it is recalculated against does not"
                        + " exist (D118)")
                .extracting(MappedField::canonField)
                .containsExactly("title");
    }

    @Test
    void updateExcludesUnwritableFieldsButCarriesTheLookup() {
        assertThat(SIDE.fieldsToWrite(CANON, NO_REGISTRIES))
                .as("the lookup's value reaches the target system through the first update after"
                        + " creation (D118), which is exactly the difference from a field the write"
                        + " section never names")
                .extracting(MappedField::canonField)
                .containsExactly("title", "customer_tier");
    }

    @Test
    void fieldsComeBackInTheOrderTheDocumentDeclaresThem() {
        assertThat(SIDE.declarations())
                .as("a patch's field order is something a connector is allowed to rely on when one"
                        + " of its API calls has to precede another, so the only defensible order is"
                        + " the document's — and a hash-ordered map would make it differ per JVM run,"
                        + " and so between nodes of one deployment")
                .extracting(CanonFieldDeclaration::canonField)
                .containsExactly("title", "display_name", "key", "customer_tier");
    }

    @Test
    void aFieldTheWriteSectionNeverNamesIsNeverWrittenHoweverManyCyclesRun() {
        assertThat(SIDE.writes("display_name"))
                .as("there is no cycle on which such a field acquires a write channel — the section"
                        + " it would have to be named in is the whole of the answer")
                .isFalse();
        assertThat(SIDE.fieldsToWrite(CANON, NO_REGISTRIES))
                .extracting(MappedField::canonField)
                .doesNotContain("display_name", "key");
    }

    @Test
    void aLookupBecomesWritableAsSoonAsItsSourceHasAValue() {
        ResolutionContext withSource = ResolutionContext.of(EnumMappings.empty(), UserIdentityResolver.empty(),
                (sourceFlow, sourceSelection, sourcePath, joinValue) ->
                        Optional.of(MAPPER.getNodeFactory().textNode("gold")));
        JsonNode record = json("""
                {"links": {"customer": "CUST-1"}}
                """);

        MappingOutcome outcome = FieldEvaluation.read(
                reading(SIDE, "customer_tier", record, withSource), record, withSource);

        assertThat(SIDE.fieldsToWrite(CANON, NO_REGISTRIES))
                .as("the writable set of an existing pair carries the lookup and still excludes the"
                        + " field the write section does not name — the end-to-end delivery through"
                        + " the first update needs the recalculation tick and the write path, which"
                        + " are other capabilities'")
                .extracting(MappedField::canonField)
                .contains("customer_tier")
                .doesNotContain("display_name");
        assertThat(((MappingOutcome.Resolved) outcome).value().asText()).isEqualTo("gold");
    }

    @Test
    void aFieldReadFromSeveralNativeFieldsAndWrittenToNoneIsStillRead() {
        JsonNode record = json("""
                {"fields": {"first_name": "John", "last_name": "Doe"}}
                """);

        assertThat(FieldEvaluation.read(
                reading(SIDE, "display_name", record, NO_REGISTRIES), record, NO_REGISTRIES))
                .as("MAP-8.2: the aggregating read enters the canon and is available to skip rules"
                        + " and to other fields' expressions; it simply has nowhere to be written")
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().asText()).isEqualTo("John Doe"));
    }
}
