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
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The composition check of a flow between «Сфера.Задачи» and Microsoft TFS: the
 * document carries exactly the fields the work item field registry marks
 * applicable to the cards of <em>its</em> team project, and nothing else
 * (TSP-2, TSP-3, TSP-20).
 *
 * <p><b>One harness, one flow per subclass</b> (TSMR-2.1). The second team
 * project's flow is the same check aimed at another set of registry codes, and
 * a copied check would diverge from this one on the first edit to either —
 * silently, because both files would go on passing about their own flow. What a
 * subclass supplies is what actually differs: which cards the selection covers,
 * which document to read, and the named lists of what it deliberately does not
 * carry.
 *
 * <p><b>The registry is the source of truth for composition, and it is parsed,
 * not copied</b> (D-P2). A machine-readable second copy of it would be a second
 * source of truth, and the two would diverge silently — which is the one
 * failure this check exists to make impossible. What the parser is brittle
 * about is deliberate: it asserts each table's header shape and row count
 * first, so reformatting the registry breaks this test loudly instead of
 * quietly matching nothing and reporting full coverage.
 *
 * <p><b>The analytical table is no longer the source of composition</b>
 * (TSP-2). It stopped being one when the registry gained a code for every one of
 * its 706 rows; it stays in {@code docs/} as analysis, carrying the decisions
 * about links and directions that the registry does not. It is read here for
 * exactly one other question — which «Сфера» attributes exist — because a
 * flow's {@code attributes-to-create.md} is defined as the difference between
 * the two documents and there is no other way to check that list at all.
 *
 * <p><b>The type column names a card, not a work item type</b> (D-P2). A type
 * described by several cards has one registry row per card, each code carrying
 * its template's prefix ({@code KAV_TSK}, {@code MONO_BUG}, {@code ALM_ISS}),
 * so the intersection with a selection is taken over registry codes. Taken over
 * TFS type names instead, the next team project's flow would pick up another
 * card's rows and this check would not notice: it calls a missing entry a
 * discrepancy, and those rows would arrive looking genuine.
 *
 * <p><b>The exceptions are a list, not a silence.</b> A row the document
 * deliberately omits is named by its subclass with the reason; a row omitted
 * without being named is a discrepancy. That distinction is the whole
 * difference between "we decided not to" and "we forgot".
 */
abstract class FieldCoverageTest {

    // ------------------------------------------------------ what a flow says

    /**
     * What one test method has already read, so that it is read once.
     *
     * <p>Not an optimisation looking for a problem: every accessor below starts
     * from {@link #document()} or {@link #readme()}, and several of them are
     * called from inside an assertion that runs per listed row — 157 of them
     * for the {@code Products} flow, each re-reading and re-parsing a
     * 1788-line document and a 1400-line registry. The instance is JUnit's,
     * one per test method, so nothing survives a method and no test sees
     * another's tree.
     */
    private ObjectNode document;
    private String readme;
    private Map<String, List<Row>> applicableRows;

    /** The flow's document, read from the file an operator will carry. */
    abstract ObjectNode readDocument();

    /** The flow's own README, which states the composition figures. */
    abstract String readReadme();

    final ObjectNode document() {
        if (document == null) {
            document = readDocument();
        }
        return document;
    }

    final String readme() {
        if (readme == null) {
            readme = readReadme();
        }
        return readme;
    }

    /** The selection label under which that document declares its mappings. */
    abstract String selection();

    /** The registry codes of the cards the selection covers. */
    abstract Set<String> selectionCards();

    /**
     * Rows the document deliberately does not carry, and why.
     *
     * <p>Empty is not merely the intended state, it is the only one
     * {@link #everyOmissionIsNamedWithItsReason} admits (TSP-20.1): the
     * document declares every applicable row, including those whose «Сфера»
     * attribute does not exist yet. So this is a concrete method rather than a
     * hook — a subclass that wants an entry here has to argue for it in its
     * change and amend that requirement with it, which is the point; making
     * every flow write out an empty map to say nothing was the shape that made
     * the ban look optional.
     */
    Map<String, String> deliberateOmissions() {
        return Map.of();
    }

    /**
     * Link fields the document declares that no registry row names, and why
     * each is not a discrepancy.
     *
     * <p>What belongs here is a field the registry has no row for <em>by
     * construction</em> (TSP-2.2): the registry parses a card's {@code FIELDS}
     * block, and anything assembled from the work item's relations collection
     * is not in it. That was only links until a flow declared a {@code kind:
     * attachmentRef} field, whose references come from the same collection —
     * so the name of this method is narrower than its subject, and a flow that
     * declares attachments and no link at all would have to answer {@link
     * #noLinkFieldBecause()} and this list at once, which cannot both be true.
     * No flow is in that position today; the one that gets there splits the
     * hook rather than choosing between the two statements.
     *
     * <p>{@code parent} is not one of them — the card does declare
     * {@code System.Parent}, so the registry has a row for it and it is checked
     * like any other, bar its native name.
     */
    Map<String, String> linksDeclared() {
        return Map.of("relatedTasks", "TSP-8: связанные задачи собираются из коллекции связей"
                + " (`System.LinkTypes.Related`), а не из блока полей карточки");
    }

