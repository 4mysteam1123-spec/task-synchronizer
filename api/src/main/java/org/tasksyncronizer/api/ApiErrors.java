package org.tasksyncronizer.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.tasksyncronizer.core.flowadmin.ConcurrentFlowStateChangeException;
import org.tasksyncronizer.core.flowadmin.IllegalFlowStateTransitionException;
import org.tasksyncronizer.core.conflictdecisions.DecisionRefusal;
import org.tasksyncronizer.core.conflictdecisions.DecisionRefusedException;
import org.tasksyncronizer.core.operatorconsole.IncompleteResolutionException;
import org.tasksyncronizer.core.operatorconsole.UnknownIncidentException;
import org.tasksyncronizer.core.operatorconsole.RetryNotApplicableException;
import org.tasksyncronizer.core.operatorconsole.UnknownResolutionActionException;
import org.tasksyncronizer.core.orchestration.UnknownFlowException;

/**
 * Отказы, доходящие до поверхности исключением, — в том же машиночитаемом
 * виде, что и отказы, доходящие исходом (FAPI-6).
 *
 * <p><b>Одна на все HTTP-поверхности этого артефакта, а не на управление
 * потоками.</b> Разбор без управления потоками — поддерживаемое развёртывание
 * (OPS-17.1), и класс, поднимавшийся условием {@code
 * tasksyncronizer.admin-api.enabled}, оставлял его без единого
 * {@code @RestControllerAdvice}: любая ошибка консоли возвращала дефолтное тело
 * Spring без поля {@code reason}, которое поверхность обещает. Обработка ошибок
 * одной способности не может держаться на бине другой, выключаемом чужим флагом.
 *
 * <p>Нужен потому, что код причины есть свойство отказа, а не того, каким
 * способом отказ добрался до транспорта. Без этого класса всё, что не прошло
 * через {@link org.tasksyncronizer.core.flowadmin.FlowAdminOutcome}, уходило бы
 * наружу ответом Spring по умолчанию: голый 500 без поля {@code reason} на
 * проигранной гонке за состоянием, голый 400 на теле, которое не разобрать, —
 * то есть ровно те ответы, из-за которых вызывающему пришлось бы разбирать
 * текст.
 *
 * <p><b>Ни один обработчик не кладёт в ответ текст исключения.</b> Он
 * записывается в лог, а вызывающему достаётся код причины и предложение, что
 * делать дальше: сообщение исключения строится из того, что сказала внешняя
 * система или драйвер базы, и платформа про себя заявляет, что секретов не
 * носит (N10, D90–D91).
 */
