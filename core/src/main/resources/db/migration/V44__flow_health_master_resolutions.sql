-- Строка здоровья потока получает частоту master-разрешений и число
-- восстановлений (`conflict-console`, OCC-2, OCC-6, D73, N9).
--
-- Номер взят в момент реализации: следующий свободный после `V43`.
--
-- ИСТОЧНИК ОДИН — ПОДТВЕРЖДЁННЫЕ СТРОКИ ЖУРНАЛА, И ЕДИНИЦА — СОБЫТИЕ (`CR-14`,
-- `CR-14.3`). Второго счётчика рядом с журналом не заводится. Разрешение master и
-- остановка поревизионного пакета — строка на событие (`RR-6`, D113), поэтому по
-- полю считаются строки этих двух видов. Перенесённое удаление пишет строку на
-- КАЖДОЕ поле уничтоженной записи с одним моментом, поэтому оно — одно событие
-- `(pair_id, at)` в счёте потока и не входит в счёт по полю вовсе: это событие
-- записи, а не поля. Ровно так считает SQL из runbook, и тест держит, что
-- колонка и runbook дают одно число на одних строках.
--
-- Поля под cross-flow lookup (D103) в счёт не входят: они выведены из-под
-- сравнения §6.1, и строка о них — не перевес master над чьей-то правкой.
-- Признак читается из документа (`kind: crossFlowLookup` в `canonFields` любой
-- стороны выборки строки).
--
-- ОКНО — `master.alert.window`, если объявлено, иначе всё время. Порог —
-- `master.alert.eventsPerField`, применяемый к каждому полю отдельно; флаг —
-- худшее поле ВЫШЕ порога. Без ключа порога нет и флаг ложен, без умолчания
-- (D131): умолчание поменяло бы поведение работающего развёртывания при
-- обновлении.
--
-- Окно разбирается функцией, а не приведением на месте: документ, подсунутый
-- мимо пути сохранения, иначе уронил бы чтение ВСЕГО развёртывания на одном
-- кривом значении. Принимается ровно то, что принимает схема секции (дни и
-- время, без месяцев — `Duration` и `interval` меряют месяц по-разному; не
-- больше шести цифр в составной). Шесть цифр — не вкус, а диапазон: `P3000000D`
-- приводится к `interval`, но `now()` минус он — уже `timestamp out of range`,
-- а `P9999999999D` не приводится вовсе. Наибольшее окно в шесть цифр на
-- составную — около 2 855 лет, и вычитание остаётся в пределах.
--
-- Порог по той же причине читается только в пределах `int` и только целым:
-- `3000000000` прошёл бы `::int` отказом `integer out of range` на каждом
-- чтении представления и в такте, подтверждающем событие (`MasterAlertWarning`).
-- Вне диапазона — «порога нет», как и любое значение, которое путь сохранения
-- не принял бы.
--
-- Колонки добавлены В КОНЕЦ, как в V37: `create or replace` сохраняет прежние
-- колонки, и прежний jar читает представление, не зная о новых.

create function master_alert_window(config jsonb) returns interval
    language sql immutable as
$$
select case
           when w ~ '^P(\d{1,6}D)?(T(\d{1,6}H)?(\d{1,6}M)?(\d{1,6}S)?)?$' and w ~ '\d' and w !~ 'T$'
               then w::interval
           end
from (select case when jsonb_typeof(config -> 'master' -> 'alert' -> 'window') = 'string'
                  then config -> 'master' -> 'alert' ->> 'window' end as w) s
$$;

create function master_alert_events_per_field(config jsonb) returns int
    language sql immutable as
$$
select case
           when n between 1 and 2147483647 and n = trunc(n)
               and master_alert_window(config) is not null
               then n::int
           end
from (select case when jsonb_typeof(config -> 'master' -> 'alert' -> 'eventsPerField') = 'number'
                  then (config -> 'master' -> 'alert' ->> 'eventsPerField')::numeric end as n) s
$$;

-- Поле, которым управляет cross-flow lookup (D103), — по объявлению в любой
-- стороне выборки. Документ без такой структуры отвечает «нет», а не отказом.
create function is_cross_flow_lookup_field(config jsonb, selection text, canon_field text)
    returns boolean
    language sql immutable as
$$
select coalesce(bool_or(s.value -> 'canonFields' -> canon_field ->> 'kind' = 'crossFlowLookup'), false)
from jsonb_each(case
                    when jsonb_typeof(config -> 'selections' -> selection -> 'mappings') = 'object'
                        then config -> 'selections' -> selection -> 'mappings' end) s
