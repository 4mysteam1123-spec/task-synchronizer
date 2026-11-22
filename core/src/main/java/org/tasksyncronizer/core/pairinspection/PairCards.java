package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.tasksyncronizer.core.attachments.AttachmentRefRepository;
import org.tasksyncronizer.core.attachments.StoredAttachmentRef;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkOrigin;
import org.tasksyncronizer.core.operatorconsole.OperatorConsoleSections;
import org.tasksyncronizer.core.operatorconsole.RecordUrls;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.DeferredOperation;
import org.tasksyncronizer.core.pair.PairState;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;
import static org.tasksyncronizer.core.jooq.tables.Flow.FLOW;
import static org.tasksyncronizer.core.jooq.tables.LinkAttachment.LINK_ATTACHMENT;
import static org.tasksyncronizer.core.jooq.tables.PendingOperation.PENDING_OPERATION;

/**
 * Собирает карточку пары из хранимого (INSP-5 — INSP-7, INSP-11, INSP-12).
 *
 * <p>Ни одного обращения к внешней системе, и это видно по конструктору: сюда
 * не подаётся ни коннекторов, ни чего-либо, чем можно было бы сходить наружу.
 * Живое чтение — отдельное действие и отдельный класс (INSP-8), потому что
 * карточку открывают чаще всего именно тогда, когда одна из систем не отвечает.
 *
 * <p>Ничего не пишет и лока потока не берёт (INSP-14, D34): читать пары мимо
 * лока безопасно ровно потому, что записи нет.
 *
 * <p>Строка пары и её снапшот читаются <b>одним</b> запросом, потому что это
 * одна строка: {@code fields}, {@code field_hashes} и {@code canon_version}
 * лежат на {@code entity_pair}. Отдельного чтения через
 * {@code EntityPairSnapshotRepository} здесь нет намеренно — тот класс умеет
 * писать, а в этой способности не должно быть ничего, чем можно записать даже
 * по неосторожности.
 */
public final class PairCards {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DSLContext dsl;
    private final SyncIncidentRepository incidents;
    private final Clock clock;

    public PairCards(DSLContext dsl, SyncIncidentRepository incidents) {
        this(dsl, incidents, Clock.systemUTC());
    }

    public PairCards(DSLContext dsl, SyncIncidentRepository incidents, Clock clock) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Where a pair's re-read debts are read from (INSP-16, PAIR-26). */
    private final org.tasksyncronizer.core.pair.EntityPairRepository pairs =
            new org.tasksyncronizer.core.pair.EntityPairRepository();

    /** The journal of former numbers, read with the rest of the card (INSP-17). */
    private final org.tasksyncronizer.core.pair.FormerExternalIdRepository formerIds =
            new org.tasksyncronizer.core.pair.FormerExternalIdRepository();

    /** The carrier of attachment references, read with the rest of the card (INSP-15). */
    private final AttachmentRefRepository attachments = new AttachmentRefRepository();

    /**
     * What holds a pair's transfer back, as the card names it.
     *
     * <p>The transfer's own causes and no others: the size limit closes the row
     * instead of holding the pair, and every other capability's incident is
     * about something else entirely.
     */
    private static final java.util.Set<org.tasksyncronizer.core.operatorconsole.IncidentClassifier>
            HELD_BY = java.util.Set.of(
                    org.tasksyncronizer.core.operatorconsole.IncidentClassifier.ATTACHMENT_CONTENT_MISSING,
                    org.tasksyncronizer.core.operatorconsole.IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED);

    /** @return карточка пары, или пусто — пары нет; это не пустая карточка */
    public Optional<PairCard> of(UUID pairId) {
        Objects.requireNonNull(pairId, "pairId");
        return dsl.select(ENTITY_PAIR.ID, ENTITY_PAIR.FLOW_ID, ENTITY_PAIR.SELECTION,
                        ENTITY_PAIR.EXTERNAL_ID_A, ENTITY_PAIR.EXTERNAL_ID_B, ENTITY_PAIR.STATE,
                        ENTITY_PAIR.DEFERRED_FROM, ENTITY_PAIR.STATE_ENTERED_AT,
                        ENTITY_PAIR.SKIP_CONFIG_VERSION, ENTITY_PAIR.FIELDS, ENTITY_PAIR.LINKS,
                        ENTITY_PAIR.CANON_VERSION, FLOW.CONFIG, FLOW.CONFIG_VERSION, FLOW.STATE)
                .from(ENTITY_PAIR)
                .join(FLOW).on(FLOW.ID.eq(ENTITY_PAIR.FLOW_ID))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .fetchOptional()
                .map(this::toCard);
    }

    /**
     * Закрытые инциденты пары — то, что карточка подаёт числом и раскрывает по
     * требованию (INSP-12.1). Отдельным чтением по той же причине, по которой
     * оно число: пара с историей в сотню закрытых строк открывается так же
     * быстро, как пара без неё.
     */
    public List<SyncIncident> closedIncidentsOf(UUID pairId) {
        return incidents.closedForPair(dsl, pairId);
    }