    /**
     * Why this flow declares no link field at all, or empty when it declares
     * some — and the two have to agree, which is what makes this a declaration
     * rather than a way out of {@link #everyOmissionIsNamedWithItsReason}.
     *
     * <p>An empty {@link #linksDeclared()} was a failure until a flow arrived
     * whose single card declares no {@code System.Parent} and no relation of
     * any kind (TSA-3). For every other flow it still is one: an empty list of
     * exceptions and a forgotten list of exceptions look exactly alike, and the
     * whole point of the list is that an exception is carried by name. So the
     * emptiness is admitted only when a flow says <em>why</em> it is empty, and
     * the measurement is checked from the other side too — a flow that says it
     * has no links and then declares one fails here rather than passing on both
     * statements at once.
     */
    Optional<String> noLinkFieldBecause() {
        return Optional.empty();
    }

    /**
     * Link fields the document deliberately does not declare, and why. Kept
     * beside the declared ones rather than among the omissions: neither has a
     * registry row to be excepted from, and a list of omissions whose entries
     * match no row would quietly stop meaning anything.
     */
    Map<String, String> linksNotDeclared() {
        return Map.of(
                "externalLinks", "TSP-9.3: форма записи в «Сфере» — массив объектов с семью"
                        + " обязательными свойствами — не наблюдена ни разу, а неверная форма"
                        + " роняет всё создание записи, а не одно поле",
                "testedBy", "TSP-8.2: цель покрывающей проверки — тест-кейс, которого нет ни среди"
                        + " типов выборки, ни среди карточек каталога; неразрешимая цель уводит"
                        + " всю пару в отложенную работу и по истечении срока в ошибку (D30)");
    }

    /**
     * Native fields a read legitimately draws on beyond the one its registry
     * row names, and why.
     *
     * <p>A list rather than a subset comparison. Softened to "the registry's
     * name is among those addressed", this check would accept an entry that
     * also read something nobody decided to read — which is the drift it exists
     * to catch.
     */
    abstract Map<String, String> compositeReads();

    /**
     * What {@link #compositeReads()} allows, per code.
     *
     * <p>The default is what every flow of this pair carries, because the
     * reason is the pair's and not the project's: a canonical enum code under
     * which the connector pair keeps more than one set of values is read
     * through a key qualified by the work item type (TSMR-6). A flow adds an
     * entry here only for a code it alone declares.
     *
     * <p>{@code issueType} is here by that rule and not by counting flows.
     * Three of the four declare it, and the fourth ({@code Products}) declares
     * no such code at all — the registry row for {@code KL.IssueType} names
     * none of its cards — so the entry is read for no flow it does not belong
     * to. It reached the tree as a copy in three subclasses instead, which is
     * the shape the pair's shared harnesses exist to prevent: three copies
     * drift one at a time, and each goes on passing about its own flow.
     */
    Map<String, Set<String>> compositeFields() {
        return Map.of(
                "status", Set.of("System.WorkItemType"),
                "reason", Set.of("System.WorkItemType"),
                "issueType", Set.of("System.WorkItemType"),
                "product", Set.of("System.WorkItemType"));
    }

    /**
     * Codes whose read addresses <em>fewer</em> native fields than the registry
     * rows behind them name, and why each is not a loss.
     *
     * <p>The case is real and rare: one code fed by two different TFS fields in
     * <em>one</em> card, where the other field is carried by another code of the
     * same document ({@code requirementType} against {@code requestType} in
     * {@code KAVKIS}). A branch for it would be unreachable in the other flows —
     * no card of their selections reads it — and an unreachable branch is a
     * claim about cards the flow does not carry.
     *
     * <p>Narrowing is checked rather than trusted: the addressed set has to be
     * a non-empty proper subset of what the rows name, so an entry that stops
     * narrowing anything fails here instead of quietly becoming decoration.
     */
    Map<String, String> narrowedReads() {
        return Map.of();
    }

    /**
     * Codes the document declares under a <em>different</em> {@code kind} than
     * {@link #DOCUMENT_KIND_OF} translates the registry's to, and why each is
     * not a transcription slip.
     *
     * <p>The registry classifies a <b>code across the catalogue</b> by what the
     * TFS cards declare. Which {@code kind} a document may write it as depends
     * on something the registry cannot see: the «Сфера» attribute the code
     * names. A code whose receiving attribute is a plain string has no
     * dictionary address at all, so {@code enum} there would resolve into a
     * field that takes the value verbatim — and, where the attribute is a
     * closed dictionary instead, a value absent from it is refused with 400,
     * which drops the whole creation rather than the field.
     *
     * <p>Checked from both sides, like {@link #narrowedReads()}: an entry whose
     * document kind turns out to <em>equal</em> the translated one fails here
     * rather than becoming decoration, so the list cannot outlive the
     * difference it records.
     */
    Map<String, String> kindDifferingFromTheRegistry() {
        return Map.of();
    }

    /**
     * The flow's list of «Сфера» attributes that do not exist yet, or empty
     * when the derivation yields nothing and the flow therefore ships no list.
     *
     * <p>Both answers are checked, and the empty one is not the weaker of the
     * two: it asserts that every applicable code <em>is</em> named by the
     * analytical table, so a registry row added later whose attribute nobody
     * has heard of makes this fail and says a list is now owed.
     */
    abstract Optional<String> attributesToCreate();

    // --------------------------------------------------- what the registry is

    /** The header the main-table parser below is written against, column for column. */
    private static final String REGISTRY_HEADER =
            "| № | Код «Сферы.Задач» | Поле TFS (`refname`) | Название | Тип TFS | `kind`"
                    + " | Типы задач | Расх. | Комментарий | Справочник | Системное в Sfera"
                    + " | Тип поля в Sfera |";