where jsonb_typeof(s.value) = 'object'
$$;

-- Счёт событий master-разрешения ОДНОГО поля потока за окно — единственное
-- определение этого числа. Его читают представление (худшее поле) и такт,
-- подтвердивший событие (строка `WARN` над порогом, OCC-2): два запроса рядом
-- разошлись бы молча при первой правке любого из них.
create function master_field_events(flow uuid, field text) returns bigint
    language sql stable as
$$
select count(*)
from discarded_value d
         join flow f on f.id = d.flow_id
where d.flow_id = flow
  and d.canon_field = field
  and d.confirmed_at is not null
  and d.kind in ('MASTER_RESOLUTION', 'REPLAY_STOPPED')
  and not is_cross_flow_lookup_field(f.config, d.selection, d.canon_field)
  and (master_alert_window(f.config) is null or d.at >= now() - master_alert_window(f.config))
$$;

create or replace view v_flow_health as
select f.id                                                            as flow_id,
       f.state                                                         as desired_state,
       f.config_version,
       (f.config -> 'incidentThreshold' ->> 'pairsPerCause')::int      as threshold_pairs_per_cause,

       (select count(*) from sync_incident i
         where i.flow_id = f.id and i.open)                            as incidents_open,
       (select count(*) from sync_incident i
         where i.flow_id = f.id and i.open and i.pair_id is null)      as incidents_open_flow_level,
       (select count(distinct (i.classifier, i.cause_fingerprint)) from sync_incident i
         where i.flow_id = f.id and i.open)                            as causes_open,
       (select max(c.pairs) from v_incidents_by_cause c
         where c.flow_id = f.id)                                       as worst_cause_pairs,
       (select count(*) from resolution r
         where r.flow_id = f.id and r.applied_at is null)              as decisions_pending,

       (select count(*) from entity_pair p where p.flow_id = f.id)     as pairs,
       (select count(*) from entity_pair p
         where p.flow_id = f.id and p.state = 'PENDING')               as pairs_pending,
       (select count(*) from entity_pair p
         where p.flow_id = f.id and p.state = 'SYNCED')                as pairs_synced,
       (select count(*) from entity_pair p
         where p.flow_id = f.id and p.state = 'SKIPPED')               as pairs_skipped,
       (select count(*) from entity_pair p
         where p.flow_id = f.id and p.state = 'DEFERRED')              as pairs_deferred,
       (select count(*) from entity_pair p
         where p.flow_id = f.id and p.state = 'ERROR')                 as pairs_error,
       (select count(*) from entity_pair p
         where p.flow_id = f.id and p.state = 'NEEDS_ATTENTION')       as pairs_needs_attention,
       (select count(*) from entity_pair p
         where p.flow_id = f.id and p.state = 'DELETED')               as pairs_deleted,

       (select coalesce(sum(l.records_read), 0) from load_progress l
         where l.flow_id = f.id)                                       as records_read,
       (select coalesce(sum(l.records_written), 0) from load_progress l
         where l.flow_id = f.id)                                       as records_written,
       (select count(*) from load_progress l
         where l.flow_id = f.id and l.page_cursor is null)             as sides_drained,
       (select count(*) from load_progress l where l.flow_id = f.id)   as sides_with_progress,

       -- Строка стороны, объявленной `polled: false`, в самую раннюю отметку
       -- не входит (CD-20.3). Признак — булев `false` и только он, как его
       -- читает конверт (`FlowConfigEnvelope.polled`): строка "false" схемой
       -- отвергается, а отсутствующий ключ — это умолчание `true`.
       (select min(w.watermark) from watermark w
         where w.flow_id = f.id
           and (f.config -> 'sides' -> w.side -> 'polled')
               is distinct from 'false'::jsonb)                        as oldest_watermark,
       (select max(w.advanced_at) from watermark w where w.flow_id = f.id) as last_polled_at,

       -- Имя, ЗАДАННОЕ ЧЕЛОВЕКОМ (FAPI-17), или NULL. NULL — не пробел в
       -- колонке, а состояние, в котором UI-22 разрешает показать производный
       -- ярлык с оговоркой «имя не задано».
       f.name                                                          as name,
       -- Составные ярлыка. `case ... end` без `else` даёт NULL, а
       -- строгий jsonb_each на NULL возвращает НОЛЬ строк вместо отказа, —
       -- поэтому поток без документа (заведён, документ ещё не подан)
       -- отдаёт пустые составные, а не роняет чтение всего развёртывания.
       (select jsonb_agg(s.value ->> 'connector' order by s.key)
          from jsonb_each(case when jsonb_typeof(f.config -> 'sides') = 'object'
                               then f.config -> 'sides' end) s
         where jsonb_typeof(s.value -> 'connector') = 'string')        as side_connectors,
       (select jsonb_agg(t.key)
          from jsonb_each(case when jsonb_typeof(f.config -> 'selections') = 'object'
                               then f.config -> 'selections' end) t)   as selection_keys,
       -- Остановила ли поток САМА ПЛАТФОРМА по достижении порога (OPS-11.3), а
       -- не оператор рукой. Читается из журнала — из записи, которую платформа
       -- делает, останавливая поток (OPS-12.1), — и именно из ПОСЛЕДНЕГО
       -- действия над состоянием: платформенная остановка где-то в истории
       -- ничего не говорит о потоке, который с тех пор запустили снова.
       --
       -- Вывести это сравнением худшей причины с порогом было бы дешевле и
       -- неверно: у потока, который оператор остановил сам в момент, когда
       -- порог заодно достигнут, строка сказала бы, что его остановила
       -- платформа, — а «запустить и посмотреть» дало бы противоположное.
       -- `flow.state` несёт ЖЕЛАЕМОЕ состояние и этих двух не различает вовсе;
       -- ради их различения журнал и заведён.
       (f.state = 'STOPPED' and (
           select j.action from operator_journal j
            where j.flow_id = f.id
              and j.action in ('FLOW_STARTED', 'FLOW_STOPPED', 'FLOW_STOPPED_BY_PLATFORM')
            order by j.at desc, j.id desc
            limit 1) = 'FLOW_STOPPED_BY_PLATFORM')                     as stopped_by_platform,

       -- Самый давний УСПЕШНЫЙ опрос среди опрашиваемых сторон (#90).
       -- `last_polled_at` выше — максимум, и сторона, чей такт падает каждый
       -- интервал, прячется за соседней, которая опрашивается исправно;
       -- `advanced_at` пишется только тактом, прошедшим свою сторону целиком
       -- (CD-19), поэтому минимум по нему — то, что отстало. Неопрашиваемая
       -- сторона исключена тем же признаком, что и в `oldest_watermark`
       -- (CD-20.3): её строка заморожена её собственным решением.
       (select min(w.advanced_at) from watermark w
         where w.flow_id = f.id
           and (f.config -> 'sides' -> w.side -> 'polled')
               is distinct from 'false'::jsonb)                        as least_recently_polled_at,

       -- Частота master-разрешений (OCC-2, D73): события за окно по потоку,
       -- худшее поле и его счёт, порог и флаг превышения.
       coalesce(fields.events, 0)
       + (select count(distinct (d.pair_id, d.at)) from discarded_value d
         where d.flow_id = f.id and d.confirmed_at is not null
           and d.kind = 'MASTER_DELETION'
           and (master_alert_window(f.config) is null
                or d.at >= now() - master_alert_window(f.config)))       as master_events,
       worst.canon_field                                               as worst_master_field,
       coalesce(worst.events, 0)                                       as worst_master_field_events,
       master_alert_events_per_field(f.config)                         as master_alert_events_per_field,
       case when master_alert_window(f.config) is not null
            then f.config -> 'master' -> 'alert' ->> 'window' end       as master_alert_window,
       coalesce(worst.events > master_alert_events_per_field(f.config), false)
                                                                       as master_alert_exceeded,

       -- Восстановления сущности (OCC-6, D152): все причины, за то же окно или
       -- за всё время. Порога нет: это редкий необратимый факт, а не частота.
       (select count(*) from former_external_id r
         where r.flow_id = f.id
           and (master_alert_window(f.config) is null
                or r.at >= now() - master_alert_window(f.config)))       as restores
from flow f
         left join lateral (
    select sum(e.events)::bigint as events
    from (select master_field_events(f.id, c.canon_field) as events
          from (select distinct d.canon_field
                from discarded_value d
                where d.flow_id = f.id
                  and d.confirmed_at is not null
                  and d.kind in ('MASTER_RESOLUTION', 'REPLAY_STOPPED')) c) e) fields on true
         left join lateral (
    select c.canon_field, master_field_events(f.id, c.canon_field) as events
    from (select distinct d.canon_field
          from discarded_value d
          where d.flow_id = f.id
            and d.confirmed_at is not null
            and d.kind in ('MASTER_RESOLUTION', 'REPLAY_STOPPED')) c
    where master_field_events(f.id, c.canon_field) > 0
    order by events desc, c.canon_field
    limit 1) worst on true;
