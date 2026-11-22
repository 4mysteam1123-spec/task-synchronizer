package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The selection a flow declared for its TFS side, parsed and compiled into the
 * {@code WHERE} clause of this connector's WIQL query (D-T7, TFS-6).
 *
 * <p><b>This connector requires a scope and has no lawful default.</b> A
 * TFS collection spans every team project in the organization, so reading it
 * whole is never what a flow meant to ask for — and the empty descriptor a side
 * without a {@code scope} section produces is refused here rather than read
 * as "everything". Nothing catches that when the flow's document is saved: a
 * scope is opaque to the core by construction (D98), so the refusal is a
 * runtime failure on every {@code INITIAL_LOAD} tick until the document is
 * fixed — and self-healing, since each tick re-reads it. That is why
 * {@code docs/flow-configuration.md} carries it: an analyst meets it before a
 * flow does.
 *
 * <p><b>What the flow may declare</b>, and nothing else — a key this connector
 * does not serve is rejected by name, never ignored, because an ignored key is
 * a selection whose author believes it is in force while the whole collection
 * is read:
 *
 * <ul>
 *   <li>{@code teamProject} — <b>required</b>, the team project to read;</li>
 *   <li>{@code workItemTypes} — optional, one or more work item type names; a
 *       selection may legitimately span several of TFS's own types and still
 *       have one set of field mappings (TFS-6.3);</li>
 *   <li>{@code areaPath} / {@code iterationPath} — optional, narrowed by
 *       subtree ({@code UNDER});</li>
 *   <li>{@code filter} — optional, an additional WIQL predicate, because TFS
 *       installations differ wildly in how work is partitioned and the
 *       alternative is a connector growing a setting per installation.</li>
 * </ul>
 *
 * <p><b>The fragment is a filter and only a filter.</b> One that would change
 * what the query selects, how it is ordered, or as of when it is evaluated is
 * refused: the ordering is this connector's guarantee to the core (D119), not
 * something a flow may weaken.
 */
public final class MsTfsScope {

    static final String TEAM_PROJECT = "teamProject";
    static final String WORK_ITEM_TYPES = "workItemTypes";
    static final String AREA_PATH = "areaPath";
    static final String ITERATION_PATH = "iterationPath";
    static final String FILTER = "filter";

    private static final Set<String> KNOWN_SETTINGS =
            Set.of(TEAM_PROJECT, WORK_ITEM_TYPES, AREA_PATH, ITERATION_PATH, FILTER);

    /**
     * Words a filter fragment may not contain.
     *
     * <p>Each one moves the fragment out of the {@code WHERE} clause it was
     * given: {@code SELECT}/{@code FROM} change what a row is, {@code ORDER}
     * changes the ordering this connector promised the core, {@code ASOF}
     * changes the point in time the whole query is evaluated at, and
     * {@code UNION} appends a second query outright. Matched as whole words, so
     * a field whose name merely contains one is unaffected.
     */
    private static final Pattern FORBIDDEN_IN_FILTER =
            Pattern.compile("(?i)\\b(select|from|order|asof|union)\\b");

    /**
     * Comment openers, which are how a fragment silences everything this
     * connector appends after it — the watermark bound included.
     */
    private static final List<String> COMMENT_OPENERS = List.of("--", "/*");

    private final String teamProject;
    private final List<String> workItemTypes;
    private final Optional<String> areaPath;
    private final Optional<String> iterationPath;
    private final Optional<String> filter;

    private MsTfsScope(
            String teamProject,
            List<String> workItemTypes,
            Optional<String> areaPath,
            Optional<String> iterationPath,
            Optional<String> filter) {
        this.teamProject = teamProject;
        this.workItemTypes = List.copyOf(workItemTypes);
        this.areaPath = areaPath;
        this.iterationPath = iterationPath;
        this.filter = filter;
    }

    /**
     * @throws ConnectorException naming what is missing or unusable — including
     *                            for the empty descriptor, which is what a side
     *                            declaring no selection produces
     */
    public static MsTfsScope of(ScopeDescriptor scope) {
        JsonNode declared = Objects.requireNonNull(scope, "scope").asJson();

        Set<String> unknown = new LinkedHashSet<>();
        declared.fieldNames().forEachRemaining(name -> {
            if (!KNOWN_SETTINGS.contains(name)) {
                unknown.add(name);
            }
        });
        if (!unknown.isEmpty()) {
            throw new ConnectorException(
                    "The ms-tfs connector serves the selection settings " + sorted(KNOWN_SETTINGS)
                            + " and cannot honour " + unknown + "; reading the whole collection instead"
                            + " would sync work items the flow never selected (D98)");
        }

        return new MsTfsScope(
                requiredText(declared, TEAM_PROJECT),
                workItemTypesIn(declared),
                optionalText(declared, AREA_PATH),
                optionalText(declared, ITERATION_PATH),
                validatedFilter(declared));
    }

