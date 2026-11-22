package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TSMR-6: what the shipped «Сфера.Задачи» ↔ TFS flows owe <em>each other</em>,
 * because they do not have a dictionary each.
 *
 * <p>{@code enum_dictionary} belongs to the <b>pair of connectors</b> and is
 * shared by every flow, selection and team project of that pair (D136); its
 * address is the pair and the canonical field code, with no flow id and no
 * selection label in it on purpose (D137, ENM-5). So two flows are two
 * documents but one set of rows, and every statement below is about a place
 * where one flow's document decides what the other flow's rows mean.
 *
 * <p><b>Its own class rather than a case in {@link FieldCoverageTest}.</b> That
 * harness is one flow per subclass by construction — it is handed a document, a
 * README and a set of cards — and the failure this checks for is invisible from
 * inside either flow: each document is consistent on its own, and only the two
 * read together say that a row written by one is unusable by the other.
 */
class SharedPairDictionaryTest {

    /** The flows of the pair {@code sferaTasks ↔ msTfs} that exist today. */
    private static final Map<String, String> SHIPPED = shipped();

    /**
     * The shipped flows in the order they were shipped — by explicit puts, not
     * by copying a {@code Map.of}.
     *
     * <p>{@code Map.of} randomizes its iteration order (a per-JVM salt), so a
     * {@link LinkedHashMap} built from one freezes that random sequence rather
     * than an order anybody chose. No check below depends on it — every
     * comparison is over sets — but every message that lists the flows does,
     * and a report naming them differently on each run is harder to read the
     * more flows there are.
     */
    private static Map<String, String> shipped() {
        Map<String, String> flows = new LinkedHashMap<>();
        flows.put("sfera-tfs-products", "products");
        flows.put("sfera-tfs-monorepo", "monorepo");
        flows.put("sfera-tfs-kavkis", "kavkis");
        flows.put("sfera-tfs-alm", "almSupport");
        return flows;
    }

    @Test
    @DisplayName("TSMR-6.1: a canonical code shared by two flows of one pair means one thing")
    void aCodeTwoFlowsOfThePairDeclareIsOneFieldAndNotTwo() {
        List<String> disagreements = new ArrayList<>();
        forEachSharedCode((code, byFlow) -> {
            Set<String> kinds = new LinkedHashSet<>();
            byFlow.forEach((flow, side) -> kinds.add(side.canonFields().get(code)
                    .path("kind").asText()));
            if (kinds.size() > 1) {
                disagreements.add("`" + code + "`: " + byFlow.entrySet().stream()
                        .map(entry -> entry.getKey() + " — `"
                                + entry.getValue().canonFields().get(code).path("kind").asText()
                                + "` из " + named(entry.getValue().addressedBy(code)))
                        .toList());
            }
        });

        assertThat(disagreements)
                .as("код канонического поля — это адрес в справочнике пары (D136) и имя"
                        + " атрибута «Сферы», в который поток пишет. Объявленный `scalar`"
                        + " в одном потоке и `enum` в другом, он называет два разных поля"
                        + " одним именем, и столкновения не видно ровно до дня, когда"
                        + " справочник по нему наполнят")
                .isEmpty();
    }

