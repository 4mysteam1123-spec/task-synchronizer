package org.tasksyncronizer.core.mapping;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ExternalEntity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;

/**
 * Every native value a resolve function was asked about, at the address it was
 * asked under — what a mapping coverage pass accumulates instead of a verdict
 * (COV-5).
 *
 * <p>Reported whether or not the registry had an answer, which is the whole
 * point: a pass that recorded only the failures would be accumulating a verdict
 * computed against the dictionary as it stood on that page, and the dictionary
 * a tick loads does not outlive that tick (ENM-9).
 */
class EncounteredValuesTest {

    private static final SideMapping SOURCE = side("""
            {
              "canonFields": {
                "status": {"kind": "enum", "onUnmapped": {"policy": "incident"}},
                "assignee": {"kind": "user", "onUnmapped": {"policy": "incident"}}
              },
              "enumMap": {},
              "read": {
                "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}],
                "assignee": [{"nativeField": "owner", "expression": "$resolveUser(owner, 'email')"}]
              },
              "write": {}
            }
            """);

    private static final EnumDictionary PAIR_DICTIONARY =
            canonField -> "status".equals(canonField)
                    ? EnumTranslation.of(java.util.Map.of("open", "OPEN"))
                    : EnumTranslation.empty();

    private static ExternalEntity record(String json) {
        return new ExternalEntity("7", Instant.parse("2026-09-15T00:00:00Z"), false, json(json));
    }

    private static final class Sink implements EncounteredValues {

        private final List<Encounter> seen = new ArrayList<>();

        @Override
        public void encountered(Encounter encounter) {
            seen.add(encounter);
        }
    }

    @Test
    void anEnumValueIsReportedAtItsCanonicalFieldWhateverTheDictionarySays() {
        Sink sink = new Sink();
        MappingComputer computer =
                MappingComputer.observing(CrossFlowValueSource.noSubscriptions(), sink);

        computer.canonOf(SOURCE, record("""
                {"state": "open", "owner": "ivan@example.com"}
                """), UserIdentityResolver.empty(), PAIR_DICTIONARY);

        assertThat(sink.seen)
                .as("the value the dictionary resolves is still an encountered value: the report"
                        + " resolves it again when it is read (COV-5)")
                .contains(new Encounter.EnumValue("status", "open", false));
    }

    @Test
    void anEnumValueNothingResolvesIsReportedJustTheSame() {
        Sink sink = new Sink();
        MappingComputer computer =
                MappingComputer.observing(CrossFlowValueSource.noSubscriptions(), sink);

        computer.canonOf(SOURCE, record("""
                {"state": "frozen", "owner": "ivan@example.com"}
                """), UserIdentityResolver.empty(), PAIR_DICTIONARY);

        assertThat(sink.seen).contains(new Encounter.EnumValue("status", "frozen", false));
    }

    @Test
    void aUserIdentifierIsReportedWithTheMatchItWasAskedUnder() {
        Sink sink = new Sink();
        MappingComputer computer =
                MappingComputer.observing(CrossFlowValueSource.noSubscriptions(), sink);

        computer.canonOf(SOURCE, record("""
                {"state": "open", "owner": "ivan@example.com"}
                """), UserIdentityResolver.empty(), PAIR_DICTIONARY);

        assertThat(sink.seen)
                .contains(new Encounter.UserIdentifier("assignee", "email", "ivan@example.com", false));
    }

    @Test
    void aWriteAsksTheSameTwoRegistriesTheOtherWayRound() {
        SideMapping target = side("""
                {
                  "canonFields": {
                    "status": {"kind": "enum", "onUnmapped": {"policy": "incident"}},
                    "assignee": {"kind": "user", "onUnmapped": {"policy": "incident"}}
                  },
                  "enumMap": {},
                  "read": {},
                  "write": {
                    "status": [{"nativeField": "System.State", "expression": "$mapEnum($)"}],
                    "assignee": [{"nativeField": "System.AssignedTo",
                                  "expression": "$resolveUser($, 'email')"}]
                  }
                }
                """);
        Sink sink = new Sink();
        MappingComputer computer =
                MappingComputer.observing(CrossFlowValueSource.noSubscriptions(), sink);

        computer.draftOf(target, "task",
                new CanonComputation(
                        java.util.Map.of("status", json("\"OPEN\""), "assignee", json("\"u-1\"")),
                        java.util.Map.of(), List.of()),
                UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(sink.seen).contains(
                new Encounter.EnumValue("status", "OPEN", true),
                new Encounter.UserIdentifier("assignee", "email", "u-1", true));
    }

    @Test
    void aComputationNobodyObservesReportsNothingAndCostsNothing() {
        MappingComputer plain = new MappingComputer(CrossFlowValueSource.noSubscriptions());

        CanonComputation canon = plain.canonOf(SOURCE, record("""
                {"state": "open", "owner": "ivan@example.com"}
                """), UserIdentityResolver.empty(), PAIR_DICTIONARY);

        assertThat(canon.values().get("status").asText())
                .as("the ordinary computation is unchanged by the sink existing")
                .isEqualTo("OPEN");
    }

    @Test
    void aLookupKeyIsReportedWhereTheSourceFlowIsNamed() {
        SideMapping withLookup = side("""
                {
                  "canonFields": {
                    "product": {
                      "kind": "crossFlowLookup",
                      "sourceFlow": "catalogue", "sourceSelection": "product",
                      "sourcePath": "fields.code", "joinBy": "productId"
                    }
                  },
                  "enumMap": {},
                  "read": {},
                  "write": {}
                }
                """);
        Sink sink = new Sink();
        MappingComputer computer =
                MappingComputer.observing(CrossFlowValueSource.noSubscriptions(), sink);

        computer.canonOf(withLookup, record("""
                {"productId": "P-1"}
                """), UserIdentityResolver.empty(), EnumDictionary.empty());

        assertThat(sink.seen).contains(new Encounter.LookupKey(
                "catalogue", "product", "fields.code", "\"P-1\""));
    }

    @Test
    void anAbsentValueIsAskedOfNoRegistryAndReportedByNobody() {
        Sink sink = new Sink();
        MappingComputer computer =
                MappingComputer.observing(CrossFlowValueSource.noSubscriptions(), sink);

        computer.canonOf(SOURCE, record("{}"), UserIdentityResolver.empty(), PAIR_DICTIONARY);

        assertThat(sink.seen)
                .as("a field the record does not carry resolves nothing; its absence is the"
                        + " pass's own counter (COV-7), not an encountered value")
                .isEmpty();
    }
}
