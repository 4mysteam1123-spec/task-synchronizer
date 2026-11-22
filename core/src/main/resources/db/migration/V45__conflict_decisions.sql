-- Решения оператора по остаткам одной пары (`conflict-decisions`, D153, OPS-8).
--
-- Следующая свободная версия на момент реализации: `V44` занята колонками
-- частоты master в `v_flow_health`, `V28` — оставленная дыра, заполнять которую
-- нельзя (номер ниже уже применённого Flyway отвергает при старте узла).
--
-- ВНИМАНИЕ ПРИ ВЫКАТЕ: опасность V25 с другого конца. Всё ниже аддитивно для
-- `check`, но не для `ResolutionAction.valueOf` и `DiscardedValue.Kind.valueOf`:
-- узел прежней версии падает на первой же строке новой формы, которую запишет
-- узел этой. См. docs/deployment.md, *Upgrading*.

-- ПАРА — предмет решения, которое о ней одной (DEC-1). `REREAD_PAIR` относится к
-- паре и инцидента не называет (DEC-5); три другие новые формы называют и
-- инцидент, и пару: разрушительное решение уничтожает правку одной пары, и
-- держится это схемой, а не только конструктором, — строку пишет и рука по
-- runbook.
--
-- `on delete cascade`, как у инцидента (V18): решение о паре, которой больше
-- нет, нечем исполнять, а держать его ради истории — работа журнала
-- (`discarded_value`), который уничтоженное и хранит.
alter table resolution
    add column pair_id uuid references entity_pair (id) on delete cascade;

-- СУДЬБА РЕШЕНИЯ (DEC-7). `applied_at` отвечает «забрано тактом», эти колонки —
-- «чем кончилось», и это два вопроса с одним ответом на каждый. Появились
-- формы, которые такт может не исполнить: показанное устарело, направление
-- закрылось после подачи, документ перестал объявлять перенос удалений.
-- Молчание читается как «не сработало, нажму ещё», а повторное нажатие на
-- устаревшее решение уничтожает правку, которой оператор не видел.
--
-- Пишется на самом решении, а не в операторский журнал: тот о том, что сделал
-- человек, а это — что сделала платформа (D132).
alter table resolution
    add column outcome        text
        constraint resolution_outcome_is_known check (outcome in ('APPLIED', 'STALE', 'REFUSED')),
    -- Классифицированная причина `STALE` и `REFUSED`, закрытым словом, а не
    -- фразой: её показывают и по ней ищут, а фразу переформулируют.
    add column outcome_reason text,
    add column outcome_at     timestamptz,
    add constraint resolution_outcome_names_its_reason check (
        (outcome is null and outcome_reason is null and outcome_at is null)
            or (outcome = 'APPLIED' and outcome_reason is null and outcome_at is not null)
            or (outcome in ('STALE', 'REFUSED') and outcome_reason is not null and outcome_at is not null));

-- Уже записанные строки: у формы, которой нечему устаревать и неоткуда получить
-- отказ, применение и есть судьба (OPS-8). Не применённые остаются без судьбы.
update resolution
   set outcome = 'APPLIED', outcome_at = applied_at
 where applied_at is not null;

-- Полным литеральным списком: перечисленные заново, но не целиком, формы молча
-- исчезли бы.
alter table resolution
    drop constraint resolution_action_is_known;
alter table resolution
    add constraint resolution_action_is_known check (action in (
        'RETRY_CAUSE',
        'SKIP_REVISION',
        'REWIND_WATERMARK',
        -- Разовый master одного поля одной пары (DEC-2, D153).
        'TAKE_SIDE',
        -- Оспоренное удаление переносится: решение заменяет только
        -- невыполненное условие D76 (DEC-3).
        'CARRY_DELETION',
        -- Запись пересоздаётся перепривязкой пары (DEC-4, RST-4, D152).
        'RESTORE_RECORD',
        -- Долг перечитывания обеих сторон пары без инцидента (DEC-5, D150).
        'REREAD_PAIR'));

-- Предмет следует форме (OPS-8):
--   REWIND_WATERMARK — ни инцидента, ни пары;
--   REREAD_PAIR      — пара и не инцидент;
--   три разрушительно-исполняемые формы — инцидент и пара;
--   RETRY_CAUSE, SKIP_REVISION — инцидент и не пара: решение о причине, а не о
--   паре, и пару, которую оно двигает, называет инцидент.
alter table resolution
    drop constraint resolution_names_its_subject;
alter table resolution
    add constraint resolution_names_its_subject check (
        (action = 'REWIND_WATERMARK' and incident_id is null and pair_id is null)
            or (action = 'REREAD_PAIR' and incident_id is null and pair_id is not null)
            or (action in ('TAKE_SIDE', 'CARRY_DELETION', 'RESTORE_RECORD')
                and incident_id is not null and pair_id is not null)
            or (action in ('RETRY_CAUSE', 'SKIP_REVISION')
                and incident_id is not null and pair_id is null));

-- Что применяющая половина спрашивает о паре на каждом проходе, где есть
-- решение: взятые тактом и ещё не исполненные решения этой пары. Частичный — в
-- здоровом потоке таких строк нет, и индекс пуст.
create index resolution_open_on_pair
    on resolution (pair_id, created_at)
    where outcome is null
      and action in ('TAKE_SIDE', 'CARRY_DELETION', 'RESTORE_RECORD');

-- «Что решали по этой паре» — вопрос карточки пары.
create index resolution_by_pair on resolution (pair_id, created_at) where pair_id is not null;

-- УНИЧТОЖЕННОЕ РЕШЕНИЕМ ОПЕРАТОРА (DEC-8) — своими видами, и в счёт D73 оно не
-- входит: счётчик измеряет, как часто перевешивает ПРАВИЛО, а решение человека
-- исказило бы его так же, как пересчёт lookup (D103). Запросы runbook и
-- колонки `v_flow_health` (V44) перечисляют свои виды явно и потому новых не
-- видят; это держит тест рядом с `RunbookCountQueriesRunTest`.
--
-- Единица счёта — как у пары видов master: `OPERATOR_CHOICE` — строка на
-- событие, `OPERATOR_DELETION` — строка на поле уничтоженной записи с одним
-- моментом на событие (`CR-14.3`).
alter table discarded_value
    drop constraint discarded_value_kind_is_known;
alter table discarded_value
    add constraint discarded_value_kind_is_known check (kind in (
        'MASTER_RESOLUTION', 'MASTER_DELETION', 'REPLAY_STOPPED',
        'OPERATOR_CHOICE', 'OPERATOR_DELETION'));

-- ВОССТАНОВЛЕНИЕ ПО РЕШЕНИЮ ОПЕРАТОРА (DEC-4) — своей причиной пересоздания,
-- а не `MASTER_RESTORE`: поток может не объявлять ни master, ни `restore`, и
-- число восстановлений в `v_flow_health` (OCC-6) читает именно эту колонку.
-- Та же опасность `valueOf`, что выше: `RestoreReason`.
alter table former_external_id
    drop constraint former_external_id_reason_is_known;
alter table former_external_id
    add constraint former_external_id_reason_is_known
        check (reason in ('MASTER_RESTORE', 'RECORD_RETURNED', 'OPERATOR_RESTORE'));
