package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What {@link FieldCoverageTest} needs to know about the flow over the
 * {@code ALM-Support} team project (TSA-2).
 *
 * <p>The checks are the base class's, unchanged — that is what "наследует
 * решения отгруженных потоков пары" means when it is spelled out in code rather
 * than in a document (TSA-1). What differs between the flows is here and nowhere
 * else: which cards the selection covers, and the lists of exceptions.
 *
 * <p><b>The selection is taken by registry code, never by TFS type name</b>
 * (TSA-2.1). This project's single type is named {@code Issue}, and so are the
 * types of the cards {@code kav_issue.xml} and {@code mono_issue.xml}: a
 * selection taken by name would pull in {@code KAV_ISS} and {@code MONO_ISS}
 * rows and this check would report them as genuine, because a discrepancy to it
 * is a <em>missing</em> entry.
 */
class AlmFieldCoverageTest extends FieldCoverageTest {

    /** The registry code of the one card of the {@code ALM-Support} project. */
    private static final Set<String> SELECTION_CARDS = Set.of("ALM_ISS");

    /**
     * Rows the document deliberately does not carry, and why.
     *
     * <p>Empty is the intended state (TSP-20.1, inherited through TSA-1): the
     * document declares every applicable row, including those whose «Сфера»
     * attribute does not exist yet — the first run against a real «Сфера» is a
     * discovery pass, not an enabling.
     */
    private static final Map<String, String> DELIBERATE_OMISSIONS = Map.of();

    /**
     * Link fields the document declares that no registry row names: none, and
     * the measurement is in {@link #noLinkFieldBecause()} beside it.
     */
    private static final Map<String, String> LINKS_DECLARED = Map.of();

    /**
     * Link fields <em>this</em> flow deliberately does not declare, added to
     * the two the pair already carries rather than rewritten beside them:
     * {@code externalLinks} and {@code testedBy} are the base class's reasons
     * and belong in one place (TSMR-2.1).
     *
     * <p>{@code parent} is here and not among the omissions on purpose. The
     * registry does have a row for {@code System.Parent}, but its type column
     * does not name this card, so there is nothing for this flow to be excepted
     * from — and it is exactly the measurement TSA-3 rests on, which would
     * otherwise be recorded nowhere in the checks.
     */
    private static final Map<String, String> LINKS_NOT_DECLARED_HERE = Map.of(
            "parent", "TSA-3: карточка `alm-support_issue.xml` не объявляет `System.Parent` —"
                    + " строки реестра для родительской связи у этого типа нет вовсе",
            "relatedTasks", "TSA-3: связанных задач у этого потока нет: связи собираются"
                    + " из коллекции связей рабочего элемента, а поле-цель для них не объявлено"
                    + " ни одно, и объявлять связь ради полноты значило бы завести ожидание"
                    + " цели там, где целей не бывает");

    /**
     * Native fields a read legitimately draws on beyond the one its registry row
     * names, and why.
     *
     * <p>All four are the <b>pair's</b> key and not this flow's (TSA-4, TSK-7,
     * TSMR-6), and here the argument that produced the key has no subject at
     * all: the selection holds one type, so no two types of it can disagree
     * about what a status string means. What decides is that the dictionary
     * belongs to the pair of connectors and its address carries neither flow nor
     * selection (D136, D137) — a flow building the key differently from its
     * neighbours would keep a second, disjoint set of rows under the same
     * address, with no refusal and no complaint.
     *
     * <p>What makes that concrete here: this project's one native type name,
     * {@code Issue}, is also declared by two neighbouring projects' cards, so
     * {@code Issue/Active} written from {@code KAVKIS} is the row this flow
     * reads. That is what the shared dictionary is for and not a collision — a
     * project discriminator would split that one row in two carrying one
     * canonical value, which ENM-3 refuses just as it refuses two rows sharing a
     * native half.
     */
    private static final Map<String, String> COMPOSITE_READS = Map.of(
            "status", "TSA-4, TSK-7: ключ статуса составной, «тип/статус», потому что его форма"
                    + " принадлежит паре коннекторов, а не потоку — выражение чтения берёт"
                    + " `System.WorkItemType` вместе с `System.State`, как и у трёх соседей",
            "reason", "TSA-4, TSMR-6: причина объявляется рабочим процессом карточки, то есть"
                    + " принадлежит типу так же, как статус; голый ключ свёл бы причины разных"
                    + " типов пары в одну строку справочника",
            "issueType", "TSA-4, TSMR-6: под этим кодом пара ведёт больше одного перечня"
                    + " значений — у этого типа их пять, у соседних девять из глобального"
                    + " списка, — и соседние потоки читают его ключом с типом",
            "product", "TSA-4, TSK-7: то же самое и по той же причине — справочник принадлежит"
                    + " паре коннекторов, а не потоку");

