package org.tasksyncronizer.core.pairinspection;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;

import org.tasksyncronizer.core.pair.FormerExternalId;
import org.tasksyncronizer.core.pair.FormerExternalIdRepository;

import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Поиск пары по идентификатору записи — по всему развёртыванию (INSP-1).
 *
 * <p><b>Без потока на входе, и это весь смысл.</b> Все пути разбора —
 * {@code /flows/{flowId}/…}, то есть спрашивают ровно то, чего оператор не
 * знает: над одной парой систем развёрнуто несколько потоков по командным
 * проектам, и «в каком потоке эта запись» — тот вопрос, ради которого поиск
 * заводится.
 *
 * <p>Опирается на собственные индексы {@code entity_pair (external_id_a)} и
 * {@code (external_id_b)} (V24): существующие — {@code (flow_id, external_id_x)}
 * (V12), и идентификатор их не префиксует. Перебор потоков в цикле — то же
 * полное чтение, только записанное там, где его не видно как полное чтение.
 *
 * <p>Лока потока не берёт (D34, INSP-14): здесь нет ни одной записи, а лок
 * держится всю длительность задания — поиск вставал бы в очередь за работающим
 * тактом ровно тогда, когда его открывают чаще всего.
 */
public final class PairSearch {

    private final DSLContext dsl;
    private final SyncIncidentRepository incidents;
    private final Clock clock;
    private final FormerExternalIdRepository formerIds = new FormerExternalIdRepository();

    public PairSearch(DSLContext dsl, SyncIncidentRepository incidents) {
        this(dsl, incidents, Clock.systemUTC());
    }

    public PairSearch(DSLContext dsl, SyncIncidentRepository incidents, Clock clock) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Пары и открытые инциденты, называющие {@code identifier} на любой из двух
     * сторон.
     *
     * <p>Несколько попаданий — нормальный ответ, а не неоднозначность:
     * {@code MATCH_AMBIGUOUS} это отказ внутри <em>одного</em> потока, где
     * идентификатор выбрал больше одной пары и связь не написана. «`42`
     * нашлось в трёх потоках» правильно, потому что две системы нумеруют
     * независимо (INSP-2).
     */
    public PairSearchResult byIdentifier(String identifier) {
        Objects.requireNonNull(identifier, "identifier");
        String wanted = identifier.strip();
        if (wanted.isEmpty()) {
            // Пустая строка совпала бы ни с чем и стоила бы двух чтений по
            // самым большим таблицам развёртывания; отвечать на неё нечем,
            // и отказом это тоже не является — оператор ещё не ввёл вопрос.
            //
            // Охват при этом пуст, и это не мелочь оформления: INSP-2 требует
            // называть, где искали, ровно затем, чтобы «не нашлось» нельзя было
            // прочитать шире, чем оно есть. Названный охват при несделанном
            // чтении — то самое утверждение о всём развёртывании, которого
            // требование избегает, только выданное с обратным знаком.
            return new PairSearchResult(wanted, List.of(), List.of(), Set.of(), Set.of(),
                    clock.instant());
        }
        return new PairSearchResult(wanted, pairsNaming(wanted), incidentsNaming(wanted),
                EnumSet.allOf(SearchedIn.class), EnumSet.allOf(SearchLimitation.class),
                clock.instant());
    }

    /** Строки — общим запросом обоих поисков; метки совпавших сторон — здесь. */
    private List<PairMatch> pairsNaming(String identifier) {
        List<FormerExternalId> formerly = formerIds.naming(dsl, identifier);
        List<PairMatch> matches = new ArrayList<>();
        for (PairsNamingIdentifier.Row row : PairsNamingIdentifier.fetch(dsl, identifier)) {
            List<SideLabel> sides = new ArrayList<>(2);
            if (identifier.equals(row.externalIdA())) {
                sides.add(SideLabel.A);
            }
            if (identifier.equals(row.externalIdB())) {
                sides.add(SideLabel.B);
            }
            matches.add(new PairMatch(row.pairId(), row.flowId(), row.selection(), sides,
                    formerlyOn(row.pairId(), formerly), row.externalIdA(), row.externalIdB(), row.state()));
        }
        // Пары, найденные только по прежнему номеру (INSP-17), — после тех, что
        // называют его сейчас: пара, которой уже нет (надгробие вычищено, журнал
        // остался, RST-6.2), не находится — показать нечего.
        java.util.Set<UUID> found = new java.util.HashSet<>();
        matches.forEach(match -> found.add(match.pairId()));
        java.util.Set<UUID> onlyFormerly = new java.util.LinkedHashSet<>();
        formerly.forEach(row -> {
            if (!found.contains(row.pairId())) {
                onlyFormerly.add(row.pairId());
            }
        });
        for (PairsNamingIdentifier.Row row : PairsNamingIdentifier.fetchByIds(dsl, onlyFormerly)) {
            matches.add(new PairMatch(row.pairId(), row.flowId(), row.selection(), List.of(),
                    formerlyOn(row.pairId(), formerly), row.externalIdA(), row.externalIdB(), row.state()));
        }
        return matches;
    }

    private static List<SideLabel> formerlyOn(UUID pairId, List<FormerExternalId> formerly) {
        return formerly.stream()
                .filter(row -> row.pairId().equals(pairId))
                .map(FormerExternalId::side)
                .distinct()
                .sorted()
                .toList();
    }

    /**
     * Через хранилище инцидентов, а не своим запросом: словарь того, что
     * считать открытым, один (OPS-1), и второй его читатель со своим условием
     * разошёлся бы с первым на первой же правке.
     */
    private List<SyncIncident> incidentsNaming(String identifier) {
        return incidents.openByExternalId(dsl, identifier);
    }
}