    @Test
    @DisplayName("TSMR-6.2: two flows build a shared dictionary key from a field the same way")
    void aDictionaryCodeIsAddressedTheSameWayByEveryFlowOfThePair() {
        List<String> disagreements = new ArrayList<>();
        forEachSharedCode((code, byFlow) -> {
            // Only the flows that consult the dictionary for this code, rather
            // than skipping the code the moment one of them declares it inline:
            // correspondences live in exactly one of the two places (MAP-3.9),
            // and a flow keeping its own inline table says nothing about how
            // the remaining flows address the pair's rows.
            Map<String, Side> throughDictionary = new LinkedHashMap<>();
            byFlow.forEach((flow, side) -> {
                if (side.resolvesThroughDictionary(code)) {
                    throughDictionary.put(flow, side);
                }
            });
            if (throughDictionary.size() < 2) {
                return;
            }
            // Per native field and not per code. A flow whose cards declare
            // fewer of the registry's rows for a code reads fewer fields under
            // it — `requirementType` is answered by `KL.RequestType` at
            // `MONO_FTR` and by nothing of `KAVKIS`'s six cards — and that is
            // the per-card composition the registry dictates (TSP-2), not two
            // flows disagreeing. What the pair cannot survive is the same field
            // feeding the same address through two different keys: bare in one
            // flow and qualified by the work item type in the other, the two
            // sets of rows never meet.
            Map<String, Map<String, String>> keysByField = new LinkedHashMap<>();
            throughDictionary.forEach((flow, side) -> side.dictionaryKeysOf(code).forEach(key ->
                    side.fieldsOfKey(key).forEach(field -> keysByField
                            .computeIfAbsent(field, ignored -> new LinkedHashMap<>())
                            .put(flow, key))));
            keysByField.forEach((field, byFlowKey) -> {
                if (new LinkedHashSet<>(byFlowKey.values()).size() > 1) {
                    disagreements.add("`" + code + "` из `" + field + "`: " + byFlowKey);
                }
            });
        });

        assertThat(disagreements)
                .as("нативная половина строки справочника — это то, что выражение чтения"
                        + " собрало, а строка одна на всю пару. Два потока, собирающие ключ"
                        + " из одного и того же поля по-разному, ведут под одним адресом два"
                        + " непересекающихся набора строк: ни одного отказа, ни одной жалобы,"
                        + " и вдвое больше работы оператору, который об этом не знает")
                .isEmpty();
    }

    @Test
    @DisplayName("TSMR-6.3: no key carries the team project — the pair keeps one vocabulary")
    void theKeyNamesTheWorkItemTypeAndNeverTheTeamProject() {
        List<String> withProject = new ArrayList<>();
        SHIPPED.forEach((directory, selection) -> {
            Side side = sideOf(directory, selection);
            side.dictionaryCodes().forEach(code -> side.dictionaryKeysOf(code).stream()
                    .filter(expression -> expression.contains("System.TeamProject"))
                    .forEach(expression -> withProject.add(directory + ": `" + code + "` — "
                            + expression)));
        });

        assertThat(withProject)
                .as("командного проекта в ключе нет намеренно, и это решение, а не упущение"
                        + " (TSMR-6). Пара `sferaTasks ↔ msTfs` ведёт ОДИН канонический"
                        + " словарь: `Task/Active` из `Monorepo` и `Task/Active` из `KAVKIS`"
                        + " — это одно каноническое значение, одна строка справочника,"
                        + " обслуживающая оба потока, ради чего справочник и сделан общим."
                        + " Разделитель по проекту (D137) понадобился бы, если бы"
                        + " канонические значения проектов расходились; в тот день это"
                        + " правка ключа во ВСЕХ потоках пары сразу и перезаполнение"
                        + " справочника при остановленных потоках (ENM-8), а не местное"
                        + " исключение в одном документе")
                .isEmpty();
    }

    // --------------------------------------------------------------- reading

    /**
     * Every code more than one shipped flow declares, with the flows that
     * declare it — <b>pairwise</b>, and not the intersection over all of them.
     *
     * <p>The difference is the whole reason this is a method. An intersection
     * <em>shrinks</em> as flows are added: with {@code Products} and
     * {@code Monorepo} it held every code both declared, and the day
     * {@code KAVKIS} shipped, a code two of the three declare and the third
     * does not — {@code issueType} is one — would have dropped out of the check
     * without a word. A check that covers less the more there is to cover is
     * the failure this class exists to prevent, arriving through this class.
     */
    private void forEachSharedCode(java.util.function.BiConsumer<String, Map<String, Side>> check) {
        Map<String, Side> sides = new LinkedHashMap<>();
        SHIPPED.forEach((directory, selection) -> sides.put(directory, sideOf(directory, selection)));

        Map<String, Map<String, Side>> byCode = new LinkedHashMap<>();
        sides.forEach((directory, side) -> side.canonFields().fieldNames().forEachRemaining(code ->
                byCode.computeIfAbsent(code, ignored -> new LinkedHashMap<>())
                        .put(directory, side)));

        Map<String, Map<String, Side>> shared = new LinkedHashMap<>();
        byCode.forEach((code, declaring) -> {
            if (declaring.size() > 1) {
                shared.put(code, declaring);
            }
        });

        assertThat(shared)
                .as("ни один код не объявлен больше чем одним потоком пары — либо документ"
                        + " переехал, либо разбор выше нашёл пустоту и молча ничего не проверил")
                .isNotEmpty();
        shared.forEach(check);
    }