    /**
     * The header of the registry's second table — the three board fields, which
     * are read-only rather than excluded and are therefore carried by the
     * document like any other field (TSP-5). Parsed too, or all three would
     * read as "in the document, absent from the registry".
     */
    private static final String READ_ONLY_HEADER =
            "| Код «Сферы.Задач» | Поле TFS (`refname`) | Название | Тип TFS | `kind`"
                    + " | Типы задач | Комментарий | Системное в Sfera | Тип поля в Sfera |";

    /**
     * How many rows each table has. Asserted so that a parser which silently
     * stopped early — a stray blank line, a row that lost a column — cannot
     * report full coverage of a handful of rows.
     */
    private static final int REGISTRY_ROWS = 706;
    private static final int READ_ONLY_ROWS = 3;

    /** What the type column says when a field is declared by every card of the catalogue. */
    private static final String EVERY_CARD = "все 21";

    /**
     * What each registry {@code kind} is written as in the document.
     *
     * <p>Two of them differ on purpose, and both differences are decisions
     * rather than transcription slips. {@code enum+} stays {@code kind: enum}
     * in the document and merely declares no inline correspondences, which is
     * what hands it to the connector pair's dictionary (TSP-18, D136).
     * {@code enum ⚠} is written {@code scalar}: there is no list of values for
     * it in any card and no receiving dictionary in «Сфера», so an inline table
     * would be an invented correspondence over an invented dictionary (D-P8).
     */
    private static final Map<String, String> DOCUMENT_KIND_OF = Map.of(
            "scalar", "scalar",
            "enum", "enum",
            "enum+", "enum",
            "enum ⚠", "scalar",
            "user", "user",
            "link", "link");

    /**
     * The paragraph of the registry that names the fields it excludes from
     * itself, and the sentence in it that says how many there are.
     *
     * <p>Read rather than copied, for the same reason composition is (D-P2). A
     * hand-kept list of refnames is a second copy of a decision the registry
     * already records: a field the registry starts excluding — another
     * {@code System.*} counter, another derived attribute — would simply not be
     * in it, and nothing would report the list going stale.
     */
    private static final String EXCLUSION_PARAGRAPH_OPENING = "**Исключённые поля.**";

    private static final Pattern EXCLUSION_COUNT =
            Pattern.compile("убраны (\\d+) пол");

    /** A TFS reference name as the registry writes one: backticked, dotted, unspaced. */
    private static final Pattern REFNAME =
            Pattern.compile("`([A-Za-z][A-Za-z0-9]*(?:\\.[A-Za-z0-9_]+)+)`");

    /**
     * The header of the list of «Сфера» attributes that do not exist yet, and
     * the sentence in that file which states how many rows it has.
     */
    private static final String ATTRIBUTES_HEADER = "| Код атрибута | Поле TFS (`refname`) |";

    private static final Pattern ATTRIBUTE_COUNT = Pattern.compile("\\*\\*Строк — (\\d+)\\.\\*\\*");

    /**
     * The header of the analytical table — read for one question only: which
     * «Сфера» attribute codes exist at all (see {@link ShippedFlow#analyticalTable()}).
     */
    private static final String ANALYTICAL_HEADER =
            "| № | Код атрибута «Сферы.Задач» | Название |";

    // ------------------------------------------------------------- the check

    @Test
    @DisplayName("TSP-2.1/2.2/2.3, TSP-20.1: composition matches the registry in both directions")
    void theDocumentCarriesExactlyWhatTheRegistryMarksApplicable() {
        Map<String, List<Row>> applicable = applicableRows();
        ObjectNode canonFields = canonFields();
        ObjectNode read = readSection();

        List<String> discrepancies = new ArrayList<>();
        applicable.forEach((code, rows) -> {
            String where = "строк" + (rows.size() == 1 ? "а " : "и ") + numbersOf(rows);
            if (deliberateOmissions().containsKey(code)) {
                return;
            }
            if (!canonFields.has(code)) {
                discrepancies.add(where + " `" + code + "` применима к типам выборки,"
                        + " а записи в документе нет");
                return;
            }
            String expectedKind = documentKindOf(rows, where);
            String documentKind = canonFields.get(code).path("kind").asText();
            if (kindDifferingFromTheRegistry().containsKey(code)) {
                if (expectedKind.equals(documentKind)) {
                    discrepancies.add(where + " `" + code + "` числится объявленным иным видом,"
                            + " а вид тот же (`" + documentKind + "`): перечень пережил отличие,"
                            + " которое записывал");
                }
            } else if (!expectedKind.equals(documentKind)) {
                discrepancies.add(where + " `" + code + "`: реестр говорит `" + rows.get(0).kind()
                        + "` (в документе это `" + expectedKind + "`), документ — `"
                        + documentKind + "`");
            }
            if ("link".equals(documentKind)) {
                // TSP-2.2: a link is read out of the relations collection, and
                // the registry describes the card's FIELDS block.
                return;
            }
            // Every field the applicable rows name, not just one of them: a
            // code answered by different TFS fields in different types
            // (`estimation`, `dueDate`) is carried by a conditional entry per
            // type (MAP-19), and an entry left out would lose that type's value
            // in silence.
            Set<String> expectedFields = new LinkedHashSet<>(rows.stream().map(Row::nativeField)
                    .toList());
            expectedFields.addAll(compositeFields().getOrDefault(code, Set.of()));
            Set<String> addressed = addressedNativeFields(read.get(code));
            if (narrowedReads().containsKey(code)) {
                if (addressed.isEmpty() || !expectedFields.containsAll(addressed)) {
                    discrepancies.add(where + " `" + code + "` объявлен суженным, но документ"
                            + " адресует " + named(addressed) + ", а реестр — "
                            + named(expectedFields) + ": сужение — это подмножество, не замена");
                }
                if (addressed.equals(expectedFields)) {
                    discrepancies.add(where + " `" + code + "` числится суженным, а сужения нет:"
                            + " документ адресует всё, что называет реестр");
                }
            } else if (!addressed.equals(expectedFields)) {
                discrepancies.add(where + " `" + code + "`: реестр называет " + named(expectedFields)
                        + ", документ — " + named(addressed));
            }
        });

        Set<String> declared = names(canonFields);
        for (String code : declared) {
            if (applicable.containsKey(code) || linksDeclared().containsKey(code)) {
                continue;
            }
            discrepancies.add("документ несёт `" + code + "`, которому в реестре нет строки,"
                    + " применимой к типам выборки, и которого нет в перечне полей-связей");
        }

        // Both link lists, each under its own heading. They are not two
        // spellings of one thing: `linksDeclared()` is what the loop above
        // consults, `linksNotDeclared()` is what the document does not carry —
        // and printed under the other's heading the report sends a reader
        // looking for a field that is absent on purpose.
        assertThat(discrepancies)
                .as("состав документа — это состав реестра по строкам карточек выборки,"
                        + " а не подмножество, выбранное по удобству (TSP-2, TSP-20.1).%n"
                        + "Осознанно не объявлено:%n%s"
                        + "Связи вне реестра (расхождением не считаются):%n%s"
                        + "Связи, не объявленные намеренно (в документе их нет):%n%s"
                        + "Составные чтения:%n%sСуженные чтения:%n%s",
                        report(deliberateOmissions()), report(linksDeclared()),
                        report(linksNotDeclared()), report(compositeReads()),
                        report(narrowedReads()))
                .isEmpty();
    }

