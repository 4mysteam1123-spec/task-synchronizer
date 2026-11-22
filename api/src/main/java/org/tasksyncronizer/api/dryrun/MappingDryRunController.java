package org.tasksyncronizer.api.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.api.ApiError;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogOutcome;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogs;
import org.tasksyncronizer.core.dryrun.DryRunOutcome;
import org.tasksyncronizer.core.dryrun.DryRunRequest;
import org.tasksyncronizer.core.dryrun.MappingDryRun;
import org.tasksyncronizer.core.dryrun.RecordUnderTest;
import org.tasksyncronizer.core.dryrun.RevisionFeedOutcome;
import org.tasksyncronizer.core.dryrun.RevisionFeedRequest;
import org.tasksyncronizer.core.flowadmin.FlowAdminOutcome;
import org.tasksyncronizer.core.flowadmin.FlowLifecycleService;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

/**
 * Пробный прогон маппинга на одной настоящей записи (FAPI-16).
 *
 * <p>Своя способность, чужая поверхность: путь поднимается тем же флагом, что и
 * управление потоками, и закрыт той же единственной учётной записью (D128) —
 * это инструмент авторинга, он включается вместе с редактором документа, а не
 * вместе с разбором инцидентов, который разведён с управлением намеренно
 * (OPS-17). Прецедент формы — каталог полей.
 *
 * <p><b>Доступен для потока в любом состоянии, включая активный</b>
 * (FAPI-16.1), по той же причине, что и проверка без сохранения: прогон ничего
 * не меняет, а документ готовят заранее, до последовательности «остановить —
 * заменить — запустить» (D127). Advisory lock потока путь не берёт (D34).
 *
 * <p>Присланный документ проходит <b>тот же единственный</b> путь валидации
 * (D11): {@link FlowLifecycleService#validateConfiguration} — не копию его
 * правил. Собственного, более слабого разбора «проверили достаточно, чтобы
 * посчитать» здесь нет, потому что молчаливо более слабая проверка хуже
 * отсутствующей — ей начинают доверять.
 *
 * <p>Пометка каталога полей накладывается <b>здесь</b>, поверх посчитанного
 * ядром ответа, и это не вопрос вкуса: расчёт живёт в {@code core}, а {@code
 * core} не зависит ни от одной поверхности ({@code
 * checkEngineDependsOnNoSurface}), так что тип каталога там попросту не
 * существует. Переносить каталог в {@code core} ради единообразия нельзя — это
 * компилируется, не ломает ни одного теста и превращает структурную гарантию
 * обратно в вопрос дисциплины (D134).
 */
@RestController
public class MappingDryRunController {

    static final String DRY_RUN = "/api/admin/flows/{flowId}/configuration/dry-run";

    private final FlowLifecycleService flows;
    private final MappingDryRun dryRun;
    private final FieldCatalogs catalogs;
    private final int revisionsPerPage;

    public MappingDryRunController(
            FlowLifecycleService flows,
            MappingDryRun dryRun,
            FieldCatalogs catalogs,
            int revisionsPerPage) {

        this.flows = Objects.requireNonNull(flows, "flows");
        this.dryRun = Objects.requireNonNull(dryRun, "dryRun");
        this.catalogs = Objects.requireNonNull(catalogs, "catalogs");
        if (revisionsPerPage < 1) {
            throw new IllegalArgumentException("a page that carries no revision never reaches the end");
        }
        this.revisionsPerPage = revisionsPerPage;
    }