    /**
     * Codes whose read addresses fewer native fields than their registry rows
     * name, and why.
     *
     * <p>One: {@code estimation}. Two rows name it for {@code ALM_ISS} —
     * {@code Microsoft.VSTS.Scheduling.OriginalEstimate} (shared with the code
     * {@code originalEstimate}) and {@code Microsoft.VSTS.Scheduling.StoryPoints}
     * (shared with {@code storyPoints}).
     *
     * <p><b>Two rows naming one code for one card is not new, and the narrowing
     * is not either — what is new is that it is visible.</b> Rows 678, 680, 682
     * and 684 name {@code estimation} for {@code USR} three times over and for
     * {@code MONO_TSK}, {@code MONO_BUG}, {@code MONO_FTR}, {@code REQ} and
     * {@code SRV} twice each, and every neighbouring flow picks one field and
     * drops the rest: {@code Monorepo} reads {@code Size} for
     * {@code User Story} and {@code StoryPoints} for {@code Task}/{@code Bug},
     * {@code KAVKIS} reads {@code Size} for {@code Requirement},
     * {@code Products} reads {@code Effort} for {@code Service}. None of that
     * is recorded anywhere, because this check compares <em>unions</em> — every
     * native field the applicable rows name against every native field the read
     * addresses — and a branch per work item type covers the union while each
     * single card still reads one field of two. The narrowing inside a card is
     * invisible to it: no discrepancy, and no entry here.
     *
     * <p>This selection holds one card, so the union <em>is</em> the card.
     * There is nothing to branch on, the choice shows up as a discrepancy, and
     * it has to be declared with its reason — which is the only reason this
     * flow's narrowing is written down and its neighbours' is not. Making the
     * check per-card would surface theirs too; that is a change to the shared
     * harness's contract and to three other flows' declarations, and it belongs
     * to its own change rather than to this flow.
     *
     * <p>Chosen: {@code OriginalEstimate}, which is what the neighbouring
     * {@code KAVKIS} flow reads under this code for its own {@code Issue} card,
     * and what the analytical table attaches {@code estimation} to for the
     * widest set of types. {@code StoryPoints} is not lost — it is carried by
     * {@code storyPoints} in this same document — and it is the poorer choice
     * for {@code estimation} besides: the card fills it from
     * {@code Severity} by four {@code COPY} rules, so its value is a severity
     * rank rather than an estimate.
     */
    private static final Map<String, String> NARROWED_READS = Map.of(
            "estimation", "строки 680 и 684 называют один код двумя полями у одной и той же"
                    + " карточки `ALM_ISS`; в выборке карточка одна, поэтому ветвиться по типу,"
                    + " как это делают три соседних потока, не по чему, и сужение перестаёт быть"
                    + " невидимым для сверки объединений. Читается"
                    + " `Microsoft.VSTS.Scheduling.OriginalEstimate` — то же поле,"
                    + " что читает под этим кодом соседний поток `KAVKIS` для своей карточки"
                    + " `Issue`, — а `Microsoft.VSTS.Scheduling.StoryPoints` несёт код"
                    + " `storyPoints` того же документа: поле не теряется, а не читается"
                    + " под этим кодом");

    @Override
    Set<String> selectionCards() {
        return SELECTION_CARDS;
    }

    @Override
    ObjectNode readDocument() {
        return ShippedFlow.almDocument();
    }

    @Override
    String selection() {
        return ShippedFlow.ALM_SELECTION;
    }

    @Override
    String readReadme() {
        return ShippedFlow.almReadme();
    }

    @Override
    Optional<String> attributesToCreate() {
        return Optional.of(ShippedFlow.almAttributesToCreate());
    }

    @Override
    Map<String, String> deliberateOmissions() {
        return DELIBERATE_OMISSIONS;
    }

    @Override
    Map<String, String> linksDeclared() {
        return LINKS_DECLARED;
    }

    @Override
    Optional<String> noLinkFieldBecause() {
        return Optional.of("TSA-3: карточка `alm-support_issue.xml` не объявляет `System.Parent`,"
                + " и полей вида `link` в составе ноль — ни родительской связи, ни связанных"
                + " задач у этого типа не существует. Отсюда же следует, что у этого потока"
                + " нет единственного механизма, уводящего пару в ошибочное состояние"
                + " по истечении срока отложенной работы; это свойство состава,"
                + " а не доказательство надёжности потока");
    }

    @Override
    Map<String, String> linksNotDeclared() {
        Map<String, String> links = new LinkedHashMap<>(super.linksNotDeclared());
        links.putAll(LINKS_NOT_DECLARED_HERE);
        return links;
    }

    @Override
    Map<String, String> compositeReads() {
        return COMPOSITE_READS;
    }

    @Override
    Map<String, String> narrowedReads() {
        return NARROWED_READS;
    }

    /**
     * The README's headline figure for person-fields is the document's own
     * count, and not a count of registry rows.
     *
     * <p>The two differ here by exactly one and it is the kind of gap nothing
     * else reports: the card gives ten registry rows of kind {@code user}, but
     * row 692 carries two codes ({@code updatedBy}, {@code workItemChangedBy}),
     * so the document declares eleven. The composition table a few lines above
     * that figure says {@code user | 11} and is checked by
     * {@link #theReadmeStatesTheCompositionTheRegistryActuallyHas()}; the prose
     * beside it said ten, and the number it feeds is the size of the flow's
     * bet on the identity registry — how many fields every record loses while
     * that registry is empty (D-P9). Understated, it understates the enabling
     * precondition.
     */
    @Test
    @DisplayName("TSA-2: the README's person-field figure is the document's own count")
    void theReadmeCountsThePersonFieldsTheDocumentActuallyDeclares() {
        long declared = canonFields().properties().stream()
                .filter(field -> "user".equals(field.getValue().path("kind").asText()))
                .count();

        assertThat(headlineFigureOf("полей-людей"))
                .as("ставка потока на реестр удостоверений — это число полей `user` В ДОКУМЕНТЕ:"
                        + " строк реестра вида `user` у карточки десять, но одна из них несёт два"
                        + " кода, и при пустом реестре политика инцидента срабатывает %s раз"
                        + " на каждой записи, а не десять", declared)
                .isEqualTo((int) declared);
    }
}
