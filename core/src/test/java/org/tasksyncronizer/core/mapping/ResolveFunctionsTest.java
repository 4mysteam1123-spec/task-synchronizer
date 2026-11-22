package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The three resolve functions the core registers into every flow's JSONata
 * context (D100): {@code $mapEnum()}, {@code $resolveUser()}, {@code $lookup()}.
 *
 * <p>Registered once here rather than expressed per flow so that two flows
 * translating the same kind of value cannot drift apart, and so that a fix to
 * resolution reaches every flow without a configuration edit. What a flow
 * declares is data — correspondences, a match type, a source — never the
 * resolution itself.
 *
 * <p>{@code $mapEnum()} is the one of the three that names nothing at all: its
 * address is the canonical field being evaluated and its direction is the
 * section the expression sits in, both supplied by the caller through
 * {@link ResolutionContext} rather than written into the call (MAP-3). The
 * tests below therefore say which field is being evaluated before evaluating
 * anything, exactly as {@code FieldEvaluation} does.
 */
class ResolveFunctionsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final EnumMappings OWN_VALUES = EnumMappings.inline(Map.of(
            "status", Map.of("10", "backlog", "20", "in_progress", "40", "done")));

    @Test
    void mapEnumResolvesANativeValueThroughTheFieldBeingEvaluated() {
        JsonNode value = evaluate("$mapEnum(fields.status_code)",
                """
                {"fields": {"status_code": "20"}}
                """,
                reading("status", OWN_VALUES));

        assertThat(value.asText())
                .as("the canon keeps its own vocabulary; the correspondences are what make the two"
                        + " meet (6.2), and which ones is the field's own code (MAP-3)")
                .isEqualTo("in_progress");
    }

    @Test
    void mapEnumReadsTheSameCorrespondencesBackwardsOnWrite() {
        JsonNode value = evaluate("$mapEnum($)", "\"done\"", writing("status", OWN_VALUES));

        assertThat(value.asText())
                .as("one set of correspondences serves both directions, which is why it must be"
                        + " reversible (D44) — and which direction is the section the expression"
                        + " sits in, not an argument the author repeats")
                .isEqualTo("40");
    }

    @Test
    void twoSidesResolveOneFieldCodeThroughTheirOwnCorrespondences() {
        EnumMappings externo = EnumMappings.inline(Map.of(
                "status", Map.of("backlog", "backlog", "doing", "in_progress", "done", "done")));

        JsonNode own = evaluate("$mapEnum(fields.status_code)",
                """
                {"fields": {"status_code": "20"}}
                """, reading("status", OWN_VALUES));
        JsonNode other = evaluate("$mapEnum(fields.status)",
                """
                {"fields": {"status": "doing"}}
                """, reading("status", externo));

        assertThat(own.asText()).isEqualTo("in_progress");
        assertThat(other.asText())
                .as("both sides address one canonical field code, as MAP-20 requires them to, and"
                        + " each resolves it through what its own side declares (MAP-3)")
                .isEqualTo("in_progress");
    }

    @Test
    void mapEnumRaisesAnUnmappedValueRatherThanReturningNothing() {
        assertThatThrownBy(() -> evaluate("$mapEnum(fields.status)",
                """
                {"fields": {"status": "blocked"}}
                """, reading("status", OWN_VALUES)))
                .as("a value nothing corresponds to is the analyst's to map (D70); defaulting it"
                        + " silently would write a wrong status into the other system")
                .isInstanceOf(UnresolvedValueException.class)
                .satisfies(thrown -> assertThat(((UnresolvedValueException) thrown).cause())
                        .isEqualTo(UnresolvedValueException.Cause.VALUE_NOT_MAPPED));
    }

    @Test
    void mapEnumRaisesWhenNothingIsRecordedForTheFieldAtAll() {
        assertThatThrownBy(() -> evaluate("$mapEnum(fields.status)",
                """
                {"fields": {"status": "20"}}
                """, reading("priority", OWN_VALUES)))
                .as("neither this side's document nor the pair's dictionary carries anything under"
                        + " 'priority', and an empty answer is still an unmapped value (D70)")
                .isInstanceOf(UnresolvedValueException.class);
    }

    @Test
    void mapEnumOutsideAnyFieldSaysSoRatherThanResolvingTheLastOne() {
        ResolutionContext addressless = context(OWN_VALUES);

        assertThatThrownBy(() -> evaluate("$mapEnum(fields.status_code)",
                """
                {"fields": {"status_code": "20"}}
                """, addressless))
                .as("a skip rule belongs to no canonical field, so there is nothing to resolve"
                        + " against; resolving through whichever field came last would map one"
                        + " field's value through another's correspondences and report nothing")
                .isInstanceOf(MappingExpressionException.class);
    }

    @Test
    void theDictionarySitsBehindWhateverTheDocumentDeclaresInline() {
        EnumMappings withDictionary = EnumMappings.inline(Map.of())
                .behind(canonField -> "priority".equals(canonField)
                        ? EnumTranslation.of(Map.of("1", "high"))
                        : EnumTranslation.empty());

        assertThat(evaluate("$mapEnum(fields.p)", """
                {"fields": {"p": "1"}}
                """, reading("priority", withDictionary)).asText())
                .as("a field declaring nothing inline addresses the pair's dictionary under the same"
                        + " code (D136)")
                .isEqualTo("high");
    }

    @Test
    void theSameCorrespondencesResolveTheSameWhereverTheyAreDeclared() {
        Map<String, String> values = Map.of("10", "backlog", "20", "in_progress");
        EnumMappings declaredInline = EnumMappings.inline(Map.of("status", values));
        EnumMappings inTheDictionary = EnumMappings.inline(Map.of())
                .behind(canonField -> "status".equals(canonField)
                        ? EnumTranslation.of(values)
                        : EnumTranslation.empty());

        for (boolean reversed : new boolean[] {false, true}) {
            String input = reversed ? "\"in_progress\"" : "{\"v\": \"20\"}";
            String expression = reversed ? "$mapEnum($)" : "$mapEnum(v)";
            ResolutionContext inline = context(declaredInline);
            ResolutionContext dictionary = context(inTheDictionary);
            inline.evaluating("status", reversed);
            dictionary.evaluating("status", reversed);

            assertThat(evaluate(expression, input, inline).asText())
                    .as("the two places differ in where an operator edits them and in what editing"
                            + " costs, never in what they resolve to")
                    .isEqualTo(evaluate(expression, input, dictionary).asText());
        }
    }

    @Test
    void resolveUserGoesThroughTheRegistryRatherThanTheExpression() {
        ResolutionContext withUsers = ResolutionContext.of(
                EnumMappings.empty(),
                MappingTestUsers.recording("email", "john.doe@example.com", "user-7"),
                CrossFlowValueSource.noSubscriptions());

        JsonNode value = evaluate("$resolveUser(fields.assigneeEmail, 'email')",
                """
                {"fields": {"assigneeEmail": "john.doe@example.com"}}
                """, withUsers);

        assertThat(value.asText()).isEqualTo("user-7");
    }

    @Test
    void anEmptyUserRegistryLeavesEveryIdentifierUnmapped() {
        assertThatThrownBy(() -> evaluate("$resolveUser(fields.assigneeEmail, 'email')",
                """
                {"fields": {"assigneeEmail": "ex-contractor@example.com"}}
                """, context(EnumMappings.empty())))
                .as("with nothing recorded, every user is unmapped and the field's policy is exactly"
                        + " what should fire (D26) — a specified behavior, not a placeholder")
                .isInstanceOf(UnresolvedValueException.class)
                .satisfies(thrown -> assertThat(((UnresolvedValueException) thrown).cause())
                        .isEqualTo(UnresolvedValueException.Cause.USER_NOT_MAPPED));
    }

    @Test
    void withNoSubscriptionLookupReportsTheSourceIsNotReady() {
        assertThatThrownBy(() -> evaluate("$lookup('crm_sync', 'customer', 'fields.tier', links.customer)",
                """
                {"links": {"customer": "CUST-1"}}
                """, context(EnumMappings.empty())))
                .as("no subscription means the source flow has not produced this value yet, which is"
                        + " a deferral (D93), not an error and not a null")
                .isInstanceOf(UnresolvedValueException.class)
                .satisfies(thrown -> assertThat(((UnresolvedValueException) thrown).cause())
                        .isEqualTo(UnresolvedValueException.Cause.SOURCE_NOT_READY));
    }

    @Test
    void lookupReturnsTheSourceFlowsValueWhenOneIsAvailable() {
        CrossFlowValueSource source = (sourceFlow, sourceSelection, sourcePath, joinValue) ->
                java.util.Optional.of(MAPPER.getNodeFactory().textNode("gold"));
        ResolutionContext withSource = ResolutionContext.of(
                EnumMappings.empty(), UserIdentityResolver.empty(), source);

        JsonNode value = evaluate("$lookup('crm_sync', 'customer', 'fields.tier', links.customer)",
                """
                {"links": {"customer": "CUST-1"}}
                """, withSource);

        assertThat(value.asText()).isEqualTo("gold");
    }

    @Test
    void resolveUserReadsTheRegistryBackwardsOnWrite() {
        ResolutionContext withUsers = ResolutionContext.of(
                EnumMappings.empty(),
                MappingTestUsers.recording("email", "john.doe@example.com", "user-7"),
                CrossFlowValueSource.noSubscriptions());
        withUsers.evaluating("assignee", true);

        JsonNode value = evaluate("$resolveUser($, 'email')", "\"user-7\"", withUsers);

        assertThat(value.asText())
                .as("the write channel starts from the canonical identity (D105), so one registry"
                        + " serves both directions exactly as one table does (D44) — and which"
                        + " direction it is comes from the section, not from a flag the author"
                        + " restates (MAP-4.4)")
                .isEqualTo("john.doe@example.com");
    }

    @Test
    void resolveUserReadsTheRegistryForwardsOnRead() {
        ResolutionContext withUsers = ResolutionContext.of(
                EnumMappings.empty(),
                MappingTestUsers.recording("email", "john.doe@example.com", "user-7"),
                CrossFlowValueSource.noSubscriptions());
        withUsers.evaluating("assignee", false);

        JsonNode value = evaluate(
                "$resolveUser(assigneeEmail, 'email')",
                """
                {"assigneeEmail": "john.doe@example.com"}
                """, withUsers);

        assertThat(value.asText())
                .as("the same expression text in the read section resolves the other way, and"
                        + " nothing in it says so — the section does")
                .isEqualTo("user-7");
    }

    @Test
    void resolveUserInASkipRuleResolvesTowardsTheCanon() {
        ResolutionContext withUsers = ResolutionContext.of(
                EnumMappings.empty(),
                MappingTestUsers.recording("email", "john.doe@example.com", "user-7"),
                CrossFlowValueSource.noSubscriptions());
        withUsers.evaluating("assignee", true);
        withUsers.evaluatingNothingAddressable();

        JsonNode value = evaluate(
                "$resolveUser(assigneeEmail, 'email')",
                """
                {"assigneeEmail": "john.doe@example.com"}
                """, withUsers);

        assertThat(value.asText())
                .as("a rule decides about the record as the external system holds it (D106), which"
                        + " is the direction a read travels — not whatever a field evaluated just"
                        + " before it left in the slot")
                .isEqualTo("user-7");
    }

    @Test
    void lookupWithNothingToJoinOnAnswersTheSameWayTheFieldKindDoes() {
        JsonNode value = evaluate("$lookup('crm_sync', 'customer', 'fields.tier', links.customer)",
                """
                {"links": {}}
                """, context(EnumMappings.empty()));

        assertThat(value.isMissingNode())
                .as("an entity that references nothing has no dependency to wait for, whichever way"
                        + " the analyst spelled the lookup — a kind: crossFlowLookup field with the"
                        + " same absent join is Absent, not Deferred (D93)")
                .isTrue();
    }

    @Test
    void mapEnumPassesAClearedValueThroughRatherThanCallingItUnmapped() {
        JsonNode value = evaluate("$mapEnum(fields.status_code)",
                """
                {"fields": {"status_code": null}}
                """, reading("status", OWN_VALUES));

        assertThat(value.isNull())
                .as("a cleared field is a value to propagate (D10); no correspondence could ever"
                        + " cover it, so reporting it unmapped would raise an incident nobody can"
                        + " resolve")
                .isTrue();
    }

    @Test
    void anExpressionDistinguishesAClearedFieldFromAVanishedOne() {
        assertThat(evaluate("fields.summary", """
                {"fields": {"summary": null}}
                """, context(EnumMappings.empty())).isNull()).isTrue();
        assertThat(evaluate("fields.summary", """
                {"fields": {}}
                """, context(EnumMappings.empty())).isMissingNode())
                .as("the distinction the whole vanished-field rule rests on (D10)")
                .isTrue();
    }

    @Test
    void aNullInsideAProducedObjectIsAnOrdinaryJsonNull() {
        JsonNode value = evaluate("{'name': fields.name, 'email': fields.email}",
                """
                {"fields": {"name": "Ada", "email": null}}
                """, context(EnumMappings.empty()));

        assertThat(value.get("name").asText()).isEqualTo("Ada");
        assertThat(value.get("email").isNull())
                .as("the library's own null marker never reaches the canon as a marker")
                .isTrue();
    }

    private static ResolutionContext context(EnumMappings enums) {
        return ResolutionContext.of(enums, UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions());
    }

    /** A context positioned as a read entry of {@code canonField} would leave it. */
    private static ResolutionContext reading(String canonField, EnumMappings enums) {
        ResolutionContext context = context(enums);
        context.evaluating(canonField, false);
        return context;
    }

    /** The same for a write entry, where the correspondences are read backwards. */
    private static ResolutionContext writing(String canonField, EnumMappings enums) {
        ResolutionContext context = context(enums);
        context.evaluating(canonField, true);
        return context;
    }

    private static JsonNode evaluate(String expression, String input, ResolutionContext context) {
        try {
            return MappingExpression.compile(expression).evaluate(MAPPER.readTree(input), context);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException(input, e);
        }
    }
}