    @Test
    @DisplayName("TSP-2.4, TSP-20.1: every list is named with its reasons and shown in the report")
    void everyOmissionIsNamedWithItsReason() {
        assertThat(deliberateOmissions())
                .as("TSP-20.1: перечень незакрытых строк пуст — документ объявляет всё, что"
                        + " реестр относит к типам выборки, включая строки, чьего атрибута"
                        + " в «Сфере» пока не существует")
                .isEmpty();
        for (Map<String, String> list : List.of(linksNotDeclared(), compositeReads())) {
            assertThat(list)
                    .as("исключение ведётся перечнем, а не молчанием")
                    .isNotEmpty()
                    .allSatisfy((code, reason) -> assertThat(reason)
                            .as("обоснование для `%s`", code)
                            .isNotBlank());
        }
        assertThat(kindDifferingFromTheRegistry())
                .as("вид, объявленный иначе реестра, ведётся перечнем с обоснованием: без него"
                        + " расхождение видов читается как описка транскрипции")
                .allSatisfy((code, reason) -> assertThat(reason)
                        .as("обоснование для `%s`", code)
                        .isNotBlank());
        assertThat(linksDeclared())
                .as("и перечень полей-связей вне реестра — тоже, с одним отличием: пустым он"
                        + " быть вправе, но только вслух. Поток, чья карточка не объявляет"
                        + " ни `System.Parent`, ни связи любого другого рода, называет замер,"
                        + " из которого это следует (TSA-3); молчащий пустой перечень"
                        + " неотличим от забытого.%nЗамер:%n  %s",
                        noLinkFieldBecause().orElse("(не назван)"))
                .allSatisfy((code, reason) -> assertThat(reason)
                        .as("обоснование для `%s`", code)
                        .isNotBlank());
        if (noLinkFieldBecause().isEmpty()) {
            assertThat(linksDeclared())
                    .as("исключение ведётся перечнем, а не молчанием: поток, не назвавший ни"
                            + " перечня, ни замера, получил бы голое «Expecting map not to be"
                            + " empty» — сообщение, из которого не следует, что именно"
                            + " заполнить")
                    .isNotEmpty();
        } else {
            assertThat(noLinkFieldBecause().orElseThrow()).isNotBlank();
            assertThat(linksDeclared())
                    .as("замер «полей-связей нет» и объявленное поле-связь — два утверждения"
                            + " об одном составе, и оба сразу истинными быть не могут")
                    .isEmpty();
            // Против ДОКУМЕНТА, а не против перечня. `linksDeclared()` — это
            // связи, которым в реестре строки нет; поле `kind: link`, чья
            // строка в реестре есть и применима к карточкам выборки (как
            // `parent` у `Products`), в него не попадает вовсе: сверку состава
            // оно проходит как обычная строка, перечень остаётся пустым — и
            // замер «полей-связей в составе ноль» принимался бы за истину.
            assertThat(linkFieldsInDocument())
                    .as("замер «полей-связей в составе ноль» сверяется с составом обеих сторон,"
                            + " а не с перечнем исключений: поле-связь, у которого строка"
                            + " реестра ЕСТЬ, в перечень не попадает и оставило бы замер"
                            + " зелёным.%nЗамер:%n  %s", noLinkFieldBecause().orElseThrow())
                    .isEmpty();
        }

        ObjectNode canonFields = canonFields();
        assertThat(linksDeclared().keySet())
                .as("поле-связь, внесённое сюда, документ обязан объявлять — иначе это не"
                        + " исключение из сверки, а пропавшее поле")
                .allSatisfy(code -> assertThat(canonFields.has(code)).isTrue());
        assertThat(linksNotDeclared().keySet())
                .as("TSP-8.2, TSP-9.3: поле, объявленное здесь неотъявленным, изъято из"
                        + " документа, а не переименовано")
                .allSatisfy(code -> assertThat(canonFields.has(code)).isFalse());

        assertThat(narrowedReads())
                .as("сужение ведётся перечнем с обоснованием, как и всякое другое исключение."
                        + " Пустым оно быть вправе — суженное чтение есть факт одного документа,"
                        + " а не свойство пары систем, и требование непустоты заставило бы"
                        + " следующий поток выдумать запись, чтобы каркас позеленел")
                .allSatisfy((code, reason) -> assertThat(reason)
                        .as("обоснование сужения для `%s`", code)
                        .isNotBlank());

        String report = report(linksNotDeclared()) + report(compositeReads())
                + report(narrowedReads());
        assertThat(report)
                .as("TSP-2.4: перечень исключений виден в отчёте сверки, а не только в её коде")
                .contains(linksNotDeclared().keySet())
                .contains(compositeReads().keySet());
        // Перечень сужений может быть пуст, и тогда проверять в отчёте нечего:
        // AssertJ отказывается искать пустой набор, а не находит его молча.
        if (!narrowedReads().isEmpty()) {
            assertThat(report)
                    .as("TSP-2.4: и перечень сужений — тоже")
                    .contains(narrowedReads().keySet());
        }
    }

