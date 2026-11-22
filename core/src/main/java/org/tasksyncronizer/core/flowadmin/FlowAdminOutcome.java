package org.tasksyncronizer.core.flowadmin;

import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowJobKind;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Чем закончилась операция жизненного цикла потока.
 *
 * <p>Один запечатанный тип на все операции, а не по типу на операцию: отказы у
 * них общие — поток неизвестен, поток активен, конфигурации нет, — и
 * поверхность отображает каждый в свой код причины ровно один раз (FAPI-6).
 * Разложенные по операциям, те же отказы пришлось бы отображать столько раз,
 * сколько есть операций, и первое же расхождение между двумя отображениями
 * ничем бы не проявилось.
 *
 * <p>{@link Refusal#reason()} — машиночитаемый код, по которому вызывающий
 * отличает «исправить документ» от «остановить поток», «починить
 * развёртывание» и «повторить позже», не разбирая текст сообщения.
 */
public sealed interface FlowAdminOutcome {

    /**
     * Отказ, у которого есть код причины.
     *
     * <p>Коды — часть контракта поверхности, а не деталь реализации: их читает
     * программа, поэтому переименование кода ломает вызывающего так же, как
     * переименование пути.
     */
    sealed interface Refusal extends FlowAdminOutcome {

        String reason();
    }

    /** Поток заведён; идентификатор выдал сервер (FAPI-2). */
    record Created(UUID flowId) implements FlowAdminOutcome {

        public Created {
            Objects.requireNonNull(flowId, "flowId");
        }
    }

    /** Документ сохранён и записан в историю; версия продвинулась (FAPI-3.1, FC-7). */
    record ConfigurationSaved(long version) implements FlowAdminOutcome {
    }

    /**
     * Проверенный документ не содержит нарушений: сохранение приняло бы его
     * (FAPI-13.1). Ничего при этом не сохранено — проверка ничего не пишет.
     */
    record DocumentValid() implements FlowAdminOutcome {
    }

    /** Поток переведён в активное состояние, и его задания стоят в расписании (FAPI-4.1). */
    record Started(long configVersion, Set<FlowJobKind> scheduled) implements FlowAdminOutcome {

        public Started {
            scheduled = Set.copyOf(Objects.requireNonNull(scheduled, "scheduled"));
        }
    }

    /** Поток остановлен; его документ, прогресс и пары не тронуты (FAPI-4.2, FA-6). */
    record Stopped(UUID flowId) implements FlowAdminOutcome {

        public Stopped {
            Objects.requireNonNull(flowId, "flowId");
        }
    }

    /**
     * Отображаемое имя потока задано, изменено или снято (FAPI-18).
     *
     * <p>Оба имени названы, потому что оба нужны записи журнала: переименование
     * — единственное действие, после которого прежние строки журнала ссылаются
     * на имя, которого больше нет (OPS-12.4).
     *
     * @param previousName имя, которое поток носил до этого, или {@code null},
     *                     если имени не было
     * @param name         имя, которое поток носит теперь, или {@code null},
     *                     если имя сняли
     */
    record Renamed(UUID flowId, String previousName, String name) implements FlowAdminOutcome {

        public Renamed {
            Objects.requireNonNull(flowId, "flowId");
        }
    }

    /** Поток удалён — за ним не стояло ни одного факта синхронизации (FAPI-9.1). */
    record Deleted(UUID flowId) implements FlowAdminOutcome {

        public Deleted {
            Objects.requireNonNull(flowId, "flowId");
        }
    }

    /**
     * Документ не прошёл валидацию. Ничего не сохранено, история не пополнена
     * (FAPI-3.3, FAPI-8.2).
     *
     * @param violations все найденные нарушения, а не первое из них
     */
    record DocumentRejected(List<ConfigViolation> violations) implements Refusal {

        public DocumentRejected {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        }

        @Override
        public String reason() {
            return "DOCUMENT_REJECTED";
        }
    }

    /**
     * По потоку идёт перечисление покрытия маппинга, и документ на это время
     * неподвижен (FAPI-3.5, D146).
     *
     * <p>Вторая причина отказа рядом с «поток активен», и не та же самая:
     * поток остановлен, правка ему разрешена по состоянию, — держит документ
     * <em>идущее</em> перечисление, потому что какие натуральные значения
     * встретятся, решает документ. Подмена его посреди прохода сделала бы
     * накопленное на одной странице несравнимым с накопленным на следующей, и
     * не проявилась бы ни одним отказом.
     *
     * <p>Отказ обязан называть, что именно его держит, и указывать на отмену:
     * иначе он тупик без выхода — вкладку закрыли, проход остался, документ не
     * правится никем и никогда. Второй выход — срок от последней запрошенной
     * страницы (`COV-13`), и порознь ни одного из двух не хватает.
     *
     * @param enumerations идущие перечисления: по каким выборкам и сторонам и
     *                     когда начаты. Пустым не бывает — отказа без причины
     *                     не существует
     */
    record CoverageEnumerationInProgress(UUID flowId, List<RunningCoveragePass> enumerations)
            implements Refusal {

        public CoverageEnumerationInProgress {
            Objects.requireNonNull(flowId, "flowId");
            enumerations = List.copyOf(Objects.requireNonNull(enumerations, "enumerations"));
            if (enumerations.isEmpty()) {
                throw new IllegalArgumentException(
                        "an enumeration holds this document, and the refusal has to name which");
            }
        }

        @Override
        public String reason() {
            return "COVERAGE_ENUMERATION_IN_PROGRESS";
        }
    }

    /** Конфигурацию правит только остановленный поток (FAPI-3.2, Р4). */
    record FlowIsActive(UUID flowId) implements Refusal {

        public FlowIsActive {
            Objects.requireNonNull(flowId, "flowId");
        }

        @Override
        public String reason() {
            return "FLOW_IS_ACTIVE";
        }
    }

    /** Запускать нечего: у потока нет сохранённой конфигурации (FAPI-4.4, FA-1.4). */
    record NotConfigured(UUID flowId) implements Refusal {

        public NotConfigured {
            Objects.requireNonNull(flowId, "flowId");
        }

        @Override
        public String reason() {
            return "FLOW_NOT_CONFIGURED";
        }
    }

    /** Такого потока нет; поверхность его не заводит по ходу дела (FA-1.5). */
    record UnknownFlow(UUID flowId) implements Refusal {

        public UnknownFlow {
            Objects.requireNonNull(flowId, "flowId");
        }

        @Override
        public String reason() {
            return "UNKNOWN_FLOW";
        }
    }

    /** Сторона называет коннектор, которого это развёртывание не обслуживает (FA-2). */
    record UnservedConnector(SideLabel side, String connector) implements Refusal {

        public UnservedConnector {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(connector, "connector");
        }

        @Override
        public String reason() {
            return "UNSERVED_CONNECTOR";
        }
    }

    /**
     * Внешняя система не ответила или не приняла учётные данные коннектора
     * (CONN-22, FA-9). Единственный отказ этого списка, на который правильный
     * ответ — «повторить позже».
     *
     * @param detail тип отказа коннектора, и намеренно не его текст: этот исход
     *               уходит в тело HTTP-ответа, а текст коннектор строит из
     *               того, что бросила клиентская библиотека, — из URI запроса
     *               со строкой параметров или из страницы входа, отданной
     *               неаутентифицированному вызову. Ядро секретов не носит
     *               (N10, D90–D91), поэтому сказанное внешней системой
     *               остаётся в строке лога, которую пишет активация.
     */
    record SystemUnavailable(SideLabel side, String connector, String detail) implements Refusal {

        public SystemUnavailable {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(connector, "connector");
            Objects.requireNonNull(detail, "detail");
        }

        @Override
        public String reason() {
            return "SYSTEM_UNAVAILABLE";
        }
    }

    /**
     * Настоящая гонка двух сохранений: второе началось до фиксации первого
     * (FAPI-7.1). Молча разрешить её нельзя — один из документов исчез бы, не
     * оставив следа.
     */
    record ConcurrentSave(long currentVersion) implements Refusal {

        @Override
        public String reason() {
            return "CONCURRENT_SAVE";
        }
    }

    /**
     * За потоком стоит факт синхронизации — сохранённая конфигурация либо хотя
     * бы одна строка {@code entity_pair} (FAPI-9.2). Оба условия названы, а не
     * сведены в одно: оператору надо знать, что именно держит поток.
     */
    record FlowCarriesSyncFacts(UUID flowId, boolean configured, boolean paired) implements Refusal {

        public FlowCarriesSyncFacts {
            Objects.requireNonNull(flowId, "flowId");
        }

        @Override
        public String reason() {
            return "FLOW_CARRIES_SYNC_FACTS";
        }
    }

    /**
     * На поток ссылается строка, которую удаление не убирает: прогресс
     * загрузки, прогресс переигрывания ревизий, отложенная операция, ожидание
     * привязки ссылки (FAPI-9.2).
     *
     * <p>Отдельно от {@link FlowCarriesSyncFacts}, потому что отвечает на него
     * не поверхность, а база: внешний ключ знает про каждую таблицу,
     * ссылающуюся на {@code flow}, включая те, которых ещё нет. Проверка по
     * конфигурации и парам остаётся первой — она называет причину словами,
     * которые что-то значат оператору, — а этот отказ ловит остаток, и ловит
     * его как названную причину, а не как нарушение ограничения, дошедшее до
     * вызывающего пятисотым кодом.
     *
     * @param detail имя ограничения, которое отказало, — по нему находится
     *               таблица, всё ещё держащая поток
     */
    record FlowStillReferenced(UUID flowId, String detail) implements Refusal {

        public FlowStillReferenced {
            Objects.requireNonNull(flowId, "flowId");
            Objects.requireNonNull(detail, "detail");
        }

        @Override
        public String reason() {
            return "FLOW_STILL_REFERENCED";
        }
    }

    /**
     * Такое имя уже носит другой поток развёртывания (FAPI-19.1).
     *
     * <p>Сравнение — по нормализованному значению: краевые пробелы обрезаны,
     * регистр не учитывается, применена нормализация Unicode NFC. Основание то
     * же, ради чего имя заводится: «Продукты» и «продукты» оператор в перечне
     * не различит, а кириллица с составными символами даёт две строки,
     * выглядящие одинаково и не равные побайтно.
     *
     * <p>Отказ относится только к именам, <b>заданным человеком</b>: потоки без
     * имени показываются производным из документа ярлыком, а производное именем
     * не является и в уникальности не участвует.
     */
    record FlowNameTaken(UUID flowId, String name) implements Refusal {

        public FlowNameTaken {
            Objects.requireNonNull(flowId, "flowId");
            Objects.requireNonNull(name, "name");
        }

        @Override
        public String reason() {
            return "FLOW_NAME_TAKEN";
        }
    }

    /**
     * Предложенное имя именем быть не может (FAPI-17).
     *
     * <p>Пустая строка — и строка, пустая после обрезки краёв, — именем не
     * является: «не задано» есть состояние, в котором показывающая сторона
     * вправе показать производный из документа ярлык (UI-22), и пустое имя дало
     * бы третье состояние, на экране от него неотличимое. Снять имя можно, и
     * делается это {@code null}, а не пустой строкой, — чтобы «снимаю» и
     * «ошибся при вводе» не приходили одним и тем же запросом.
     *
     * <p>Сюда же попадает имя длиннее того, что поверхность принимает. Предел
     * не назван требованием и взят из свойства хранилища: уникальность держит
     * btree-индекс, а он отказывает на слишком длинном значении отказом базы,
     * который дошёл бы до вызывающего пятисотым кодом.
     *
     * @param detail чем именно имя не годится — вызывающий ветвится по коду
     *               причины, а человек читает это
     */
    record FlowNameUnusable(UUID flowId, String detail) implements Refusal {

        public FlowNameUnusable {
            Objects.requireNonNull(flowId, "flowId");
            Objects.requireNonNull(detail, "detail");
        }

        @Override
        public String reason() {
            return "FLOW_NAME_UNUSABLE";
        }
    }

    /**
     * Желаемое состояние потока изменилось между чтением и записью: другой
     * оператор или другой узел успел раньше (FAPI-4).
     *
     * <p>Отказ, а не тихий успех: переход, принятый поверх чужого, означал бы,
     * что один из двух запросов исчез, не оставив следа. Правильный ответ на
     * него — перечитать поток и повторить запрос; в частности, повтор
     * проигравшей остановки увидит уже остановленный поток и завершится
     * успехом (FAPI-4.3).
     */
    record ConcurrentStateChange(UUID flowId, FlowState expected) implements Refusal {

        public ConcurrentStateChange {
            Objects.requireNonNull(flowId, "flowId");
            Objects.requireNonNull(expected, "expected");
        }

        @Override
        public String reason() {
            return "CONCURRENT_STATE_CHANGE";
        }
    }
}
