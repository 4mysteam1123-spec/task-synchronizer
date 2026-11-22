package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.OneWayFlows;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The shape of a flow's mapping configuration, judged by the one save path
 * (D11, F3): what an analyst may declare per canonical field and per direction,
 * and what is refused before the flow ever runs.
 *
 * <p>Every case here goes through {@link FlowConfigValidator} rather than
 * calling this capability's schema directly — a rule that only holds when
 * mapping-config validates its own section is a rule an operator saving a
 * document does not get.
 */
class MappingSectionsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(MappingSections.mappings(EnumDictionaryFields.none()), MappingSections.SKIP_RULES),
            DeployedConnectors.named(Set.of("own-system", "jira")));

    @Test
    void aMappingOfEveryKindIsAccepted() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {
                    "mappings": {
                      "A": {
                        "enumMap": {"status": {"10": "backlog", "40": "done"}},
                        "canonFields": {
                          "title": {"kind": "scalar"},
                          "display_name": {"kind": "scalar"},
                          "status": {"kind": "enum",
                                     "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}},
                          "assignee": {"kind": "user",
                                       "onUnmapped": {"policy": "defaultValue", "value": "unassigned"}},
                          "parent": {"kind": "link", "cardinality": "one"},
                          "related_tasks": {"kind": "link", "cardinality": "many",
                                            "mergeStrategy": "elementwise"},
                          "attachments": {"kind": "attachmentRef"},
                          "customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                            "sourceSelection": "customer", "sourcePath": "fields.tier",
                                            "joinBy": "links.customer", "recalcInterval": "PT15M",
                                            "onSourceMissing": {"policy": "defer"}}
                        },
                        "read": {
                          "title": "title",
                          "display_name": [{"nativeFields": ["first_name", "last_name"],
                                            "expression": "first_name & ' ' & last_name"}],
                          "status": [{"nativeField": "status_code",
                                      "expression": "$mapEnum(status_code)"}],
                          "assignee": [{"nativeField": "assigneeLogin",
                                        "expression": "$resolveUser(assigneeLogin, 'login')"}],
                          "parent": [{"nativeField": "parentId", "expression": "parentId"}],
                          "related_tasks": [{"nativeField": "related", "expression": "related[].id"}],
                          "attachments": [{"nativeField": "attachments",
                                           "expression": "attachments[].{'externalId': id}"}]
                        },
                        "write": {
                          "title": "title",
                          "status": [{"nativeField": "status_code",
                                      "expression": "$mapEnum($)"}],
                          "assignee": [{"nativeField": "assigneeLogin",
                                        "expression": "$resolveUser($, 'login')"}],
                          "parent": [{"nativeField": "parentId"}],
                          "related_tasks": [{"nativeField": "related"}],
                          "customer_tier": [{"nativeField": "tier", "expression": "$"}]
                        }
                      },
                      "B": {
                        "canonFields": {
                          "title": {"kind": "scalar"},
                          "display_name": {"kind": "scalar"},
                          "status": {"kind": "scalar"},
                          "assignee": {"kind": "scalar"},
                          "parent": {"kind": "link", "cardinality": "one"},
                          "related_tasks": {"kind": "link", "cardinality": "many"},
                          "attachments": {"kind": "attachmentRef"},
                          "customer_tier": {"kind": "scalar"}
                        },
                        "read": {
                          "title": "summary", "display_name": "author", "status": "state",
                          "assignee": "assignee", "customer_tier": "tier",
                          "parent": [{"nativeField": "parentKey", "expression": "parentKey"}],
                          "related_tasks": [{"nativeField": "issuelinks",
                                             "expression": "issuelinks[].key"}],
                          "attachments": [{"nativeField": "attachment",
                                           "expression": "attachment[].{'externalId': id}"}]
                        },
                        "write": {"title": "summary"}
                      }
                    },
                    "skipRules": [{"condition": "status = 'draft'", "appliesTo": "toExternal"}]
                  }}
                }
                """));

        assertThat(violations)
                .as("every kind of D100, the directional sections of MAP-18 and a directional skip"
                        + " rule of D106 are all expressible as configuration alone (F3)")
                .isEmpty();
    }

    @Test
    void anUnrecognizedKindIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"title": {"kind": "freeform"}},
                "read": {"title": "title"}
                """));

        assertThat(violations)
                .as("the kind vocabulary is closed, so resolution logic for each kind lives exactly"
                        + " once in the core (D100)")
                .isNotEmpty()
                .allSatisfy(violation -> assertThat(violation.source()).isEqualTo("mappings"));
    }

    @Test
    void theDirectionKeyIsGoneAndADocumentStillDeclaringItIsRejectedByName() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"display_name": {"kind": "scalar", "direction": "readOnly"}},
                "read": {"display_name": "first_name"}
                """));

        assertThat(violations)
                .as("MAP-18.2: a field without a write channel is one with no entries in the write"
                        + " section; the flag is gone from the contract, so a document still carrying"
                        + " it is refused rather than accepted with the author believing it applies")
                .isNotEmpty()
                .allSatisfy(violation -> assertThat(violation.source()).isEqualTo("mappings"));
    }

    @Test
    void aFieldWithNoWriteEntriesIsAccepted() {
        assertThat(validator.validate(side("""
                "canonFields": {"display_name": {"kind": "scalar"}},
                "read": {"display_name": [{"nativeFields": ["first_name", "last_name"],
                                           "expression": "first_name & ' ' & last_name"}]}
                """)))
                .as("MAP-18.2/MAP-8.2: the aggregating read is the whole declaration, and no"
                        + " read-only flag has to be spelled anywhere")
                .isEmpty();
    }

    @Test
    void aCrossFlowLookupWithReadEntriesIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                 "sourceSelection": "customer", "sourcePath": "fields.tier",
                                 "joinBy": "links.customer", "onSourceMissing": {"policy": "defer"}}},
                "read": {"customer_tier": "tier"},
                "write": {"customer_tier": [{"nativeField": "tier", "expression": "$"}]}
                """));

        assertThat(violations)
                .as("MAP-18.3/MAP-7.1: its canonical value comes from the source flow's snapshot, so"
                        + " a read entry against this flow's own side would silently compete with it")
                .isNotEmpty();
        assertThat(validator.validate(side("""
                "canonFields": {"customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                 "sourceSelection": "customer", "sourcePath": "fields.tier",
                                 "joinBy": "links.customer", "onSourceMissing": {"policy": "defer"}}},
                "write": {"customer_tier": [{"nativeField": "tier", "expression": "$"}]}
                """)))
                .as("the absence of read entries is the whole declaration of this kind")
                .isEmpty();
    }

    @Test
    void nothingInTheConfigurationCanExpressAWriteBackToTheSourceFlow() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                 "sourceSelection": "customer", "sourcePath": "fields.tier",
                                 "joinBy": "links.customer", "onSourceMissing": {"policy": "defer"},
                                 "sourceWrite": "fields.tier"}},
                "write": {"customer_tier": [{"nativeField": "tier", "expression": "$"}]}
                """));

        assertThat(violations)
                .as("a lookup is one-directional by construction (D94): there is no property naming"
                        + " an operation on the source flow, and an attempt to invent one is rejected"
                        + " as an unknown key rather than ignored")
                .isNotEmpty()
                .allSatisfy(violation -> assertThat(violation.source()).isEqualTo("mappings"));
    }

    @Test
    void anEnumFieldWithoutAnUnmappedPolicyIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"status": {"kind": "enum"}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code)"}]}
                """));

        assertThat(violations)
                .as("the field's address is its own canonical field code, so there is no table"
                        + " reference left to require — but a value nothing corresponds to still"
                        + " needs a declared answer (D26, D100)")
                .isNotEmpty();
    }

    @Test
    void aLinkFieldWithoutCardinalityIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"parent": {"kind": "link"}},
                "read": {"parent": [{"nativeField": "parentId", "expression": "parentId"}]}
                """));

        assertThat(violations)
                .as("cardinality decides whether the field is one value or a set, which decides how"
                        + " it merges (D107) — it is not defaultable")
                .isNotEmpty();
        assertThat(validator.validate(side("""
                "canonFields": {"parent": {"kind": "link", "cardinality": "one"}},
                "read": {"parent": [{"nativeField": "parentId", "expression": "parentId"}]}
                """)))
                .as("declaring the cardinality is all the field was missing")
                .isEmpty();
    }

    @Test
    void aFieldDeclaringATargetEntityTypeIsRejectedByThatKeysName() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"parent": {"kind": "link", "cardinality": "one",
                                           "targetEntityType": "task"}},
                "read": {"parent": [{"nativeField": "parentId", "expression": "parentId"}]}
                """));

        assertThat(violations)
                .as("MAP-5.4: the key is gone from the contract, and the section is closed, so a"
                        + " document still declaring it is refused rather than accepted with the"
                        + " author believing the target type is taken into account")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.message()).contains("targetEntityType"));
    }

    @Test
    void aSingleLinkDeclaringAMergeStrategyIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"parent": {"kind": "link", "cardinality": "one",
                                           "mergeStrategy": "strict"}},
                "read": {"parent": [{"nativeField": "parentId", "expression": "parentId"}]}
                """));

        assertThat(violations)
                .as("MAP-5.5: a single link is compared as one value anyway, so a strategy there"
                        + " means nothing, and accepted silently it reads as a promise the platform"
                        + " does not keep")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.path()).contains("parent"));
    }

    @Test
    void theRetiredUnionMergeIsRejectedAsAnUnknownValue() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"related": {"kind": "link", "cardinality": "many",
                                            "mergeStrategy": "unionMerge"}},
                "read": {"related": [{"nativeField": "related", "expression": "related"}]}
                """));

        assertThat(violations)
                .as("MAP-5.6: the merge takes removals into account and is no union of additions"
                        + " (D107), so the old name is gone rather than kept as a synonym")
                .isNotEmpty();
        assertThat(validator.validate(side("""
                "canonFields": {"related": {"kind": "link", "cardinality": "many",
                                            "mergeStrategy": "elementwise"}},
                "read": {"related": [{"nativeField": "related", "expression": "related"}]}
                """)))
                .as("the value that replaced it is accepted")
                .isEmpty();
    }

    // ------------------------------------------------------------- MAP-18.4/5

    @Test
    void aDeclarationNamedByNoEntryOfEitherSectionIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"title": {"kind": "scalar"}, "orphan": {"kind": "scalar"}},
                "read": {"title": "title"}
                """));

        assertThat(violations)
                .as("MAP-18.4: a declaration that neither reads nor writes is dead, and most often a"
                        + " typo in the canonical field name that silent acceptance would hide")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.message()).contains("orphan"));
    }

    @Test
    void aCrossFlowLookupNeedsNoEntryToBeAlive() {
        assertThat(validator.validate(side("""
                "canonFields": {"customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                 "sourceSelection": "customer", "sourcePath": "fields.tier",
                                 "joinBy": "links.customer", "onSourceMissing": {"policy": "defer"}}}
                """)))
                .as("MAP-18.4 rejects a declaration that reads nothing and writes nothing; a lookup"
                        + " reads — from the source flow's snapshot, through the join its own"
                        + " declaration carries (D94) — and its value enters the canon and travels"
                        + " to the other side even when this side materializes none of it")
                .isEmpty();
    }

    @Test
    void anEntryNamingAnUndeclaredCanonicalFieldIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"title": {"kind": "scalar"}},
                "read": {"title": "title", "subtitle": "sub"}
                """));

        assertThat(violations)
                .as("MAP-18.5: an entry with no declaration knows neither the field's kind nor its"
                        + " resolve settings")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.message()).contains("subtitle"));
    }

    // --------------------------------------------------------- MAP-18.6/18.7

    @Test
    void aScalarFieldMayBeMappedByTheStringShortcut() {
        assertThat(validator.validate(side("""
                "canonFields": {"title": {"kind": "scalar"}},
                "read": {"title": "System.Title"},
                "write": {"title": "System.Title"}
                """)))
                .as("MAP-18.6: a native field name, taken as a name and not as an expression — the"
                        + " dot in it is part of the name, which is why it is never compiled")
                .isEmpty();
    }

    @Test
    void theShortcutIsRefusedForAFieldThatMustResolve() {
        assertThat(validator.validate(side("""
                "enumMap": {"status": {"10": "backlog"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": "status_code"}
                """)))
                .as("MAP-18.7: direct access to the native field would put an unresolved native"
                        + " value into the canon, which is what $mapEnum() exists to prevent (D100)")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.message()).contains("status"));
    }

    @Test
    void anEntryWithoutAnExpressionIsRefusedForAFieldThatMustResolve() {
        assertThat(validator.validate(side("""
                "canonFields": {"assignee": {"kind": "user",
                                 "onUnmapped": {"policy": "defaultValue", "value": "none"}}},
                "read": {"assignee": [{"nativeField": "assigneeLogin"}]}
                """)))
                .as("the string shortcut and an entry with no expression are the same thing —"
                        + " direct access — so the same restriction has to reach both")
                .isNotEmpty();
    }

    @Test
    void aReadEntryOverSeveralNativeFieldsNeedsAnExpression() {
        assertThat(validator.validate(side("""
                "canonFields": {"display_name": {"kind": "scalar"}},
                "read": {"display_name": [{"nativeFields": ["first_name", "last_name"]}]}
                """)))
                .as("there is no direct access to several fields at once — what would it return")
                .isNotEmpty();
    }

    @Test
    void aWriteEntryMayNotNameMoreThanOneNativeField() {
        assertThat(validator.validate(side("""
                "canonFields": {"status": {"kind": "scalar"}},
                "read": {"status": "state"},
                "write": {"status": [{"nativeFields": ["type", "state"], "expression": "$"}]}
                """)))
                .as("MAP-8.5: a write has one address; the key does not exist in a write entry, so"
                        + " naming several is refused by the key's own name")
                .isNotEmpty();
    }

    // ---------------------------------------------------------------- MAP-19

    @Test
    void severalEntriesForOneFieldAreAcceptedWhenOnlyTheLastIsUnconditional() {
        assertThat(validator.validate(side("""
                "canonFields": {"due_date": {"kind": "scalar"}},
                "read": {"due_date": [
                  {"when": "`System.WorkItemType` = 'Bug'", "nativeField": "KL.RnD.ExpectedResolveDate"},
                  {"when": "`System.WorkItemType` = 'Task'", "nativeField": "TargetDate"},
                  {"nativeField": "DueDate"}
                ]}
                """)))
                .as("MAP-19.1: one canonical concept living in different native fields for different"
                        + " categories of record is exactly what several entries express")
                .isEmpty();
    }

    @Test
    void twoUnconditionalEntriesForOneFieldAreRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"due_date": {"kind": "scalar"}},
                "read": {"due_date": [{"nativeField": "TargetDate"}, {"nativeField": "DueDate"}]}
                """));

        assertThat(violations)
                .as("MAP-19.4: the second is unreachable under first-match, and ignoring it quietly"
                        + " would hide the author's mistake")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.message()).contains("due_date"));
    }

    @Test
    void anUnconditionalEntryDeclaredBeforeAConditionalOneIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"due_date": {"kind": "scalar"}},
                "read": {"due_date": [
                  {"nativeField": "DueDate"},
                  {"when": "`System.WorkItemType` = 'Bug'", "nativeField": "TargetDate"}
                ]}
                """));

        assertThat(violations)
                .as("MAP-19.5: under first-match nothing after the unconditional entry is reachable")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.message()).contains("due_date"));
    }

    @Test
    void anApplicabilityConditionThatDoesNotCompileIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"due_date": {"kind": "scalar"}},
                "read": {"due_date": [{"when": "type = ", "nativeField": "TargetDate"},
                                      {"nativeField": "DueDate"}]}
                """));

        assertThat(violations)
                .as("MAP-13.1: a condition is an expression like any other, and one first compiled"
                        + " inside a sync cycle fails every cycle of the flow instead of this save")
                .isNotEmpty()
                .allSatisfy(violation -> assertThat(violation.source()).isEqualTo("mappings"));
    }

    @Test
    void aStringShortcutIsNotCompiledAsAnExpression() {
        assertThat(validator.validate(side("""
                "canonFields": {"reference": {"kind": "scalar"}},
                "read": {"reference": "external-ref"}
                """)))
                .as("MAP-13: 'external-ref' is a field name; compiled as JSONata it is a subtraction"
                        + " of two paths, and the mapping would silently produce nothing")
                .isEmpty();
    }

    // ---------------------------------------------------------------- MAP-20

    @Test
    void sidesDisagreeingOnWhetherAFieldIsALinkAreRejected() {
        List<ConfigViolation> violations = validator.validate(bothSides("""
                "canonFields": {"parent": {"kind": "link", "cardinality": "one"}},
                "read": {"parent": [{"nativeField": "parentId", "expression": "parentId"}]}
                """, """
                "canonFields": {"parent": {"kind": "scalar"}},
                "read": {"parent": "parentKey"}
                """));

        assertThat(violations)
                .as("MAP-20.1: a link lives in the canonical entity's links and a scalar in its"
                        + " fields, so the two sides would put one field in two places and every"
                        + " comparison would compare emptiness with emptiness")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.message()).contains("parent"));
    }

    @Test
    void sidesDisagreeingOnLinkCardinalityAreRejected() {
        List<ConfigViolation> violations = validator.validate(bothSides("""
                "canonFields": {"parent": {"kind": "link", "cardinality": "one"}},
                "read": {"parent": [{"nativeField": "parentId", "expression": "parentId"}]}
                """, """
                "canonFields": {"parent": {"kind": "link", "cardinality": "many"}},
                "read": {"parent": [{"nativeField": "parentKey", "expression": "parentKey"}]}
                """));

        assertThat(violations)
                .as("MAP-20.2: a value and a collection are two canonical forms of one field")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.message()).contains("parent"));
    }

    @Test
    void sidesDisagreeingOnMergeStrategyAreRejected() {
        List<ConfigViolation> violations = validator.validate(bothSides("""
                "canonFields": {"related": {"kind": "link", "cardinality": "many",
                                            "mergeStrategy": "strict"}},
                "read": {"related": [{"nativeField": "related", "expression": "related"}]}
                """, """
                "canonFields": {"related": {"kind": "link", "cardinality": "many"}},
                "read": {"related": [{"nativeField": "links", "expression": "links"}]}
                """));

        assertThat(violations)
                .as("MAP-20.4: the merge is a property of the pair's field, and an undeclared"
                        + " strategy compares as a declared 'elementwise'")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.message())
                        .contains("related").contains("strict").contains("elementwise"));
    }

    @Test
    void anUndeclaredStrategyAgreesWithADeclaredElementwiseOne() {
        assertThat(validator.validate(bothSides("""
                "canonFields": {"related": {"kind": "link", "cardinality": "many",
                                            "mergeStrategy": "elementwise"}},
                "read": {"related": [{"nativeField": "related", "expression": "related"}]}
                """, """
                "canonFields": {"related": {"kind": "link", "cardinality": "many"}},
                "read": {"related": [{"nativeField": "links", "expression": "links"}]}
                """)))
                .as("MAP-20.4: an undeclared strategy is the default one, and no disagreement")
                .isEmpty();
    }

    @Test
    void oneSideResolvingThroughCorrespondencesAndTheOtherNotIsAccepted() {
        assertThat(validator.validate(bothSides("""
                "enumMap": {"status": {"10": "backlog"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code)"}]}
                """, """
                "canonFields": {"status": {"kind": "scalar"}},
                "read": {"status": "state"}
                """)))
                .as("MAP-20.3: both sides put the value in the canonical entity's fields, and the"
                        + " correspondences belong to the side that needs them (MAP-3)")
                .isEmpty();
    }

    @Test
    void sidesDisagreeingOnAttachmentReferencesAreRejected() {
        assertThat(validator.validate(bothSides("""
                "canonFields": {"attachments": {"kind": "attachmentRef"}},
                "read": {"attachments": [{"nativeField": "attachments",
                                          "expression": "attachments[].{'externalId': id}"}]}
                """, """
                "canonFields": {"attachments": {"kind": "scalar"}},
                "read": {"attachments": "attachment"}
                """)))
                .as("an attachment reference travels its own channel (D16, D17) and mixes with"
                        + " nothing")
                .isNotEmpty();
    }

    // ------------------------------------------------------------- skipRules

    @Test
    void aSkipRuleWithAnUnrecognizedDirectionIsRejected() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {
                    "skipRules": [{"condition": "status = 'draft'", "appliesTo": "inbound"}]
                  }}
                }
                """));

        assertThat(violations)
                .as("appliesTo is the closed vocabulary of D106")
                .isNotEmpty()
                .allSatisfy(violation -> assertThat(violation.source()).isEqualTo("skipRules"));
    }

    @Test
    void aSkipRuleWithoutAConditionIsRejected() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"skipRules": [{"appliesTo": "toExternal"}]}}
                }
                """));

        assertThat(violations).isNotEmpty();
    }

    @Test
    @DisplayName("MAP-23.1: a write declared for an attachment reference is refused, by its place")
    void anAttachmentReferenceMayNotDeclareAWrite() {
        List<ConfigViolation> violations = validator.validate(side("""
                  "canonFields": {"attachments": {"kind": "attachmentRef"}},
                  "read": {"attachments": [{"nativeField": "attachments",
                                            "expression": "attachments.{'id': storageId}"}]},
                  "write": {"attachments": [{"nativeField": "attachments", "expression": "$"}]}
                """));

        assertThat(violations)
                .as("written as a field, an attachment reference carries the *other* system's"
                        + " identifier, and both systems accept that without a word: sferaTasks"
                        + " answers 200 to a storageId it does not have, TFS records an AttachedFile"
                        + " relation on a URL it has no blob for. The save path is the only place"
                        + " this is ever caught")
                .isNotEmpty();
        assertThat(violations).anySatisfy(violation ->
                assertThat(violation.path())
                        .isEqualTo("/selections/task/mappings/A/write/attachments"));
    }

    @Test
    @DisplayName("MAP-23.2: both sides reading an attachment reference and neither writing is the shape")
    void bothSidesMayReadAnAttachmentReference() {
        List<ConfigViolation> violations = validator.validate(bothSides("""
                  "canonFields": {"attachments": {"kind": "attachmentRef"}},
                  "read": {"attachments": [{"nativeField": "attachments",
                                            "expression": "attachments.{'id': storageId}"}]}
                """, """
                  "canonFields": {"attachments": {"kind": "attachmentRef"}},
                  "read": {"attachments": [{"nativeField": "relations",
                                            "expression": "relations.{'id': url}"}]}
                """));

        assertThat(violations).isEmpty();
    }

    /** One side, so a case reads as the one thing it is about. */
    private static JsonNode side(String body) {
        return OneWayFlows.carryingOneWay(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"A": {%s}}}}
                }
                """.formatted(body)));
    }

    /** Both sides, for the cross-side agreement of MAP-20. */
    private static JsonNode bothSides(String a, String b) {
        return OneWayFlows.carryingOneWay(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"A": {%s}, "B": {%s}}}}
                }
                """.formatted(a, b)));
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