    private PairCard toCard(Record row) {
        UUID pairId = row.get(ENTITY_PAIR.ID);
        UUID flowId = row.get(ENTITY_PAIR.FLOW_ID);
        PairState state = PairState.valueOf(row.get(ENTITY_PAIR.STATE));
        String deferredFrom = row.get(ENTITY_PAIR.DEFERRED_FROM);
        JsonNode document = documentOf(row.get(FLOW.CONFIG));
        RecordUrls urls = RecordUrls.from(document);
        List<SyncIncident> open = incidents.openForPair(dsl, pairId);
        // Желаемое состояние потока — из той же строки, что и его документ:
        // «будет переоценена ближайшим тактом» неверно у остановленного потока,
        // а вторым запросом это читалось бы уже из другого момента (INSP-6.2).
        boolean running = FlowState.ACTIVE.name().equals(row.get(FLOW.STATE));

        return new PairCard(
                pairId,
                flowId,
                row.get(ENTITY_PAIR.SELECTION),
                state,
                deferredFrom == null ? null : PairState.valueOf(deferredFrom),
                row.get(ENTITY_PAIR.STATE_ENTERED_AT).toInstant(),
                running,
                sideOf(SideLabel.A, row.get(ENTITY_PAIR.EXTERNAL_ID_A), urls, open),
                sideOf(SideLabel.B, row.get(ENTITY_PAIR.EXTERNAL_ID_B), urls, open),
                snapshotOf(row),
                waitsOf(pairId),
                owedLinksOf(pairId),
                // In the same answer as the rest of the card (INSP-5): a second
                // request about the same pair disagrees with the first exactly
                // when a tick runs between them.
                attachmentsOf(pairId, flowId),
                open,
                incidents.closedCountForPair(dsl, pairId),
                skipReevaluationOf(state, row, running),
                // Through the pair's repository, the one reader of those
                // columns: a second spelling of them would be a second place
                // the debt's meaning could drift (PAIR-26).
                pairs.rereadsOwed(dsl, pairId).entrySet().stream()
                        .map(owed -> new RereadOwed(owed.getKey(), owed.getValue(), running))
                        .toList(),
                state == PairState.PENDING
                        ? List.of(PendingReading.values())
                        : List.of(),
                formerIds.ofPair(dsl, pairId).stream()
                        .map(former -> new FormerNumber(former.side(), former.externalId(), former.at(), former.reason()))
                        .toList(),
                document.hasNonNull(OperatorConsoleSections.RECORD_URLS_KEY),
                clock.instant());
    }

    /**
     * Вложения пары по сторонам, со свединным различением трёх состояний
     * (INSP-15).
     *
     * <p>Сторонами, а не сведёнными в пары «это соответствует тому»:
     * соответствие вычисляется по хэшу и не хранится (LINK-28), так что
     * сведённый показ был бы вторым вычислением того, что вычисляет задание, —
     * и первым, которое разойдётся с ним молча.
     */
    private List<CardAttachment> attachmentsOf(UUID pairId, UUID flowId) {
        List<StoredAttachmentRef> rows = attachments.ofPair(dsl, pairId);
        if (rows.isEmpty()) {
            return List.of();
        }
        return CardAttachment.of(rows, incidents.pairsWithAnUndecidedIncident(dsl, flowId, HELD_BY));
    }

    /**
     * Адрес рисуется по <b>текущему</b> документу; замороженный в инциденте
     * показывается только когда отличается (INSP-11).
     *
     * <p>Строка инцидента хранит адреса колонками, отрисованными при поднятии:
     * пересчёт на чтении вернул бы поиск, ради избегания которого она
     * денормализована (D67). Показать обе ссылки без объяснения значит отправить
     * оператора по той, что выше; показать только замороженную — отнять адрес у
     * здоровой пары, а это половина смысла карточки.
     */
    private static InspectedSide sideOf(
            SideLabel side, String externalId, RecordUrls urls, List<SyncIncident> open) {

        String current = urls.of(side, externalId);
        String frozen = open.stream()
                .map(incident -> side == SideLabel.A ? incident.urlA() : incident.urlB())
                .filter(Objects::nonNull)
                .filter(stored -> !stored.equals(current))
                .findFirst()
                .orElse(null);
        return new InspectedSide(side, externalId, current, frozen);
    }

    private static StoredSnapshot snapshotOf(Record row) {
        Map<String, JsonNode> fields = new LinkedHashMap<>();
        JSONB stored = row.get(ENTITY_PAIR.FIELDS);
        if (stored != null) {
            readTree(stored.data()).properties()
                    .forEach(field -> fields.put(field.getKey(), field.getValue()));
        }
        return new StoredSnapshot(row.get(ENTITY_PAIR.CANON_VERSION), fields, linksOf(row));
    }