    /** The team project, which addresses the request path as well as the predicate. */
    public String teamProject() {
        return teamProject;
    }

    /**
     * This selection as the {@code WHERE} clause of a WIQL query — conjuncts
     * only, so the caller composes the watermark bound onto it with
     * {@code AND}.
     */
    public String whereClause() {
        List<String> conjuncts = new ArrayList<>();
        conjuncts.add("[System.TeamProject] = " + literal(teamProject));
        if (!workItemTypes.isEmpty()) {
            conjuncts.add("[System.WorkItemType] IN ("
                    + workItemTypes.stream().map(MsTfsScope::literal).collect(Collectors.joining(", "))
                    + ")");
        }
        areaPath.ifPresent(path -> conjuncts.add("[System.AreaPath] UNDER " + literal(path)));
        iterationPath.ifPresent(path -> conjuncts.add("[System.IterationPath] UNDER " + literal(path)));
        // Parenthesized, because OR is a real WIQL operator: a bare conjunct
        // would bind the AND that follows it to its last disjunct alone, and the
        // watermark bound would be dropped for every other branch — every work
        // item in the project re-read on every poll, with nothing raising.
        filter.ifPresent(fragment -> conjuncts.add("(" + fragment + ")"));
        return String.join(" AND ", conjuncts);
    }

    private static List<String> workItemTypesIn(JsonNode declared) {
        JsonNode types = declared.get(WORK_ITEM_TYPES);
        if (types == null || types.isNull()) {
            return List.of();
        }
        if (!types.isArray() || types.isEmpty()) {
            throw new ConnectorException(
                    "The ms-tfs selection setting '" + WORK_ITEM_TYPES + "' must be a non-empty array of"
                            + " work item type names when present; an empty one matches nothing at all and"
                            + " would report the side exhausted after zero records. Omit it to read every"
                            + " type in the team project");
        }
        List<String> names = new ArrayList<>();
        types.forEach(type -> {
            if (!type.isTextual() || type.asText().isBlank()) {
                throw new ConnectorException(
                        "Every entry of the ms-tfs selection setting '" + WORK_ITEM_TYPES + "' must be a"
                                + " non-blank work item type name, found: " + type.getNodeType());
            }
            names.add(type.asText().trim());
        });
        return names;
    }

    private static Optional<String> validatedFilter(JsonNode declared) {
        Optional<String> fragment = optionalText(declared, FILTER);
        fragment.ifPresent(text -> {
            var forbidden = FORBIDDEN_IN_FILTER.matcher(text);
            if (forbidden.find()) {
                throw new ConnectorException(
                        "The ms-tfs selection setting '" + FILTER + "' is a filter and only a filter, but"
                                + " names '" + forbidden.group() + "': what the query selects, how it is"
                                + " ordered and as of when it is evaluated are this connector's guarantee"
                                + " to the core (D119), not a flow's to weaken");
            }
            COMMENT_OPENERS.stream().filter(text::contains).findFirst().ifPresent(opener -> {
                throw new ConnectorException(
                        "The ms-tfs selection setting '" + FILTER + "' opens a comment with '" + opener
                                + "', which would silence the ordering and the watermark bound this"
                                + " connector appends after it");
            });
        });
        return fragment;
    }

    private static String requiredText(JsonNode declared, String setting) {
        return optionalText(declared, setting).orElseThrow(() -> new ConnectorException(
                "The ms-tfs connector requires the selection setting '" + setting + "': a TFS collection"
                        + " spans every team project of the organization, so it has no lawful \"whole"
                        + " side\" default and reading one was never what a flow meant to ask for."
                        + " Nothing validates a selection when the flow's document is saved (D98), so"
                        + " this fails at runtime until the document declares one"));
    }

    private static Optional<String> optionalText(JsonNode declared, String setting) {
        JsonNode value = declared.get(setting);
        if (value == null || value.isNull()) {
            return Optional.empty();
        }
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new ConnectorException(
                    "The ms-tfs selection setting '" + setting + "' must be a non-blank string, was: "
                            + value.getNodeType());
        }
        return Optional.of(value.asText().trim());
    }

    /**
     * A WIQL string literal. The quote is doubled rather than escaped with a
     * backslash — WIQL has no backslash escape, and a team project or area path
     * carrying an apostrophe is ordinary rather than exotic.
     */
    static String literal(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private static List<String> sorted(Set<String> settings) {
        return settings.stream().sorted().toList();
    }
}