    @Test
    @DisplayName("TSP-3.2: a field the registry itself excludes is absent in every form")
    void aFieldTheRegistryItselfExcludesIsAbsentInEveryForm() {
        Set<String> excluded = fieldsTheRegistryExcludes();
        ObjectNode mappings = mappings();

        List<String> found = new ArrayList<>();
        for (String side : List.of("A", "B")) {
            ObjectNode sideMapping = (ObjectNode) mappings.get(side);
            for (String section : List.of("read", "write")) {
                JsonNode subtree = sideMapping.get(section);
                if (subtree == null) {
                    continue;
                }
                subtree.properties().forEach(entry -> {
                    // Every native name an entry names, a constant's anchor
                    // included — unlike the composition check above, which asks
                    // what an entry *reads from*. An excluded refname written as
                    // the anchor of a constant is in the document just the same,
                    // and the shape is not hypothetical: `read.priority` already
                    // anchors its constant on `System.Id`.
                    Set<String> named = namedNativeFields(entry.getValue());
                    excluded.stream()
                            .filter(named::contains)
                            .forEach(name -> found.add("сторона " + side + ", секция " + section
                                    + ", поле `" + entry.getKey() + "` адресует " + name));
                });
            }
        }

        assertThat(found)
                .as("счётчики связей и вложений, журнал изменений и производные атрибуты TFS"
                        + " приёмник вычисляет сам; поток, который их несёт, переносит вычисленное"
                        + " значение как своё.%nРеестр исключает: %s", excluded)
                .isEmpty();
    }

    /**
     * The refnames the registry's own preamble says it excludes.
     *
     * <p>Derived, and the derivation guards itself: the same paragraph states
     * how many fields it excludes, so a sentence that gained a name without
     * gaining a number — or the other way round — breaks here instead of
     * quietly shrinking the set this check searches for. A canonical field code
     * is not looked for at all: an excluded field has no registry row, so a
     * document declaring one is already a discrepancy of the composition check
     * above ("документ несёт `X`, которому в реестре нет строки").
     */
    private static Set<String> fieldsTheRegistryExcludes() {
        String paragraph = paragraphOpening(ShippedFlow.fieldRegistry(), EXCLUSION_PARAGRAPH_OPENING);
        Set<String> excluded = new LinkedHashSet<>(REFNAME.matcher(paragraph).results()
                .map(match -> match.group(1))
                .toList());

        java.util.regex.Matcher declared = EXCLUSION_COUNT.matcher(paragraph);
        assertThat(declared.find())
                .as("абзац исключённых полей больше не называет их числа — разбор ниже стал бы"
                        + " непроверяемым:%n%s", paragraph)
                .isTrue();
        assertThat(excluded)
                .as("реестр объявляет %s исключённых полей, а разобрано %s: перечень исключений,"
                        + " разошедшийся с абзацем, который его объявляет, сузил бы поиск молча",
                        declared.group(1), excluded.size())
                .hasSize(Integer.parseInt(declared.group(1)));
        return excluded;
    }

    /** One paragraph of a markdown document, by the text it opens with. */
    private static String paragraphOpening(String document, String opening) {
        List<String> lines = document.lines().toList();
        int start = -1;
        for (int at = 0; at < lines.size() && start < 0; at++) {
            if (lines.get(at).startsWith(opening)) {
                start = at;
            }
        }
        assertThat(start)
                .as("абзац, открывающийся «%s», в документе не найден — он переписан или"
                        + " перенесён, и разбор, написанный против него, молча нашёл бы пустоту",
                        opening)
                .isNotNegative();

        StringBuilder paragraph = new StringBuilder();
        for (String line : lines.subList(start, lines.size())) {
            if (line.isBlank()) {
                break;
            }
            paragraph.append(line).append(' ');
        }
        return paragraph.toString();
    }