    private static Side sideOf(String directory, String selection) {
        ObjectNode mappings = (ObjectNode) ShippedFlow.documentOf(directory)
                .get("selections").get(selection).get("mappings").get("B");
        return new Side(mappings);
    }

    private static final java.util.regex.Pattern BARE_LITERAL =
            java.util.regex.Pattern.compile("^'[^']*'$");

    /** The TFS side of one flow's mappings — the side the registry describes. */
    private record Side(ObjectNode mappings) {

        ObjectNode canonFields() {
            return (ObjectNode) mappings.get("canonFields");
        }

        /**
         * Codes resolved through the connector pair's dictionary: declared
         * {@code enum} and carrying no inline correspondences of their own.
         * Correspondences live in exactly one of the two places (MAP-3.9), and
         * an inline table belongs to its document alone — which is why the one
         * inline table these flows declare, the work item type, is not the
         * pair's business and is not compared here.
         */
        Set<String> dictionaryCodes() {
            Set<String> codes = new LinkedHashSet<>();
            canonFields().properties().forEach(entry -> {
                if ("enum".equals(entry.getValue().path("kind").asText())
                        && !mappings.path("enumMap").has(entry.getKey())) {
                    codes.add(entry.getKey());
                }
            });
            return codes;
        }

        boolean resolvesThroughDictionary(String code) {
            return dictionaryCodes().contains(code);
        }

        /**
         * How this flow builds the native half it looks up, entry by entry.
         *
         * <p>A bare literal is not one: an entry filling a receiver-mandatory
         * attribute with a constant (TSP-9.2) produces the canonical value
         * itself and addresses no row, so counting it would make a flow that
         * declares such a fallback disagree with one that does not — about a
         * dictionary neither of them consults there.
         */
        List<String> dictionaryKeysOf(String code) {
            List<String> keys = new ArrayList<>();
            JsonNode entry = mappings.path("read").get(code);
            if (entry == null || entry.isTextual()) {
                return keys;
            }
            for (JsonNode one : entry) {
                String expression = one.path("expression").asText("").strip();
                if (!expression.isEmpty() && !BARE_LITERAL.matcher(expression).matches()) {
                    keys.add(expression);
                }
            }
            return keys;
        }

        /**
         * The native fields a key expression is assembled from, by the
         * backquoted names it names. The work item type is left out: it is the
         * <em>qualifier</em> this check compares keys by, so counting it as a
         * field of its own would compare a composite key against itself.
         */
        Set<String> fieldsOfKey(String expression) {
            Set<String> fields = new LinkedHashSet<>();
            java.util.regex.Matcher names =
                    java.util.regex.Pattern.compile("`([^`]+)`").matcher(expression);
            while (names.find()) {
                if (!"System.WorkItemType".equals(names.group(1))) {
                    fields.add(names.group(1));
                }
            }
            return fields;
        }

        Set<String> addressedBy(String code) {
            Set<String> names = new LinkedHashSet<>();
            JsonNode entry = mappings.path("read").get(code);
            if (entry == null) {
                return names;
            }
            if (entry.isTextual()) {
                names.add(entry.asText());
                return names;
            }
            for (JsonNode one : entry) {
                if (one.hasNonNull("nativeField")) {
                    names.add(one.get("nativeField").asText());
                }
                one.path("nativeFields").forEach(name -> names.add(name.asText()));
            }
            return names;
        }
    }

    private static String named(Set<String> fields) {
        return fields.isEmpty() ? "—" : String.join(" + ", fields);
    }
}