    /**
     * Незакрытые ожидания пары, старейшее первым — тот же порядок, в котором их
     * читает истечение TTL, чтобы «чего ждём дольше всего» стояло сверху.
     *
     * <p>Читается тем же условием, что и {@code PendingOperations}: незакрытое —
     * это ни разрешённое, ни брошенное, ни снятое. Три эти окончания не одно и
     * то же (V10, V29), и ожидание, брошенное по TTL или снятое новым чтением
     * связей, показанное как действующее, читалось бы как «ещё подождёт» —
     * притом что снятое {@code DetectedChangeApplier} заводит штатно, на каждом
     * переносе изменения связи, а не в углу.
     */
    private List<DeferredOperation> waitsOf(UUID pairId) {
        List<DeferredOperation> waits = new ArrayList<>();
        for (Record row : dsl.select(PENDING_OPERATION.ID, PENDING_OPERATION.PAIR_ID,
                        PENDING_OPERATION.DEPENDENCY, PENDING_OPERATION.RECORDED_AT)
                .from(PENDING_OPERATION)
                .where(PENDING_OPERATION.PAIR_ID.eq(pairId))
                .and(PENDING_OPERATION.RESOLVED_AT.isNull())
                .and(PENDING_OPERATION.ABANDONED_AT.isNull())
                .and(PENDING_OPERATION.WITHDRAWN_AT.isNull())
                .orderBy(PENDING_OPERATION.RECORDED_AT)) {

            waits.add(new DeferredOperation(row.get(PENDING_OPERATION.ID),
                    row.get(PENDING_OPERATION.PAIR_ID), row.get(PENDING_OPERATION.DEPENDENCY),
                    row.get(PENDING_OPERATION.RECORDED_AT).toInstant()));
        }
        return waits;
    }

    /**
     * Канонические связи пары — последнее взаимно согласованное состояние
     * (CANON-10).
     *
     * <p>{@code NULL} колонки означает «ещё не записаны», и это не пустой
     * набор: показанные пустым, они сказали бы оператору, что у записи связей
     * нет, тогда как на самом деле платформа про них ещё ничего не знает
     * (INSP-5.3).
     */
    private static SnapshotLinks linksOf(Record row) {
        JSONB stored = row.get(ENTITY_PAIR.LINKS);
        if (stored == null) {
            return SnapshotLinks.notWritten();
        }
        Map<String, List<UUID>> targets = new LinkedHashMap<>();
        readTree(stored.data()).properties().forEach(field -> {
            List<UUID> pairs = new ArrayList<>();
            field.getValue().forEach(target -> pairs.add(UUID.fromString(target.asText())));
            targets.put(field.getKey(), pairs);
        });
        return SnapshotLinks.of(targets);
    }

    /**
     * Что паре причитается по связям — <b>каждая</b> незакрытая строка носителя
     * (LINK-24).
     *
     * <p>Строк у пары может быть больше одной: загрузка, не давшая создаваемой
     * записи её связей, и перенос изменения связи на уже спаренную запись
     * заводят свои, и разбирают их разные такты. Свёрнутые в одну, они
     * показали бы оператору половину того, что паре причитается, и не сказали
     * бы, которую.
     */
    private List<CardLinks> owedLinksOf(UUID pairId) {
        List<CardLinks> owed = new ArrayList<>();
        for (Record row : dsl.select(LINK_ATTACHMENT.SOURCE_SIDE, LINK_ATTACHMENT.ORIGIN,
                        LINK_ATTACHMENT.LINKS)
                .from(LINK_ATTACHMENT)
                .where(LINK_ATTACHMENT.PAIR_ID.eq(pairId))
                .and(LINK_ATTACHMENT.ATTACHED_AT.isNull())
                .orderBy(LINK_ATTACHMENT.ORIGIN)) {

            owed.add(new CardLinks(
                    SideLabel.valueOf(row.get(LINK_ATTACHMENT.SOURCE_SIDE)),
                    LinkOrigin.valueOf(row.get(LINK_ATTACHMENT.ORIGIN)),
                    linkTargets(row.get(LINK_ATTACHMENT.LINKS))));
        }
        return owed;
    }

    private static Map<String, List<String>> linkTargets(JSONB stored) {
        Map<String, List<String>> links = new LinkedHashMap<>();
        readTree(stored.data()).properties().forEach(field -> {
            List<String> targets = new ArrayList<>();
            field.getValue().forEach(target -> targets.add(target.asText()));
            links.put(field.getKey(), targets);
        });
        return links;
    }

    private static SkipReevaluation skipReevaluationOf(
            PairState state, Record row, boolean running) {

        Long suppressedUnder = row.get(ENTITY_PAIR.SKIP_CONFIG_VERSION);
        if (state != PairState.SKIPPED || suppressedUnder == null) {
            return null;
        }
        return new SkipReevaluation(suppressedUnder, row.get(FLOW.CONFIG_VERSION), running);
    }

    private static JsonNode documentOf(JSONB config) {
        return config == null ? MAPPER.createObjectNode() : readTree(config.data());
    }

    private static JsonNode readTree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