    @Test
    @DisplayName("TSP-2.1, TSP-20: the README's composition figures are the registry's own counts")
    void theReadmeStatesTheCompositionTheRegistryActuallyHas() {
        Map<String, List<Row>> applicable = applicableRows();
        Map<String, Long> byKind = new LinkedHashMap<>();
        applicable.values().forEach(rows -> byKind.merge(rows.get(0).kind(), 1L, Long::sum));

        List<List<String>> stated = MarkdownTable.unquotedRowsUnder(
                readme(), "| `kind` реестра | кодов | вид в документе |");
        assertThat(stated)
                .as("таблица состава в README потока пуста или переписана — а без неё числа"
                        + " в нём снова становятся пересказом")
                .isNotEmpty();

        long total = 0;
        for (List<String> row : stated) {
            String kind = row.get(0);
            long codes = Long.parseLong(row.get(1));
            total += codes;
            assertThat(byKind.get(kind))
                    .as("README называет %s кодов вида `%s`; реестр даёт %s. Число, которое"
                            + " никто не сверяет, расходится с документом молча и читается"
                            + " как проверенное", codes, kind, byKind.get(kind))
                    .isEqualTo(codes);
            assertThat(row.get(2))
                    .as("и вид, которым код объявлен в документе, — тот же перевод, по которому"
                            + " идёт сверка состава; иначе README описывает другой документ")
                    .startsWith(DOCUMENT_KIND_OF.get(kind));
        }

        assertThat(total)
                .as("сумма по видам — это все коды реестра, применимые к карточкам выборки:"
                        + " строка, выпавшая из таблицы README, иначе просто не считалась бы")
                .isEqualTo(applicable.size());
        assertThat(total + linksDeclared().size())
                .as("а вместе с полями-связями вне реестра — ровно состав стороны TFS"
                        + " в документе")
                .isEqualTo(canonFields().size());
        assertThat(headlineFigureOf("канонических полей на стороне TFS"))
                .isEqualTo(canonFields().size());
        assertThat(headlineFigureOf("на стороне «Сферы»"))
                .as("и вторая заголовочная цифра README — состав стороны «Сферы»")
                .isEqualTo(((ObjectNode) mappings().get("A")).get("canonFields").size());
    }

    @Test
    @DisplayName("TSP-20.2: the list of attributes to create is the recipe it states, re-run")
    void theAttributeListIsTheDifferenceItSaysItIs() {
        Set<String> derived = new LinkedHashSet<>(applicableRows().keySet());
        derived.removeAll(codesTheAnalyticalTableNames());

        Optional<String> list = attributesToCreate();
        if (list.isEmpty()) {
            assertThat(derived)
                    .as("этот поток перечня заводимых атрибутов не несёт, и несёт по одной"
                            + " причине: сводная таблица называет каждый его код. Строка реестра,"
                            + " чьего атрибута она не знает, делает перечень нужным — и узнать"
                            + " об этом надо здесь, а не отказом `400`, роняющим создание целиком")
                    .isEmpty();
            return;
        }

        Map<String, List<String>> listed = new LinkedHashMap<>();
        MarkdownTable.unquotedRowsUnder(list.get(), ATTRIBUTES_HEADER)
                .forEach(row -> listed.put(row.get(0), row));

        assertThat(listed.keySet())
                .as("перечень заводимых атрибутов — это рецепт, записанный в самом файле:"
                        + " строки реестра, применимые к карточкам выборки, минус коды, которые"
                        + " называет сводная таблица. Несверяемый, он расходится в обе стороны"
                        + " и молча: переименованное поле оставляет строку про атрибут, который"
                        + " никто не заведёт, а добавленное — не оставляет строки вовсе, и проход"
                        + " обнаружения встречает его отказом `400`, роняющим создание целиком")
                .containsExactlyInAnyOrderElementsOf(derived);

        Map<String, List<Row>> applicable = applicableRows();
        assertThat(listed)
                .as("и каждая строка перечня несёт ссылочное имя TFS того кода, который"
                        + " называет: перечень, потерявший связь с полем, нечем исполнить")
                .allSatisfy((code, row) -> assertThat(row.get(1))
                        .as("ссылочное имя для `%s`", code)
                        .isEqualTo(applicable.get(code).get(0).nativeField()));

        java.util.regex.Matcher declared = ATTRIBUTE_COUNT.matcher(list.get());
        assertThat(declared.find())
                .as("файл больше не называет числа своих строк — цифра, на которую ссылаются"
                        + " README, CLAUDE.md и предусловия включения, перестала быть проверяемой")
                .isTrue();
        assertThat(listed)
                .as("файл объявляет %s строк, а несёт %s", declared.group(1), listed.size())
                .hasSize(Integer.parseInt(declared.group(1)));
    }

    /**
     * The «Сфера» attribute codes the analytical table names — the half of the
     * recipe that answers "which attributes exist".
     *
     * <p>A row may name several, the same way a registry row may
     * ({@code updateDate, workItemChangedDate}).
     */
    private static Set<String> codesTheAnalyticalTableNames() {
        Set<String> codes = new LinkedHashSet<>();
        MarkdownTable.unquotedRowsUnder(ShippedFlow.analyticalTable(), ANALYTICAL_HEADER)
                .forEach(row -> {
                    for (String code : row.get(1).split(",")) {
                        if (!code.isBlank()) {
                            codes.add(code.strip());
                        }
                    }
                });
        assertThat(codes)
                .as("сводная таблица разобрана в пустоту — тогда «атрибута нет в «Сфере»»"
                        + " стало бы истинным про каждое поле, и перечень заводимых атрибутов"
                        + " сверился бы сам с собой")
                .hasSizeGreaterThan(500);
        return codes;
    }

