-- Журнал прежних номеров восстановленных записей (`entity-restore`, D77, D152,
-- `RST-6`).
--
-- Номер взят в момент реализации: следующий свободный после `V41`. Заранее
-- его не бронировали — номер ниже уже применённого Flyway отвергает при старте
-- узла, а не в сборке.
--
-- ПОЧЕМУ ЖУРНАЛ, А НЕ КОЛОНКА НА ПАРЕ. Колонка `restored_from_*` затиралась бы
-- повторным восстановлением той же пары, а удаления видны раз в сутки (D75), так
-- что повтор вероятен. Прежний номер — единственное, что оператор знает о
-- пропавшей записи, поэтому строки только добавляются.
--
-- Строка же говорит двери создания, что пара в `PENDING` без номера этой стороны
-- ждёт ПЕРЕсоздания, а не создания (`IL-23`): пара, которую сюда внесли, иначе
-- неотличима от свежего резервирования, а вторую колонку на паре заводить ради
-- этого незачем — признак выводится из журнала.
--
-- Частота восстановлений по правилу master для D73 — агрегат по строкам причины
-- `MASTER_RESTORE` (`RST-6`); колонку в `v_flow_health` ставит `conflict-console`.
create table former_external_id
(
    id          uuid primary key,
    flow_id     uuid        not null references flow (id),
    selection   text        not null,

    -- БЕЗ ВНЕШНЕГО КЛЮЧА на `entity_pair`, по той же причине, что у
    -- `discarded_value` (V35): вычистка надгробия по сроку хранения сносит строку
    -- пары, и с каскадом ушла бы последняя запись о том, что было (`RST-6.2`).
    -- Записано словами, потому что иначе читается как недосмотр.
    pair_id     uuid        not null,

    side        text        not null
        constraint former_external_id_side_is_a_label check (side in ('A', 'B')),

    -- Номер записи, которой на этой стороне больше нет.
    external_id text        not null,

    at          timestamptz not null,

    -- `MASTER_RESTORE` — исход правила master «master правил, слейв удалил»
    -- (`CR-5`, `RST-2`); `RECORD_RETURNED` — запись вернулась под надгробие на
    -- противоположной стороне (`RST-3`). Закрытый словарь: значение, которого не
    -- знает ни один читатель, — причина, которую никто не покажет.
    reason      text        not null
        constraint former_external_id_reason_is_known
            check (reason in ('MASTER_RESTORE', 'RECORD_RETURNED'))
);

-- Поиск пары по прежнему номеру через всё развёртывание (`INSP-17`), в форме
-- индексов V24.
create index former_external_id_by_identifier on former_external_id (external_id);

-- Карточка пары и дверь создания читают строки одной пары.
create index former_external_id_by_pair on former_external_id (pair_id, at);

comment on table former_external_id is
    'Прежние номера восстановленных записей: только пополняется, без FK на entity_pair и без срока хранения (RST-6, D152).';
