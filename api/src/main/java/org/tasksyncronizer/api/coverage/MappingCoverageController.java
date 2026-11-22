package org.tasksyncronizer.api.coverage;

import io.swagger.v3.oas.annotations.Operation;
import org.jooq.DSLContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.api.ApiError;
import org.tasksyncronizer.core.coverage.CoverageOutcome;
import org.tasksyncronizer.core.coverage.CoverageReading;
import org.tasksyncronizer.core.coverage.CoverageReports;
import org.tasksyncronizer.core.coverage.CoverageUnit;
import org.tasksyncronizer.core.coverage.MappingCoverage;
import org.tasksyncronizer.core.coverage.StaticCoverage;
import org.tasksyncronizer.core.flowadmin.RunningCoveragePasses;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

/**
 * Покрытие маппинга по выборке (COV-1 — COV-18).
 *
 * <p>Своя способность, чужая поверхность: путь поднимается тем же флагом, что и
 * управление потоками, и закрыт той же единственной учётной записью (D128) —
 * это инструмент авторинга, он включается вместе с редактором документа.
 * Прецеденты формы — каталог полей и пробный прогон.
 *
 * <p><b>Перечисление — постраничное действие оператора, а не вид задания
 * потока</b> (COV-2). Вид задания планируется только активному потоку (FA-1),
 * то есть ровно не тому, ради которого способность заводится: покрытие
 * спрашивают прежде всего до первого запуска. Отсюда четыре пути вместо
 * расписания — начать, пролистать страницу, отменить, прочитать — и ни одного
 * планировщика.
 *
 * <p><b>Пять путей, а не один «посчитай покрытие».</b> Ответ ценой в ноль чтений
 * (статическая половина) и ответ ценой в перечисление всей выборки — разные
 * действия и предъявляются раздельно, по тому же доводу, которым сводка по
 * выборке отделена от пробного прогона (DRY-15).
 */
@RestController
public class MappingCoverageController {

    static final String COVERAGE = "/api/admin/flows/{flowId}/coverage";
    static final String UNIT = COVERAGE + "/{selection}/{side}";

    private final MappingCoverage coverage;
    private final CoverageReports reports;
    private final FlowConfigRepository configs;
    private final RunningCoveragePasses running;
    private final DSLContext dsl;

    public MappingCoverageController(
            MappingCoverage coverage,
            CoverageReports reports,
            FlowConfigRepository configs,
            RunningCoveragePasses running,
            DSLContext dsl) {

        this.coverage = Objects.requireNonNull(coverage, "coverage");
        this.reports = Objects.requireNonNull(reports, "reports");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.running = Objects.requireNonNull(running, "running");
        this.dsl = Objects.requireNonNull(dsl, "dsl");
    }

    @Operation(summary = "Which enumerations are holding this flow's document",
            description = "The same answer the save path gets, through the same port: two sources"
                    + " for 'what holds the document' would part company in silence, and the screen"
                    + " would offer a save the surface refuses. Read where the screen needs it —"
                    + " the reason a Save button is disabled has to be named before it is pressed,"
                    + " not delivered as a refusal afterwards.")
    @GetMapping(COVERAGE)
    public ResponseEntity<Object> running(@PathVariable UUID flowId) {
        return ResponseEntity.ok(RunningEnumerationsView.of(
                running.of(dsl, flowId), coverage.budget().records()));
    }

    @Operation(summary = "Begin enumerating a selection's side for mapping coverage",
            description = "An operator's paged action, not a job: coverage is asked for above all"
                    + " before a flow is ever started, and a job kind is scheduled only for a"
                    + " running one. It replaces whatever the last enumeration of the same unit"
                    + " left behind, and while it runs the flow's document cannot be saved — what"
                    + " values will be met is decided by that document.")
    @PostMapping(UNIT)
    public ResponseEntity<Object> start(
            @PathVariable UUID flowId,
            @PathVariable String selection,
            @PathVariable String side) {

        return unitOf(flowId, selection, side, unit -> answer(coverage.start(unit)));
    }

    @Operation(summary = "Read one page of the enumeration",
            description = "Reads at most what the deployment's budget allows, whatever the caller"
                    + " asks for. A refusal by the external system is a property of the page: the"
                    + " cursor stays, the enumeration stays unfinished, and the same page may be"
                    + " asked for again. An empty page caused by a refusal is not the end of the"
                    + " enumeration.")
    @PostMapping(UNIT + "/page")
    public ResponseEntity<Object> page(
            @PathVariable UUID flowId,
            @PathVariable String selection,
            @PathVariable String side) {

        return unitOf(flowId, selection, side, unit -> answer(coverage.page(unit)));
    }

    @Operation(summary = "Cancel the enumeration and release what it accumulated",
            description = "One of the two ways an enumeration lets go of the flow's document; the"
                    + " other is a time limit counted from the last requested page. Separately"
                    + " each leaves a hole — a closed tab would jam the document for ever, a time"
                    + " limit alone would say 'not for another forty minutes and there is nothing"
                    + " you can do'.")
    @DeleteMapping(UNIT)
    public ResponseEntity<Object> cancel(
            @PathVariable UUID flowId,
            @PathVariable String selection,
            @PathVariable String side) {

        return unitOf(flowId, selection, side, unit -> {
            CoverageOutcome outcome = coverage.cancel(unit);
            return outcome instanceof CoverageOutcome.Cancelled
                    ? ResponseEntity.noContent().build()
                    : refusalOf(outcome);
        });
    }

