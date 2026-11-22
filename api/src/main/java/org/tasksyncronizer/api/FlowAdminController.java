package org.tasksyncronizer.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.core.flowadmin.FlowAdminOutcome;
import org.tasksyncronizer.core.flowadmin.FlowLifecycleService;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowSummary;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * HTTP-поверхность жизненного цикла потока (FAPI-1): завести, настроить,
 * запустить, остановить, прочитать, удалить — в работающем развёртывании, без
 * перезапуска и без прямых запросов к базе данных.
 *
 * <p><b>Единственный путь, которым конфигурационный документ попадает в
 * поток.</b> Документы потоков не подхватываются с диска — ни при старте, ни
 * когда-либо ещё (FAPI-1.2): «положить файл и перезапустить» не работает и
 * никогда не работало.
 *
 * <p>Транспорт и ничего кроме: решения о жизненном цикле принимает
 * {@link FlowLifecycleService}, а здесь они отображаются в коды ответа. Ровно
 * поэтому все свойства жизненного цикла проверяются без поднятого веб-слоя, а
 * эти пути — тем, что через них проходит запрос.
 */
@RestController
@RequestMapping(FlowAdminController.FLOWS)
public class FlowAdminController {

    static final String FLOWS = "/api/admin/flows";

    /**
     * Версия конфигурации — заголовком, а не полем в теле: тело ответа на
     * чтение конфигурации есть сам документ, без обрамления (Р5), иначе
     * «документ потока» и «тело запроса» разошлись бы на два представления
     * одного, и файл в репозитории перестал бы быть тем, что отправляется.
     *
     * <p>Не {@code ETag}: у него есть семантика условных запросов
     * ({@code If-Match}), которой эта поверхность намеренно не поддерживает —
     * предусловие версии не входит в контракт запроса (FAPI-7). Заголовок,
     * обещающий условный запрос, которого нет, хуже отсутствующего.
     */
    static final String CONFIG_VERSION_HEADER = "X-Flow-Config-Version";

    /**
     * Описание тела для машиночитаемого контракта (FAPI-12.1).
     *
     * <p>Тело этих путей читается как {@link String}, а не как {@link JsonNode},
     * — строгому разбору нужен исходный текст (FAPI-14), — но схему springdoc
     * выводит из типа параметра и объявил бы документ потока строкой. Клиент,
     * порождённый по такому контракту, отправлял бы документ строкой JSON
     * ({@code "{\"sides\": ...}"}) и получал бы отказ, поэтому схема здесь
     * записана руками и от способа чтения тела не зависит.
     */
    static final String DOCUMENT_BODY =
            "The flow's configuration document itself, with no enclosing structure";

    /**
     * Описание тела переименования для машиночитаемого контракта (FAPI-12.1).
     *
     * <p>Тело читается как {@link JsonNode} — «ключа нет» и «ключ есть со
     * значением null» обязаны различаться, а запись их складывает, — но схему
     * springdoc вывел бы из типа параметра и объявил бы тело произвольным
     * объектом. Форму объявляет {@link FlowNameChange}, и она остаётся здесь
     * ровно для этого.
     */
    static final String NAME_BODY =
            "An object carrying the key 'name': the name as typed, or null to clear it."
                    + " The key itself must be present — a body without it is refused";

    private final FlowLifecycleService flows;

    public FlowAdminController(FlowLifecycleService flows) {
        this.flows = Objects.requireNonNull(flows, "flows");
    }

    // ------------------------------------------------------------ потоки

    /**
     * Заводит поток и возвращает выданный сервером идентификатор (FAPI-2).
     *
     * <p>Не идемпотентно: повтор после сетевого таймаута создаёт второй поток.
     * Это наблюдается как лишний ненастроенный поток, а не как ошибка, и такой
     * поток убирается удалением (FAPI-9) — иначе осиротевшую строку нечем было
     * бы убрать, кроме сырого SQL.
     */
    @PostMapping
    public ResponseEntity<Object> create() {
        FlowAdminOutcome outcome = flows.create();
        if (outcome instanceof FlowAdminOutcome.Created created) {
            return ResponseEntity.created(URI.create(FLOWS + "/" + created.flowId()))
                    .body(viewOf(created.flowId()));
        }
        return respondTo(outcome);
    }

