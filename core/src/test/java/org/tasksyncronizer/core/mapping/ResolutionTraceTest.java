package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ExternalEntity;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;

/**
 * How a value was resolved, and not only what it came out as (DRY-4).
 *
 * <p>A dry run has to name the row of the translation table and the entry of
 * the identity registry that produced a value, and it must name them
 * <em>through the same resolution the computation went through</em> — never by
 * reading the table out of the document. Where the tables live is a question a
 * separate capability is going to answer differently ({@code enum-dictionary}
 * moves them into an object of the pair of systems), and provenance that reads
 * the document directly breaks on that move without a sound.
 *
 * <p>Off by default: a transfer resolves the same values for every record of a
 * whole backfill and reads none of this.
 */
class ResolutionTraceTest {

    private static final SideMapping SIDE = side("""
            {
              "canonFields": {
                "status": {"kind": "enum"},
                "assignee": {"kind": "user"}
              },
              "enumMap": {"status": {"open": "OPEN", "shut": "CLOSED"}},
              "read": {
                "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}],
                "assignee": [{"nativeField": "owner",
                              "expression": "$resolveUser(owner, 'email')"}]
              },
              "write": {}
            }
            """);

    private static ExternalEntity record() {
        return new ExternalEntity("7", Instant.parse("2026-09-06T00:00:00Z"), false, json("""
                {"state": "open", "owner": "ivan@example.com"}
                """));
    }

    private static final UserIdentityResolver USERS =
            MappingTestUsers.recording("email", "ivan@example.com", "u-17");

    @Test
    void aTracingComputationNamesTheTableRowAndTheRegistryEntry() {
        CanonComputation canon = MappingComputer.tracing(CrossFlowValueSource.noSubscriptions())
                .canonOf(SIDE, record(), USERS, EnumDictionary.empty());

        assertThat(resolutionsOf(canon, "status"))
                .singleElement()
                .isEqualTo(new Resolution.EnumRow("status", "open", "OPEN", false));
        assertThat(resolutionsOf(canon, "assignee"))
                .singleElement()
                .isEqualTo(new Resolution.UserIdentity("email", "ivan@example.com", "u-17", false));
    }

    @Test
    void oneFieldsResolutionsDoNotLeakIntoTheNext() {
        CanonComputation canon = MappingComputer.tracing(CrossFlowValueSource.noSubscriptions())
                .canonOf(SIDE, record(), USERS, EnumDictionary.empty());

        assertThat(resolutionsOf(canon, "status")).hasSize(1);
        assertThat(resolutionsOf(canon, "assignee")).hasSize(1);
    }

    @Test
    void theTransferPathTracesNothing() {
        CanonComputation canon = new MappingComputer(CrossFlowValueSource.noSubscriptions())
                .canonOf(SIDE, record(), USERS, EnumDictionary.empty());

        assertThat(resolutionsOf(canon, "status"))
                .as("a backfill resolves the same values for every record of a whole selection and"
                        + " reads none of this")
                .isEmpty();
    }

    @Test
    void aValueNothingCouldResolveTracesNoRow() {
        JsonNode unknown = json("{\"state\": \"frozen\", \"owner\": \"ivan@example.com\"}");
        CanonComputation canon = MappingComputer.tracing(CrossFlowValueSource.noSubscriptions())
                .canonOf(SIDE, new ExternalEntity("7", Instant.parse("2026-09-06T00:00:00Z"),
                        false, unknown), USERS, EnumDictionary.empty());

        assertThat(resolutionsOf(canon, "status"))
                .as("nothing was resolved, so naming a row would be inventing one")
                .isEmpty();
    }

    @Test
    void whatAnApplicabilityConditionResolvedIsNoFieldsProvenance() {
        SideMapping conditional = side("""
                {
                  "canonFields": {"title": {"kind": "scalar"}},
                  "enumMap": {"kind": {"bug": "DEFECT"}},
                  "read": {
                    "title": [
                      {"when": "$mapEnum(kind) = 'EPIC'", "nativeField": "epicName"},
                      {"nativeField": "summary"}
                    ]
                  },
                  "write": {}
                }
                """);

        CanonComputation canon = MappingComputer.tracing(CrossFlowValueSource.noSubscriptions())
                .canonOf(conditional, new ExternalEntity("7", Instant.parse("2026-09-06T00:00:00Z"),
                        false, json("{\"kind\": \"bug\", \"summary\": \"Milestone\"}")), USERS, EnumDictionary.empty());

        assertThat(resolutionsOf(canon, "title"))
                .as("the table row decided which entry applies; it did not produce the field's value,"
                        + " and shown as its provenance it would send an analyst to the wrong line")
                .isEmpty();
    }

    private static List<Resolution> resolutionsOf(CanonComputation canon, String canonField) {
        return canon.computations().stream()
                .filter(computation -> computation.field().canonField().equals(canonField))
                .map(FieldComputation.Evaluated.class::cast)
                .map(FieldComputation.Evaluated::resolutions)
                .findFirst()
                .orElseThrow();
    }
}