    @Operation(summary = "The coverage of one selection's side",
            description = "What native values were met without a correspondence, how many records"
                    + " the skip rules suppressed, and where a value was missing — with the verdict"
                    + " taken now, so a correction made to the dictionary shows without enumerating"
                    + " the selection again. Until the enumeration has been carried through it says"
                    + " how many records were enumerated and never how many there are.")
    @GetMapping(UNIT)
    public ResponseEntity<Object> report(
            @PathVariable UUID flowId,
            @PathVariable String selection,
            @PathVariable String side) {

        return unitOf(flowId, selection, side, unit -> switch (reports.of(unit)) {
            case CoverageReading.Read read ->
                    ResponseEntity.ok(CoverageReportView.of(read.report()));
            // Through the same vocabulary an enumeration answers with: the
            // document states these refusals are about are the same states, and
            // two wordings of one state are two stories about one document.
            case CoverageReading.Refused refused -> refusalOf(refused.refusal());
        });
    }

    @Operation(summary = "The half of coverage that follows from the document alone",
            description = "Canonical fields no direction of the flow carries, and fields the"
                    + " receiving side declares no write for. No external system is read. Neither"
                    + " answer is a violation: a field the flow carries nowhere may be exactly what"
                    + " its author meant.")
    @GetMapping(COVERAGE + "/static")
    public ResponseEntity<Object> staticCoverage(@PathVariable UUID flowId) {
        return configs.find(dsl, flowId)
                .<ResponseEntity<Object>>map(stored -> ResponseEntity.ok(StaticCoverageView.of(
                        StaticCoverage.of(FlowConfigEnvelope.of(stored.document())))))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiError.of(
                        "FLOW_NOT_CONFIGURED",
                        "Flow " + flowId + " has no stored configuration, and coverage is computed"
                                + " against the stored document")));
    }

    /**
     * Единственное место, где сторона разбирается из пути.
     *
     * <p>{@code A} или {@code B} и ничто иное (D79): {@code valueOf} на чужой
     * строке бросает {@code IllegalArgumentException}, который дошёл бы до
     * вызывающего пятисоткой — ошибкой сервиса о том, что перепутал вызывающий.
     */
    private ResponseEntity<Object> unitOf(
            UUID flowId,
            String selection,
            String side,
            java.util.function.Function<CoverageUnit, ResponseEntity<Object>> then) {

        SideLabel label;
        try {
            label = SideLabel.valueOf(side);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_REQUEST",
                    "A side is 'A' or 'B' (D79); '" + side + "' is neither"));
        }
        return then.apply(
                new CoverageUnit(flowId, selection, label, MappingCoverage.DEFAULT_SCOPE));
    }

    private ResponseEntity<Object> answer(CoverageOutcome outcome) {
        return outcome instanceof CoverageOutcome.Paged paged
                ? ResponseEntity.ok(CoveragePassView.of(paged.pass(), coverage.budget().records()))
                : refusalOf(outcome);
    }

    /**
     * Отказы перечисления — в коды ответа.
     *
     * <p>Отказ активному потоку называет, где непокрытие видно вместо этого
     * (COV-18.1): у работающего потока непокрытое значение приходит инцидентом
     * по значению, со счётчиком затронутых пар, и приходит точнее отчёта — оно
     * про записи, которые действительно споткнулись. Умолчать об этом значило
     * бы оставить оператора с «нельзя» и без «а как тогда».
     */
    private static ResponseEntity<Object> refusalOf(CoverageOutcome outcome) {
        return switch (outcome) {
            case CoverageOutcome.FlowIsActive active -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiError.of(active.reason(),
                            "Поток " + active.flowId() + " работает: покрытие для него не"
                                    + " считается. У работающего потока непокрытое значение"
                                    + " приходит само — инцидентом по значению, со счётчиком"
                                    + " затронутых пар. Оговорка: поле, объявившее подстановку"
                                    + " значения по умолчанию, инцидента не поднимает, и по нему"
                                    + " покрытие не видно ниоткуда."));
            case CoverageOutcome.NotConfigured notConfigured ->
                    ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiError.of(
                            notConfigured.reason(),
                            "Flow " + notConfigured.flowId() + " has no stored configuration, and"
                                    + " coverage is computed against the stored document"));
            case CoverageOutcome.UnknownSelection unknown ->
                    ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(ApiError.of(
                            unknown.reason(),
                            "The stored document declares no selection '" + unknown.selection() + "'"));
            case CoverageOutcome.UnservedConnector unserved ->
                    ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(ApiError.of(
                            unserved.reason(),
                            "Side " + unserved.side() + " names connector '" + unserved.connector()
                                    + "', which this deployment does not serve"));
            case CoverageOutcome.NoCoverageResult none ->
                    ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiError.of(
                            none.reason(),
                            "No enumeration has run for selection '" + none.unit().selection()
                                    + "' side " + none.unit().side() + " — which is not the same"
                                    + " answer as 'nothing is uncovered'"));
            case CoverageOutcome.NoEnumerationInProgress none ->
                    ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiError.of(
                            none.reason(),
                            "No enumeration is in progress for selection '"
                                    + none.unit().selection() + "' side " + none.unit().side()));
            case CoverageOutcome.AccessDenied denied -> ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(ApiError.of(denied.reason(),
                            "Side " + denied.side() + " refused the read: " + denied.detail()
                                    + ". The enumeration stayed where it was and concluded nothing:"
                                    + " a refusal is never an exhausted listing"));
            case CoverageOutcome.SystemUnavailable unavailable ->
                    ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ApiError.of(
                            unavailable.reason(),
                            "Side " + unavailable.side() + " did not answer: "
                                    + unavailable.detail() + ". The cursor did not move"));
            case CoverageOutcome.Paged ignored -> throw new IllegalStateException(
                    "a paged enumeration answers its own success and delegates only refusals here");
            case CoverageOutcome.Cancelled ignored -> throw new IllegalStateException(
                    "a cancellation answers its own success");
        };
    }
}
