package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What {@link FieldCoverageTest} needs to know about the flow over the
 * {@code KAVKIS} team project (TSK-2).
 *
 * <p>The checks are the base class's, unchanged — that is what "наследует
 * решения `Products`" means when it is spelled out in code rather than in a
 * document (TSK-1). What differs between the two flows is here and nowhere
 * else: which cards the selection covers, and the lists of exceptions.
 *
 * <p><b>The selection is taken by registry code, never by TFS type name</b>
 * (TSK-2.1). Four of this project's six types — {@code Task}, {@code Bug},
 * {@code Issue}, {@code Feature} — are described by cards of the neighbouring
 * team projects under the same TFS names, so a selection taken by name would
 * pull in {@code MONO_*} and {@code ALM_ISS} rows and this check would report
 * them as genuine.
 */
class KavkisFieldCoverageTest extends FieldCoverageTest {

    /** The registry codes of the six cards of the {@code KAVKIS} project. */
    private static final Set<String> SELECTION_CARDS =
            Set.of("REQ", "CHR", "KAV_TSK", "KAV_BUG", "KAV_ISS", "KAV_FTR");

    /**
     * Rows the document deliberately does not carry, and why.
     *
     * <p>Empty is the intended state (TSP-20.1, inherited): the document
     * declares every applicable row, including those whose «Сфера» attribute
     * does not exist yet — the first run against a real «Сфера» is a discovery
     * pass, not an enabling.
     */
    private static final Map<String, String> DELIBERATE_OMISSIONS = Map.of();

    /**
     * Native fields a read legitimately draws on beyond the one its registry
     * row names, and why.
     *
     * <p>All four are the <em>pair's</em> key and not this flow's (TSK-7,
     * TSMR-6). The connector pair's dictionary knows no team project and no
     * flow: a row is addressed by the canonical code and the native half the
     * read expression assembled, so a key built here differently from the one
     * {@code Products} and {@code Monorepo} build would keep a second,
     * disjoint set of rows under the same address — no refusal, no complaint,
     * and twice the filling for an operator who is not told.
     *
     * <p>What makes that concrete for this project: four of its six native type
     * names — {@code Task}, {@code Bug}, {@code Issue}, {@code Feature} — are
     * also declared by the neighbouring projects' cards, so {@code Task/Active}
     * written from {@code Monorepo} is the row this flow reads. A project
     * discriminator would split that one row in two carrying one canonical
     * value, which ENM-3 refuses just as it refuses two rows sharing a native
     * half.
     */
    private static final Map<String, String> COMPOSITE_READS = Map.of(
            "status", "TSP-4, TSK-7: ключ статуса составной, «тип/статус», потому что одна"
                    + " и та же строка статуса у разных типов означает разное — выражение"
                    + " чтения берёт `System.WorkItemType` вместе с `System.State`",
            "reason", "TSMR-6, TSK-7: причина объявляется рабочим процессом карточки, то есть"
                    + " принадлежит типу так же, как статус; голый ключ свёл бы причины разных"
                    + " типов в одну строку справочника пары",
            "issueType", "TSMR-6, TSK-7: под этим кодом пара ведёт больше одного перечня"
                    + " значений, и соседний поток читает его ключом с типом — голый ключ"
                    + " здесь завёл бы под тем же адресом второй, непересекающийся набор строк",
            "product", "TSMR-6, TSK-7: то же самое и по той же причине — справочник"
                    + " принадлежит паре коннекторов, а не потоку");

    /**
     * Codes whose read addresses fewer native fields than their registry rows
     * name, and why.
     *
     * <p>One: {@code requirementType}. Two rows name it for {@code REQ} —
     * {@code KL.RequestType} (shared with the code {@code requestType}) and
     * {@code Microsoft.VSTS.CMMI.RequirementType}. The document reads the second,
     * because that is what the analytical table decided for «Требование», and
     * the first is carried by {@code requestType} in the same document: it is
     * not read under this code, and it is not lost either.
     */
    private static final Map<String, String> NARROWED_READS = Map.of(
            "requirementType", "строки 468 и 646 называют один код двумя полями у одного"
                    + " и того же типа `REQ`: читается штатный справочник TFS"
                    + " (`Microsoft.VSTS.CMMI.RequirementType`), а `KL.RequestType` несёт код"
                    + " `requestType` того же документа — поле не теряется, а не читается"
                    + " под этим кодом");

    @Override
    Set<String> selectionCards() {
        return SELECTION_CARDS;
    }

    @Override
    ObjectNode readDocument() {
        return ShippedFlow.kavkisDocument();
    }

    @Override
    String selection() {
        return ShippedFlow.KAVKIS_SELECTION;
    }

    @Override
    String readReadme() {
        return ShippedFlow.kavkisReadme();
    }

    @Override
    Optional<String> attributesToCreate() {
        return Optional.of(ShippedFlow.kavkisAttributesToCreate());
    }

    @Override
    Map<String, String> deliberateOmissions() {
        return DELIBERATE_OMISSIONS;
    }

    @Override
    Map<String, String> compositeReads() {
        return COMPOSITE_READS;
    }

    @Override
    Map<String, String> narrowedReads() {
        return NARROWED_READS;
    }
}