    @Operation(summary = "What one real record would become, computed without writing anything",
            description = "Both patches — the creation draft and the update patch — field by field,"
                    + " with the entry of the mapping that fired, the row of the translation table"
                    + " and the registry entry that produced each value, and a JSON Pointer into the"
                    + " submitted document. Nothing is written: not to the receiving system and not"
                    + " to the platform's own database. A green run does not mean the receiving"
                    + " system will accept the patch — the platform reads no external schema and"
                    + " checks no native field name.")
    @PostMapping(value = DRY_RUN, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> run(
            @PathVariable UUID flowId, @RequestBody DryRunSubmission submission) {

        return accepting(flowId, submission, () -> {
            DryRunOutcome outcome = dryRun.run(new DryRunRequest(
                    flowId, submission.document(), submission.selection(),
                    sideOf(submission), recordOf(submission)));

            if (outcome instanceof DryRunOutcome.Computed computed) {
                return ResponseEntity.ok(DryRunView.of(computed.report(),
                        catalogFor(submission, sideOf(submission)),
                        catalogFor(submission, sideOf(submission).other())));
            }
            return refusalOf(outcome);
        });
    }

    @Operation(summary = "How long the record's history is and what walking it would cost",
            description = "One call, because enumerating the revisions gives the length straight"
                    + " away. The feed itself costs one call per revision, which is what this asks"
                    + " the operator to agree to before it is spent.")
    @PostMapping(value = DRY_RUN + "/revisions/plan", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> planFeed(
            @PathVariable UUID flowId, @RequestBody DryRunSubmission submission) {

        return accepting(flowId, submission, () -> {
            if (submission.recordId() == null) {
                return theFeedGoesByIdentifierOnly();
            }
            RevisionFeedOutcome outcome = dryRun.planFeed(feedRequest(flowId, submission, null));
            if (outcome instanceof RevisionFeedOutcome.Planned planned) {
                return ResponseEntity.ok(RevisionFeedView.RevisionFeedPlanView.of(planned.plan()));
            }
            return refusalOf(outcome);
        });
    }

    @Operation(summary = "One page of the patches a replay would apply over the record's history",
            description = "Paged, with an anchor revision to ask the next page by — the same"
                    + " mechanism a resumed replay continues from. The page is the deployment's"
                    + " replay batch, so a page boundary is a batch boundary. Revisions whose patch"
                    + " is empty are counted rather than hidden: empty patches all the way through"
                    + " are the signature of a source that answers the current state for every"
                    + " version asked for.")
    @PostMapping(value = DRY_RUN + "/revisions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> feed(
            @PathVariable UUID flowId,
            @RequestBody DryRunSubmission submission,
            @RequestParam(required = false) String anchor) {

        return accepting(flowId, submission, () -> {
            if (submission.recordId() == null) {
                return theFeedGoesByIdentifierOnly();
            }
            RevisionFeedOutcome outcome =
                    dryRun.feed(feedRequest(flowId, submission, anchor), revisionsPerPage);
            if (outcome instanceof RevisionFeedOutcome.Computed computed) {
                return ResponseEntity.ok(RevisionFeedView.of(computed.feed(),
                        catalogFor(submission, sideOf(submission).other())));
            }
            if (outcome instanceof RevisionFeedOutcome.Planned planned) {
                // Ленты нет вовсе — источник не хранит истории или у записи её
                // нет. Это два разных ответа (DRY-8.1), разведённых в ядре
                // именно затем, чтобы вести аналитика в разные стороны; здесь
                // они отвечают тем же планом, а не пятисоткой, которая читалась
                // бы как дефект сервиса.
                return ResponseEntity.ok(RevisionFeedView.RevisionFeedPlanView.of(planned.plan()));
            }
            return refusalOf(outcome);
        });
    }

    /**
     * Общее предусловие всех трёх путей: поток существует, тело названо целиком
     * и документ прошёл валидацию — тем самым единственным путём, каким её
     * проходит сохранение.
     */
    private ResponseEntity<Object> accepting(
            UUID flowId,
            DryRunSubmission submission,
            java.util.function.Supplier<ResponseEntity<Object>> then) {

        if (submission == null || submission.document() == null || submission.selection() == null
                || submission.side() == null) {
            return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_REQUEST",
                    "A dry run names the document, the selection and the side the record was taken"
                            + " from"));
        }
        if ((submission.recordId() == null) == (submission.record() == null)) {
            return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_REQUEST",
                    "Name the record either by identifier ('recordId') or by its native JSON"
                            + " ('record'), and not both: reading a record and substituting one are"
                            + " different questions, and the answers would look the same"));
        }
        SideLabel side;
        try {
            side = SideLabel.valueOf(submission.side());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_REQUEST",
                    "A side is 'A' or 'B' (D79); '" + submission.side() + "' is neither"));
        }
        FlowAdminOutcome validation = flows.validateConfiguration(flowId, submission.document());
        if (validation instanceof FlowAdminOutcome.UnknownFlow) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiError.of(
                    "UNKNOWN_FLOW", "No flow " + flowId));
        }
        if (validation instanceof FlowAdminOutcome.DocumentRejected rejected) {
            // Те же нарушения, что вернула бы проверка без сохранения
            // (FAPI-16.2) — потому что их вернул тот же путь, а не потому что
            // здесь написана вторая такая же ветка.
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(
                    ApiError.ofViolations(rejected.reason(),
                            "The document was rejected, and nothing was computed from it",
                            rejected.violations()));
        }
        Objects.requireNonNull(side, "side");
        return then.get();
    }

    /**
     * История принадлежит записи, которую хранит система, а присланное тело —
     * возможно, другое её состояние (см. javadoc {@link RevisionFeedRequest}).
     * Решение принято там; здесь его проверка на входе, потому что тело с
     * {@code record} и без {@code recordId} — законная форма для {@code /run},
     * и без этой ветки она дошла бы до конструктора запроса, где обязательность
     * идентификатора выражена {@code requireNonNull}: оператор увидел бы
     * пятисотку вместо отказа, называющего причину.
     */
    private static ResponseEntity<Object> theFeedGoesByIdentifierOnly() {
        return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_REQUEST",
                "A history belongs to a record the system holds, so the feed goes by 'recordId'"
                        + " only: a pasted body may be a different state of that record, and"
                        + " walking one record's history over another record's state is not a"
                        + " question this answers"));
    }

    private static SideLabel sideOf(DryRunSubmission submission) {
        return SideLabel.valueOf(submission.side());
    }

    private static RecordUnderTest recordOf(DryRunSubmission submission) {
        return submission.recordId() == null
                ? RecordUnderTest.asJson(submission.record())
                : RecordUnderTest.byId(submission.recordId());
    }

    private static RevisionFeedRequest feedRequest(
            UUID flowId, DryRunSubmission submission, String anchor) {

        return new RevisionFeedRequest(flowId, submission.document(), submission.selection(),
                sideOf(submission), submission.recordId(), anchor);
    }

    /**
     * Каталог той системы, о полях которой идёт речь на этой ступени. Имя
     * коннектора берётся из присланного документа — прогон идёт по нему, и
     * каталог сохранённого документа рассказывал бы про другую систему.
     */
    private FieldCatalogOutcome catalogFor(DryRunSubmission submission, SideLabel side) {
        JsonNode document = submission.document();
        return catalogs.outcomeFor(FlowConfigEnvelope.of(document).connectorOf(side));
    }

    /**
     * Отказы прогона — в коды ответа. Три исхода чтения записи разведены
     * намеренно (DRY-11): они отправляют оператора в три разных места —
     * к идентификатору, к учётным данным, к самой системе.
     */
    private static ResponseEntity<Object> refusalOf(DryRunOutcome outcome) {
        return switch (outcome) {
            case DryRunOutcome.UnknownSelection unknown -> unprocessable("UNKNOWN_SELECTION",
                    "The document declares no selection '" + unknown.selection() + "'");
            case DryRunOutcome.UnservedConnector unserved -> unprocessable("UNSERVED_CONNECTOR",
                    "Side " + unserved.side() + " names connector '" + unserved.connector()
                            + "', which this deployment does not serve");
            case DryRunOutcome.RecordNotFound absent -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ApiError.of("RECORD_NOT_FOUND",
                            "The system has no record '" + absent.id() + "'"));
            case DryRunOutcome.AccessDenied denied -> ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(ApiError.of("ACCESS_DENIED",
                            "The system refused the read: " + denied.detail()
                                    + ". This is not an absent record"));
            case DryRunOutcome.SystemUnavailable unavailable ->
                    ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ApiError.of(
                            "SYSTEM_UNAVAILABLE",
                            "The system did not answer: " + unavailable.detail()));
            case DryRunOutcome.Computed ignored -> throw new IllegalStateException(
                    "a computed run answers its own success and delegates only refusals here");
        };
    }

    private static ResponseEntity<Object> refusalOf(RevisionFeedOutcome outcome) {
        return switch (outcome) {
            case RevisionFeedOutcome.UnknownSelection unknown -> unprocessable("UNKNOWN_SELECTION",
                    "The document declares no selection '" + unknown.selection() + "'");
            case RevisionFeedOutcome.UnservedConnector unserved -> unprocessable(
                    "UNSERVED_CONNECTOR", "Side " + unserved.side() + " names connector '"
                            + unserved.connector() + "', which this deployment does not serve");
            case RevisionFeedOutcome.AccessDenied denied -> ResponseEntity
                    .status(HttpStatus.BAD_GATEWAY)
                    .body(ApiError.of("ACCESS_DENIED",
                            "The system refused the read: " + denied.detail()
                                    + ". This is not an absent record"));
            case RevisionFeedOutcome.SystemUnavailable unavailable ->
                    ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ApiError.of(
                            "SYSTEM_UNAVAILABLE",
                            "The system did not answer: " + unavailable.detail()));
            // Оба успеха отвечают выше; сюда попадает только отказ.
            case RevisionFeedOutcome.Planned ignored -> throw new IllegalStateException(
                    "a plan is answered before the refusals, on both steps of the feed");
            case RevisionFeedOutcome.Computed ignored -> throw new IllegalStateException(
                    "a computed feed answers its own success");
        };
    }

    private static ResponseEntity<Object> unprocessable(String reason, String message) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(ApiError.of(reason, message));
    }
}