    /**
     * A figure the README states in bold, by the words that follow it.
     *
     * <p>The gap between the number and the subject admits no digit of its own.
     * The subject had to be softened to a stem — «полей» here, «поле» in the
     * other flow's README — and a lazy gap that could swallow a second number
     * would then let {@code **128 канонических полей на стороне TFS и 109 на
     * стороне «Сферы»**}, written as one bold block, answer both questions with
     * {@code 128}: the check would compare one side's composition against the
     * other side's figure and say nothing.
     */
    int headlineFigureOf(String subject) {
        java.util.regex.Matcher figure = Pattern
                .compile("\\*\\*(\\d+) [^*\\d]*?" + Pattern.quote(subject))
                .matcher(readme());
        assertThat(figure.find())
                .as("README потока больше не называет числа «%s» — заголовочная цифра, на"
                        + " которую ссылаются AGENTS.md и docs/, перестала быть проверяемой",
                        subject)
                .isTrue();
        return Integer.parseInt(figure.group(1));
    }

    @Test
    @DisplayName("TSP-18.2: the registry marks the three dictionary fields and no others")
    void theRegistryMarksExactlyTheThreeFieldsWhoseValuesNoCardDeclares() {
        Map<String, List<Row>> applicable = applicableRows();

        assertThat(applicable.values().stream().flatMap(List::stream)
                .filter(row -> "enum+".equals(row.kind())).map(Row::nativeField).toList())
                .as("вид `enum+` — про справочник, перечня которого карточка не объявляет:"
                        + " деревья путей и метки, и ничего сверх (D-P7)")
                .containsExactlyInAnyOrder(
                        "System.AreaPath", "System.IterationPath", "System.Tags");

        assertThat(List.of("status", "reason", "type"))
                .as("статус, причина и тип рабочего элемента левую половину получают из карточки"
                        + " машинно — это ровно то отличие, ради которого вид заведён")
                .allSatisfy(code -> assertThat(applicable.get(code))
                        .as("строка реестра для `%s`", code)
                        .isNotNull()
                        .singleElement()
                        .extracting(Row::kind)
                        .isEqualTo("enum"));
    }

    // ---------------------------------------------------------- the registry

    /**
     * One row of the field registry, in the columns this check reads.
     *
     * @param code one canonical field code — a registry row may carry several
     *             ({@code updatedBy, workItemChangedBy}), and each becomes an
     *             entry of its own, because the document declares each of them
     *             separately
     */
    record Row(String number, String code, String nativeField, String kind) {
    }

    /**
     * Every registry row applicable to the selection, grouped by canonical
     * field code — the main table and the read-only one together.
     *
     * <p><b>A code may have several rows, and that is not a duplicate.</b> One
     * «Сфера» attribute is answered by different TFS fields in different types
     * — {@code estimation} by {@code Effort} in one card and by
     * {@code OriginalEstimate} in another, {@code dueDate} by
     * {@code FinishDate} and {@code TargetDate} — and the document carries a
     * conditional entry per type for it (MAP-19). Collapsed to one row per
     * code, this check would accept a document that reads one of them and
     * silently loses the other type's value.
     */
    Map<String, List<Row>> applicableRows() {
        if (applicableRows != null) {
            return applicableRows;
        }
        List<Row> rows = new ArrayList<>();
        rows.addAll(parse(REGISTRY_HEADER, REGISTRY_ROWS, 0, 1, 2, 5, 6));
        rows.addAll(parse(READ_ONLY_HEADER, READ_ONLY_ROWS, -1, 0, 1, 4, 5));

        Map<String, List<Row>> applicable = new LinkedHashMap<>();
        for (Row row : rows) {
            applicable.computeIfAbsent(row.code(), ignored -> new ArrayList<>()).add(row);
        }
        applicableRows = applicable;
        return applicable;
    }

    /**
     * The kind the document must declare for a code, checking on the way that
     * the rows behind it agree: two rows of one code disagreeing on kind is a
     * registry defect, and picking either one would hide it.
     */
    private static String documentKindOf(List<Row> rows, String where) {
        Set<String> kinds = new LinkedHashSet<>(rows.stream().map(Row::kind).toList());
        assertThat(kinds)
                .as("%s объявляют один код разными видами — сверка приняла бы любой из них,"
                        + " и расхождение реестра осталось бы незамеченным", where)
                .hasSize(1);
        String documentKind = DOCUMENT_KIND_OF.get(rows.get(0).kind());
        assertThat(documentKind)
                .as("реестр объявил вид `%s`, которому в контракте маппинга нет соответствия — %s",
                        rows.get(0).kind(), where)
                .isNotNull();
        return documentKind;
    }

    private static String numbersOf(List<Row> rows) {
        return String.join(" и ", rows.stream().map(Row::number).toList());
    }