    @GetMapping
    public List<FlowView> list() {
        return flows.findAll().stream().map(FlowView::of).toList();
    }

    @GetMapping("/{flowId}")
    public ResponseEntity<Object> read(@PathVariable UUID flowId) {
        return flows.find(flowId)
                .<ResponseEntity<Object>>map(summary -> ResponseEntity.ok(FlowView.of(summary)))
                .orElseGet(() -> respondTo(new FlowAdminOutcome.UnknownFlow(flowId)));
    }

    /** Удаляет поток, за которым не стоит ни одного факта синхронизации (FAPI-9). */
    @DeleteMapping("/{flowId}")
    public ResponseEntity<Object> delete(@PathVariable UUID flowId) {
        FlowAdminOutcome outcome = flows.delete(flowId);
        if (outcome instanceof FlowAdminOutcome.Deleted) {
            return ResponseEntity.noContent().build();
        }
        return respondTo(outcome);
    }

    /**
     * Задаёт, меняет или снимает отображаемое имя потока (FAPI-18).
     *
     * <p>Отдельный ресурс, а не поле конфигурационного документа: в документе
     * имя подчинилось бы правилу «остановить → заменить → запустить» (D127), то
     * есть переименовать работающий поток стало бы нельзя — а нужно это ровно
     * тогда, когда потоков стало много и оператор в них путается. Поэтому путь
     * работает при любом желаемом состоянии, включая активное, и версию
     * документа не двигает.
     *
     * <p>Имя снимается значением {@code null}; пустая строка именем не является
     * и отклоняется (FAPI-17).
     */
    @PutMapping(value = "/{flowId}/name", consumes = MediaType.APPLICATION_JSON_VALUE)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true, description = NAME_BODY,
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = FlowNameChange.class)))
    public ResponseEntity<Object> rename(
            @PathVariable UUID flowId, @RequestBody(required = false) JsonNode requested) {

        // Тело читается узлом, а не записью, потому что ключ здесь значит
        // ровно столько же, сколько значение: снятие имени приходит явным
        // null, и отсутствие ключа — в том числе из-за опечатки в нём —
        // разобралось бы записью в тот же самый «снять имя». Это 200, стёртое
        // имя и запись в журнале в ответ на запрос, которого никто не делал.
        if (requested == null || !requested.isObject()) {
            return malformedName();
        }
        JsonNode name = requested.get("name");
        if (name == null) {
            return malformedName();
        }
        if (!name.isNull() && !name.isTextual()) {
            // Число и объект Jackson привёл бы к строке, и имя потока стало бы
            // тем, что получилось из приведения, а не тем, что набрали.
            return malformedName();
        }
        FlowAdminOutcome outcome = flows.rename(flowId, name.isNull() ? null : name.textValue());
        if (outcome instanceof FlowAdminOutcome.Renamed) {
            return ResponseEntity.ok(viewOf(flowId));
        }
        return respondTo(outcome);
    }

    // ------------------------------------------------------- конфигурация

    /**
     * Отдаёт сохранённый документ как есть, вместе с его версией в заголовке
     * (FAPI-5.3).
     *
     * <p>У потока без конфигурации — признак её отсутствия, а не пустой
     * документ: пустой объект есть валидный документ, и вызывающий не смог бы
     * отличить «не настроен» от «настроен ничем».
     */
    @GetMapping(value = "/{flowId}/configuration", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> readConfiguration(@PathVariable UUID flowId) {
        if (!flows.exists(flowId)) {
            return respondTo(new FlowAdminOutcome.UnknownFlow(flowId));
        }
        return flows.configurationOf(flowId)
                .<ResponseEntity<Object>>map(stored -> ResponseEntity.ok()
                        .header(CONFIG_VERSION_HEADER, Long.toString(stored.version()))
                        .body(stored.document()))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiError.of("FLOW_NOT_CONFIGURED",
                                "Flow " + flowId + " has no stored configuration")));
    }

    /**
     * Подаёт или заменяет документ потока (FAPI-3).
     *
     * <p>Тело запроса — сам документ, без обрамляющей структуры. <b>Не байт в
     * байт</b>: платформа хранит документ как {@code jsonb} — значение, а не
     * текст, — и Postgres переупорядочивает ключи объекта и нормализует
     * пробелы при записи (Р8), поэтому документ, прочитанный обратно, —
     * семантически тот же JSON, что был подан, но не тот же текст. Версию
     * вызывающий не предъявляет — её читает служба (Р5), и обычная подача
     * документа никогда не отклоняется из-за устаревшего чтения; отклоняется
     * только настоящая гонка (FAPI-7).
     */
    @PutMapping(value = "/{flowId}/configuration", consumes = MediaType.APPLICATION_JSON_VALUE)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true, description = DOCUMENT_BODY,
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(type = "object")))
    public ResponseEntity<Object> replaceConfiguration(
            @PathVariable UUID flowId, @RequestBody String rawDocument) {

        return readingDocument(rawDocument, document -> {
            FlowAdminOutcome outcome = flows.saveConfiguration(flowId, document);
            if (outcome instanceof FlowAdminOutcome.ConfigurationSaved saved) {
                return ResponseEntity.ok()
                        .header(CONFIG_VERSION_HEADER, Long.toString(saved.version()))
                        .body(viewOf(flowId));
            }
            return respondTo(outcome);
        });
    }

    /**
     * Проверяет документ без сохранения (FAPI-13). Доступна для потока в любом
     * состоянии, включая активный (FAPI-13.3): проверка ничего не меняет.
     *
     * <p>Отклонённая проверка отвечает тем же телом, что и отклонённое
     * сохранение — все нарушения сразу, каждое со своим местом в документе — по
     * тому же пути отображения исходов, что и {@link #replaceConfiguration}.
     */
    @PostMapping(value = "/{flowId}/configuration/validate", consumes = MediaType.APPLICATION_JSON_VALUE)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true, description = DOCUMENT_BODY,
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(type = "object")))
    public ResponseEntity<Object> validateConfiguration(
            @PathVariable UUID flowId, @RequestBody String rawDocument) {

        // Тело читается тем же путём, что и у сохранения (FAPI-14.2): иначе
        // проверка объявляла бы приемлемым документ, который сохранение
        // отвергнет.
        return readingDocument(rawDocument, document -> {
            FlowAdminOutcome outcome = flows.validateConfiguration(flowId, document);
            if (outcome instanceof FlowAdminOutcome.DocumentValid) {
                return ResponseEntity.ok(ValidationView.VALID);
            }
            return respondTo(outcome);
        });
    }

    /** Версии документа этого потока, от новой к старой (FAPI-8). */
    @GetMapping("/{flowId}/configuration/revisions")
    public ResponseEntity<Object> listRevisions(@PathVariable UUID flowId) {
        if (!flows.exists(flowId)) {
            return respondTo(new FlowAdminOutcome.UnknownFlow(flowId));
        }
        return ResponseEntity.ok(flows.revisionsOf(flowId).stream().map(RevisionView::of).toList());
    }

    /**
     * Документ этой версии — то, чем перезаписанный документ возвращается
     * (FAPI-8.1): прочитать и подать снова обычным сохранением.
     *
     * <p>Существование потока проверяется отдельно, хотя история несуществующего
     * потока и так пуста: без этой проверки неизвестный поток отвечал бы
     * «нет такой версии», то есть сообщал бы вызывающему, что поток есть.
     * Соседние пути про тот же поток при этом отвечают {@code UNKNOWN_FLOW}, а
     * вызывающий ветвится по коду причины, а не по тексту (FAPI-6).
     */
    @GetMapping(value = "/{flowId}/configuration/revisions/{version}",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> readRevision(@PathVariable UUID flowId, @PathVariable long version) {
        if (!flows.exists(flowId)) {
            return respondTo(new FlowAdminOutcome.UnknownFlow(flowId));
        }
        return flows.revision(flowId, version)
                .<ResponseEntity<Object>>map(revision -> ResponseEntity.ok()
                        .header(CONFIG_VERSION_HEADER, Long.toString(revision.version()))
                        .body(revision.document()))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiError.of("UNKNOWN_CONFIG_REVISION",
                                "Flow " + flowId + " has no configuration revision " + version)));
    }

    // ----------------------------------------------------------- состояние

    @GetMapping("/{flowId}/state")
    public ResponseEntity<Object> readState(@PathVariable UUID flowId) {
        return flows.find(flowId)
                .<ResponseEntity<Object>>map(summary ->
                        ResponseEntity.ok(new FlowStateChange(summary.desiredState())))
                .orElseGet(() -> respondTo(new FlowAdminOutcome.UnknownFlow(flowId)));
    }

    /**
     * Запускает или останавливает поток (FAPI-4).
     *
     * <p>Повтор уже установленного состояния завершается успехом, а не
     * конфликтом: вызывающий, не получивший ответа, обязан иметь право
     * повторить запрос — и повторный запуск заново выполняет шаги активации,
     * чем чинит поток, активированный не полностью.
     */
    @PutMapping(value = "/{flowId}/state", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> changeState(
            @PathVariable UUID flowId, @RequestBody FlowStateChange requested) {

        if (requested == null || requested.state() == null) {
            return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_REQUEST",
                    "The request must name the desired state: one of " + List.of(FlowState.values())));
        }
        FlowAdminOutcome outcome = requested.state() == FlowState.ACTIVE
                ? flows.start(flowId)
                : flows.stop(flowId);
        if (outcome instanceof FlowAdminOutcome.Started || outcome instanceof FlowAdminOutcome.Stopped) {
            return ResponseEntity.ok(viewOf(flowId));
        }
        return respondTo(outcome);
    }

    // ---------------------------------------------------------------- утилиты

    private Object viewOf(UUID flowId) {
        return flows.find(flowId)
                .map(FlowView::of)
                .orElseThrow(() -> new IllegalStateException(
                        "Flow " + flowId + " vanished between the operation that succeeded on it and"
                                + " the read of its representation"));
    }

    /**
     * Отображение исходов в коды ответа — одно на всю поверхность.
     *
     * <p>Коды причин при этом не изобретаются здесь: их несёт сам исход
     * (FAPI-6), а статус выбирается по тому, что вызывающему делать дальше —
     * исправить документ (422), привести поток в другое состояние (409), найти
     * то, чего нет (404), или повторить позже (503).
     */
    /**
     * Отказ на теле, которое переименованием не является (FAPI-6).
     *
     * <p>Отсутствие ключа {@code name} — это отказ, а не «снять имя»: снятие
     * заявляется явным {@code null}, и тело {@code {}} либо тело с опечаткой в
     * ключе исполнилось бы как снятие имени, ответив 200 и оставив запись в
     * журнале.
     */
    private static ResponseEntity<Object> malformedName() {
        return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_REQUEST",
                "The request body must be an object carrying the key 'name': a string to set it,"
                        + " or null to clear it. A body without that key is not a rename"));
    }

    private static ResponseEntity<Object> respondTo(FlowAdminOutcome outcome) {
        if (!(outcome instanceof FlowAdminOutcome.Refusal refusal)) {
            throw new IllegalStateException("No response is mapped for the successful outcome " + outcome
                    + "; every operation answers its own success and delegates only refusals here");
        }
        return switch (refusal) {
            case FlowAdminOutcome.UnknownFlow unknown -> error(HttpStatus.NOT_FOUND, refusal,
                    "No flow " + unknown.flowId());
            case FlowAdminOutcome.NotConfigured notConfigured -> error(HttpStatus.CONFLICT, refusal,
                    "Flow " + notConfigured.flowId() + " has no stored configuration, so there is"
                            + " nothing to run: submit a document first");
            case FlowAdminOutcome.FlowIsActive active -> error(HttpStatus.CONFLICT, refusal,
                    "Flow " + active.flowId() + " is active; stop it before replacing its"
                            + " configuration");
            // Вторая причина рядом с первой, и отказ обязан называть, что
            // именно держит документ, и указывать на отмену: иначе это тупик
            // без выхода — вкладку закрыли, проход остался (FAPI-3.5, D146).
            case FlowAdminOutcome.CoverageEnumerationInProgress enumerating -> error(
                    HttpStatus.CONFLICT, refusal,
                    "Flow " + enumerating.flowId() + " is not savable while mapping coverage is"
                            + " being enumerated: coverage is computed against the stored"
                            + " document, and replacing it mid-enumeration makes one page's"
                            + " accumulation incomparable with the next. Enumerating: "
                            + enumerating.enumerations().stream()
                                    .map(pass -> pass.selection() + "/" + pass.side()
                                            + " since " + pass.startedAt())
                                    .collect(java.util.stream.Collectors.joining(", "))
                            + ". Cancel it (DELETE .../coverage/{selection}/{side}) or wait for it"
                            + " to be released on its own");
            case FlowAdminOutcome.ConcurrentSave concurrent -> error(HttpStatus.CONFLICT, refusal,
                    "Another save of this flow's configuration committed first; it is now at version "
                            + concurrent.currentVersion() + ". Re-read and submit again");
            case FlowAdminOutcome.FlowCarriesSyncFacts facts -> error(HttpStatus.CONFLICT, refusal,
                    "Flow " + facts.flowId() + " is not deletable: configured=" + facts.configured()
                            + ", pairs=" + facts.paired() + ". entity_pair is the only record of what"
                            + " is paired with what and cannot be rebuilt from the two systems");
            case FlowAdminOutcome.DocumentRejected rejected -> ResponseEntity
                    .status(HttpStatus.UNPROCESSABLE_ENTITY)
                    .body(ApiError.ofViolations(refusal.reason(),
                            "The document was rejected and nothing was stored",
                            rejected.violations()));
            case FlowAdminOutcome.UnservedConnector unserved -> error(
                    HttpStatus.UNPROCESSABLE_ENTITY, refusal,
                    "Side " + unserved.side() + " names connector '" + unserved.connector()
                            + "', which this deployment does not serve");
            case FlowAdminOutcome.SystemUnavailable unavailable -> error(
                    HttpStatus.SERVICE_UNAVAILABLE, refusal,
                    "Side " + unavailable.side() + " (connector '" + unavailable.connector()
                            + "') did not grant access, with " + unavailable.detail()
                            + ". What the system answered is in the service log, which the platform"
                            + " does not put in a response body");
            case FlowAdminOutcome.FlowStillReferenced referenced -> error(
                    HttpStatus.CONFLICT, refusal,
                    "Flow " + referenced.flowId() + " is still referenced by " + referenced.detail()
                            + ": it has load progress, deferred operations or link waits behind it,"
                            + " so it ran. Deleting a flow that ran is not shipped");
            case FlowAdminOutcome.FlowNameTaken taken -> error(HttpStatus.CONFLICT, refusal,
                    "Another flow of this deployment is already named '" + taken.name() + "'."
                            + " Names are compared with edge whitespace trimmed, case ignored and"
                            + " Unicode NFC applied, because that is what an operator cannot tell"
                            + " apart in a list. Pick another name");
            case FlowAdminOutcome.FlowNameUnusable unusable -> error(
                    HttpStatus.UNPROCESSABLE_ENTITY, refusal,
                    "Flow " + unusable.flowId() + " was not renamed: " + unusable.detail());
            case FlowAdminOutcome.ConcurrentStateChange concurrent -> error(
                    HttpStatus.CONFLICT, refusal,
                    "Another change of flow " + concurrent.flowId() + "'s desired state committed"
                            + " first; it was no longer " + concurrent.expected()
                            + " when this one was written. Re-read the flow and ask again");
        };
    }

    private static ResponseEntity<Object> error(
            HttpStatus status, FlowAdminOutcome.Refusal refusal, String message) {
        return ResponseEntity.status(status).body(ApiError.of(refusal.reason(), message));
    }

    /**
     * Читает тело строгим разбором (FAPI-14) и передаёт разобранный документ
     * дальше — или отвечает отказом, ничего не передав.
     *
     * <p>Один разбор на оба пути, принимающих документ, а не по копии на
     * каждый: правило «проверка отвечает тем же, чем ответило бы сохранение»
     * (FAPI-14.2) держится тем, что читает документ один и тот же код, а не
     * тем, что две копии написаны одинаково.
     */
    private ResponseEntity<Object> readingDocument(
            String rawDocument, Function<JsonNode, ResponseEntity<Object>> then) {

        JsonNode document;
        try {
            document = StrictDocumentParser.parse(rawDocument);
        } catch (StrictDocumentParser.DuplicateKeyException e) {
            return respondTo(new FlowAdminOutcome.DocumentRejected(List.of(e.violation())));
        } catch (IOException e) {
            // Тело нельзя разобрать как JSON вовсе — ровно то тело ответа, каким
            // ответил бы ApiErrors, не читай этот путь тело вручную.
            return ResponseEntity.badRequest().body(ApiErrors.malformedBody());
        }
        return then.apply(document);
    }
}