@RestControllerAdvice
public class ApiErrors {

    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    /**
     * Поток исчез между двумя запросами одной операции — удалён другим
     * оператором или другим узлом.
     *
     * <p>Тот же код причины, что и у исхода {@code UnknownFlow}: вызывающему
     * важно, что потока нет, а не то, на каком шаге это выяснилось.
     */
    @ExceptionHandler(UnknownFlowException.class)
    public ResponseEntity<ApiError> unknownFlow(UnknownFlowException e) {
        LOG.warn("Flow {} was gone by the time the request reached it", e.flowId());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("UNKNOWN_FLOW", "No flow " + e.flowId()));
    }

    /**
     * Проигранная гонка за желаемым состоянием: 409, а не 500.
     *
     * <p>Именно тот случай, на который ссылается FAPI-4.3, — вызывающий не
     * дождался ответа и повторил запрос, — и повтор поверх него завершится
     * успехом: поток к тому моменту уже в запрошенном состоянии, а повтор
     * установленного состояния есть успех, а не конфликт.
     */
    @ExceptionHandler(ConcurrentFlowStateChangeException.class)
    public ResponseEntity<ApiError> concurrentStateChange(ConcurrentFlowStateChangeException e) {
        LOG.warn("Concurrent change of flow {}'s desired state", e.flowId(), e);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of("CONCURRENT_STATE_CHANGE",
                        "Another change of flow " + e.flowId() + "'s desired state committed first."
                                + " Re-read the flow and ask again"));
    }

    /** Перехода нет в закрытом множестве (D126) — ошибка, а не молчаливое бездействие. */
    @ExceptionHandler(IllegalFlowStateTransitionException.class)
    public ResponseEntity<ApiError> illegalTransition(IllegalFlowStateTransitionException e) {
        LOG.warn("Refused flow state transition", e);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of("ILLEGAL_STATE_TRANSITION", e.getMessage()));
    }

    /**
     * Тело запроса не разобрать — не JSON, или не то состояние.
     *
     * <p>Сообщение исключения наружу не идёт: оно несёт кусок присланного тела,
     * которое поверхность отражала бы обратно вызывающему.
     */
    /**
     * Решение по инциденту, которого нет: 404, а не 500.
     *
     * <p>Тот же случай, что и несуществующий поток, и по той же причине
     * отдельным типом: идентификатор написал вызывающий, и отличить его ошибку
     * от дефекта службы обязана поверхность, а не читатель журнала.
     */
    @ExceptionHandler(UnknownIncidentException.class)
    public ResponseEntity<ApiError> unknownIncident(UnknownIncidentException e) {
        LOG.warn("A decision names incident {}, which this deployment has no row for", e.incidentId());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of("UNKNOWN_INCIDENT", "No incident " + e.incidentId()));
    }

    /**
     * Форма решения, которой нет в закрытом множестве (D115): 400, а не 500.
     *
     * <p>Сообщение отдаётся целиком, и это не исключение из правила выше: его
     * текст порождён платформой и состоит из имени, которое прислал сам
     * вызывающий, и перечисления допустимых форм — ровно того, что нужно, чтобы
     * запрос исправить.
     */
    @ExceptionHandler(UnknownResolutionActionException.class)
    public ResponseEntity<ApiError> unknownAction(UnknownResolutionActionException e) {
        LOG.debug("A decision names an unknown form of resolution", e);
        return ResponseEntity.badRequest()
                .body(ApiError.of("UNKNOWN_RESOLUTION_ACTION", e.getMessage()));
    }

    /**
     * Повтор причины, которую повтор по построению не исправляет (OPS-26): 409,
     * а не 202 и не 500.
     *
     * <p>Запрос составлен верно — к этому инциденту он неприменим, поэтому
     * конфликт, а не 400. Принятым он был бы помечен применённым, ничего не
     * сдвинув. Сообщение порождено платформой: оно называет причину и то, куда
     * оператору идти вместо повтора.
     */
    @ExceptionHandler(RetryNotApplicableException.class)
    public ResponseEntity<ApiError> retryNotApplicable(RetryNotApplicableException e) {
        LOG.debug("A retry names a cause no retry can fix: {}", e.classifier());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of("RETRY_NOT_APPLICABLE", e.getMessage()));
    }

    /**
     * Решение об одной паре, отклонённое при подаче (DEC-2 … DEC-5): 409 с кодом
     * отказа в {@code reason}, а пары, которой нет, — 404.
     *
     * <p>Код — сам отказ, а не общий «не применимо»: оператору по-разному идти
     * от «направление закрыто» и от «поток не объявляет перенос удалений», и
     * ветвиться по тексту сообщения поверхность не обещает. Ничего не записано —
     * ни решения, ни записи в журнале.
     */
    @ExceptionHandler(DecisionRefusedException.class)
    public ResponseEntity<ApiError> decisionRefused(DecisionRefusedException e) {
        LOG.debug("A decision about one pair was refused on submission: {}", e.refusal());
        HttpStatus status = e.refusal() == DecisionRefusal.NO_SUCH_PAIR
                ? HttpStatus.NOT_FOUND
                : HttpStatus.CONFLICT;
        return ResponseEntity.status(status).body(ApiError.of(e.refusal().name(), e.getMessage()));
    }

    /**
     * Решение, не несущее того, чего требует его форма (APL-7.2, D115).
     *
     * <p>400, а не 500, и по той же причине, что и соседи: оператор пропустил
     * границу отката или ревизию, и это исправляется запросом, а не чтением
     * лога службы. Обрабатывается по собственному типу, а не по
     * {@code IllegalArgumentException}: тот приходит и из дефекта, и отвечать
     * на оба одинаково значит скрыть второй.
     */
    @ExceptionHandler(IncompleteResolutionException.class)
    public ResponseEntity<ApiError> incompleteDecision(IncompleteResolutionException e) {
        LOG.debug("A decision does not carry what its form requires", e);
        return ResponseEntity.badRequest()
                .body(ApiError.of("INCOMPLETE_RESOLUTION", e.getMessage()));
    }

    @ExceptionHandler(UnknownPairStateException.class)
    public ResponseEntity<ApiError> unknownPairState(UnknownPairStateException e) {
        LOG.debug("A listing names a state outside D12", e);
        return ResponseEntity.badRequest().body(ApiError.of("UNKNOWN_PAIR_STATE", e.getMessage()));
    }

    @ExceptionHandler(MalformedPeriodException.class)
    public ResponseEntity<ApiError> malformedPeriod(MalformedPeriodException e) {
        LOG.debug("A listing names a period start that is not an instant", e);
        return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_PERIOD", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> malformed(HttpMessageNotReadableException e) {
        LOG.debug("Unreadable request body", e);
        return ResponseEntity.badRequest().body(malformedBody());
    }

    /**
     * Тело этого отказа — одно на все пути поверхности.
     *
     * <p>Путь, читающий тело вручную ради {@link StrictDocumentParser}, до
     * обработчика выше не доходит и отвечает этим же значением: иначе на одно и
     * то же условие поверхность отвечала бы двумя разными телами в зависимости
     * от того, каким способом читалось тело, — а вызывающий об этом различии не
     * знает и знать не должен.
     */
    static ApiError malformedBody() {
        return ApiError.of("MALFORMED_REQUEST",
                "The request body could not be read as the JSON this path expects");
    }

    /**
     * Всё остальное: отказы самого веб-слоя — тем статусом, который они уже
     * несут, а дефекты — как дефекты.
     *
     * <p>Существует не ради того, чтобы что-то скрыть, а ради формы ответа:
     * иначе часть путей поверхности отвечала бы телом, у которого нет поля
     * {@code reason}, и вызывающий, ветвящийся по коду причины, ломался бы
     * именно там, где ему хуже всего. Текст исключения остаётся в логе.
     *
     * <p><b>Отказы, у которых статус уже есть, сохраняют его.</b> Несуществующий
     * путь, неподходящий метод, неприемлемый тип содержимого — это {@link
     * ErrorResponse}-ы Spring, и их статус выбран верно; превращать их в 500
     * значило бы сообщать о дефекте сервиса там, где ошибся вызывающий. Код
     * причины у них выводится из статуса, а не изобретается: коды FAPI-6
     * принадлежат отказам предметной области, и путать их с {@code NOT_FOUND}
     * от диспетчера незачем.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> unexpected(Exception e) {
        if (e instanceof ErrorResponse carried) {
            HttpStatusCode status = carried.getStatusCode();
            LOG.debug("The web layer refused a request with {}", status, e);
            return ResponseEntity.status(status).body(ApiError.of(
                    reasonOf(status),
                    "The request was refused by the web layer before it reached a flow"));
        }
        LOG.error("Unhandled failure on an HTTP surface of this deployment", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiError.of("INTERNAL_ERROR",
                        "The request failed for a reason this surface does not classify;"
                                + " the service log carries it"));
    }

    private static String reasonOf(HttpStatusCode status) {
        HttpStatus known = HttpStatus.resolve(status.value());
        return known != null ? known.name() : "HTTP_" + status.value();
    }
}