    /**
     * One table of the registry, addressed by column position.
     *
     * @param numberColumn the row-number column, or {@code -1} for the
     *                     read-only table, which has none — its rows are named
     *                     by the field instead
     */
    private List<Row> parse(String header, int expectedRows,
                            int numberColumn, int codeColumn, int nativeColumn,
                            int kindColumn, int typesColumn) {
        List<List<String>> rows = MarkdownTable.rowsUnder(ShippedFlow.fieldRegistry(), header);
        assertThat(rows)
                .as("в таблице реестра разобрано %s строк вместо %s: разбор оборвался, и"
                        + " неразобранные строки читались бы как отсутствующие",
                        rows.size(), expectedRows)
                .hasSize(expectedRows);

        List<Row> applicable = new ArrayList<>();
        for (List<String> cells : rows) {
            if (!coversSelection(cells.get(typesColumn))) {
                continue;
            }
            String number = numberColumn < 0 ? unquote(cells.get(codeColumn))
                    : cells.get(numberColumn);
            for (String code : unquote(cells.get(codeColumn)).split(",")) {
                applicable.add(new Row(number, code.strip(), unquote(cells.get(nativeColumn)),
                        unquote(cells.get(kindColumn)).strip()));
            }
        }
        return applicable;
    }

    /** Registry codes named by the type column, as backticked tokens. */
    private static final Pattern CARD_CODE = Pattern.compile("`([A-Z][A-Z_]*)`");

    private boolean coversSelection(String typesCell) {
        if (typesCell.contains(EVERY_CARD)) {
            return true;
        }
        return CARD_CODE.matcher(typesCell).results()
                .map(match -> match.group(1))
                .anyMatch(selectionCards()::contains);
    }

    private static String unquote(String cell) {
        return MarkdownTable.unquote(cell);
    }

    // ---------------------------------------------------------- the document

    ObjectNode mappings() {
        return (ObjectNode) document().get("selections").get(selection()).get("mappings");
    }

    /** Side B — TFS, whose native names are what the registry describes. */
    private ObjectNode externalSide() {
        return (ObjectNode) mappings().get("B");
    }

    ObjectNode canonFields() {
        return (ObjectNode) externalSide().get("canonFields");
    }

    /**
     * Every field the document declares {@code kind: link}, on either side,
     * named by the side it stands on.
     *
     * <p>Both sides, because the statement {@link #noLinkFieldBecause()} makes
     * is about the flow and not about one of its mappings: a link declared on
     * the «Сфера» side alone still gives the flow the one thing the measurement
     * says it has not got — a wait on an unresolved target.
     */
    List<String> linkFieldsInDocument() {
        List<String> links = new ArrayList<>();
        for (String side : List.of("A", "B")) {
            ObjectNode fields = (ObjectNode) mappings().get(side).get("canonFields");
            fields.properties().forEach(field -> {
                if ("link".equals(field.getValue().path("kind").asText())) {
                    links.add("сторона " + side + ", поле `" + field.getKey() + "`");
                }
            });
        }
        return links;
    }

    private ObjectNode readSection() {
        return (ObjectNode) externalSide().get("read");
    }

    /**
     * Every native field an entry actually reads from, over <em>all</em> of its
     * entries and in every spelling the mapping schema allows: the string
     * shortcut, {@code nativeField} on a conditional entry, and the
     * {@code nativeFields} list of a composite read.
     *
     * <p>All of them, not the first. A field may declare several conditional
     * entries (MAP-19), each with its own {@code nativeField}, and reading only
     * {@code entry[0]} would let a typo in the second and later ones through —
     * precisely the drift this check exists to catch.
     *
     * <p><b>An entry whose expression is a bare literal is not a read of its
     * native field</b> (TSP-9.2): a receiver-mandatory attribute the sender's
     * type has no field for is filled by a constant, and the {@code nativeField}
     * it names is an anchor for the entry rather than its source. Counting that
     * anchor as an address would either force the constant to name a field the
     * registry happens to expect, or make every constant a discrepancy.
     */
    private static Set<String> addressedNativeFields(JsonNode entry) {
        Set<String> names = new LinkedHashSet<>();
        if (entry == null) {
            return names;
        }
        if (entry.isTextual()) {
            names.add(entry.asText());
            return names;
        }
        for (JsonNode one : entry) {
            if (isConstant(one)) {
                continue;
            }
            if (one.hasNonNull("nativeField")) {
                names.add(one.get("nativeField").asText());
            }
            one.path("nativeFields").forEach(name -> names.add(name.asText()));
        }
        return names;
    }

    /**
     * Every native name an entry <em>names</em>, whether or not it reads from
     * it — the constant's anchor included.
     *
     * <p>The difference from {@link #addressedNativeFields} is the whole reason
     * both exist: composition asks what an entry takes its value from, and a
     * constant takes it from nowhere; the exclusion check asks what the document
     * writes down at all, and an excluded refname is in the document whether it
     * is read or merely anchored on.
     */
    private static Set<String> namedNativeFields(JsonNode entry) {
        Set<String> names = new LinkedHashSet<>();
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

    private static final Pattern BARE_LITERAL = Pattern.compile("^'[^']*'$");

    private static boolean isConstant(JsonNode entry) {
        return Optional.ofNullable(entry.get("expression"))
                .map(JsonNode::asText)
                .filter(expression -> BARE_LITERAL.matcher(expression.strip()).matches())
                .isPresent();
    }

    private static String named(Set<String> fields) {
        return fields.isEmpty() ? "—" : String.join(" + ", fields);
    }

    private static Set<String> names(JsonNode subtree) {
        Set<String> names = new LinkedHashSet<>();
        subtree.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static String report(Map<String, String> entries) {
        StringBuilder report = new StringBuilder();
        entries.forEach((code, reason) -> report.append("  `").append(code).append("` — ")
                .append(reason).append(System.lineSeparator()));
        return report.isEmpty() ? "  (перечень пуст)" + System.lineSeparator() : report.toString();
    }
}
