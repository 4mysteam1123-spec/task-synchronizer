-- Четыре представления разбора (D72, OPS-13).
--
-- Они не украшение над экранами: OPS-1 требует, чтобы разбор оставался
-- возможен, когда HTTP-поверхность выключена, — и тогда эти представления и
-- есть весь инструмент. Каждое отвечает на вопрос, по которому названо,
-- запросом к нему одному, без ручных джойнов: разбор идёт под отказом, а это
-- момент, когда составлять запрос по нормализованной схеме дороже всего.

-- Что открыто прямо сейчас (OPS-13).
--
-- Строка `sync_incident` уже денормализована (D67), так что здесь почти нечего
-- добавлять — и в этом смысл: представление не пересобирает факт, а даёт ему
-- имя и порядок. Добавлено ровно то, чего в строке нет и что оператор
-- спрашивает следом: состояние пары (пара всё ещё стоит или уже прошла) и
-- сколько решений по этому инциденту уже принято.
create view v_incidents_open as
select i.id,
       i.flow_id,
       i.selection,
       i.pair_id,
       -- Уровень выводится из наличия пары, а не хранится: два поля, которые
       -- могут разойтись, однажды разойдутся (OPS-3).
       case when i.pair_id is null then 'FLOW' else 'PAIR' end as level,
       i.side,
       i.external_id_a,
       i.external_id_b,
       i.url_a,
       i.url_b,
       i.classifier,
       i.cause_detail,
       i.occurrences,
       i.first_seen_at,
       i.last_seen_at,
       i.config_version,
       p.state                                                 as pair_state,
       (select count(*) from resolution r where r.incident_id = i.id) as decisions_taken
from sync_incident i
         left join entity_pair p on p.id = i.pair_id
where i.open;

-- Есть ли всплеск конкретной причины (OPS-13.1).
--
-- Группировка по классификатору и причине, а не по одному классификатору:
-- «сто FIELD_MISSING» — это либо одна опечатка на ста записях, либо сто разных
-- полей, и это два совершенно разных разбора. Различает их отпечаток детали,
-- который и есть вторая половина ключа идемпотентности (OPS-4).
create view v_incidents_by_cause as
select flow_id,
       classifier,
       cause_fingerprint,
       -- Одна из деталей этой причины — они одинаковы по построению, потому что
       -- отпечаток берётся именно с неё.
       min(cause_detail::text)     as cause_detail,
       -- Число задетых пар: то самое, что считает порог (OPS-11).
       count(distinct pair_id)     as pairs,
       -- И масштаб срабатываний, который у порога не спрашивается, но отвечает
       -- на «подействовало ли исправление».
       sum(occurrences)            as occurrences,
       min(first_seen_at)          as first_seen_at,
       max(last_seen_at)           as last_seen_at
from sync_incident
where open
group by flow_id, classifier, cause_fingerprint;

-- Операционная сводка потока (OPS-13).
--
-- Первое, что открывают: сколько пар в каком состоянии, что открыто, где стоит
-- загрузка и насколько свеж watermark.
--
-- **Колонки частоты срабатываний master-разрешения (D73) здесь нет, и это
-- решение, а не упущение.** Её источника не существует до `conflict-resolution`.
-- Пустая колонка читалась бы как «конфликтов нет», и дашборд, построенный на
-- ней, соврал бы молча; отсутствующая колонка ломает запрос, который её
-- спрашивает. Её приезд принадлежит `conflict-console` и записан в
-- docs/deployment.md, чтобы дашборд не строился на её отсутствии.
create view v_flow_health as
select f.id                                                            as flow_id,
       f.state                                                         as desired_state,
       f.config_version,
       -- Объявлен ли порог, и какой. NULL означает «не объявлен», то есть
       -- поток сам не останавливается ни при каком объёме (OPS-11.2) — и это
       -- видно, а не молчит.
       (f.config -> 'incidentThreshold' ->> 'pairsPerCause')::int      as threshold_pairs_per_cause,

       (select count(*) from sync_incident i
         where i.flow_id = f.id and i.open)                            as incidents_open,
       (select count(*) from sync_incident i
         where i.flow_id = f.id and i.open and i.pair_id is null)      as incidents_open_flow_level,
       (select count(distinct (i.classifier, i.cause_fingerprint)) from sync_incident i
         where i.flow_id = f.id and i.open)                            as causes_open,
       -- Худшая причина против порога: ровно то число, по которому поток
       -- останавливается.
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
       -- Доли выполнения здесь нет и не будет: общего числа записей источника
       -- платформа не знает, перечисление курсорное (OPS-14).
       (select count(*) from load_progress l
         where l.flow_id = f.id and l.page_cursor is null)             as sides_drained,
       (select count(*) from load_progress l where l.flow_id = f.id)   as sides_with_progress,

       -- Возраст самого отставшего watermark потока. Положение лежит в таблице
       -- и одинаково на любом узле, в отличие от отставания, которое CD-12
       -- публикует метрикой процесса (OPS-14).
       (select min(w.watermark) from watermark w where w.flow_id = f.id) as oldest_watermark,
       (select max(w.advanced_at) from watermark w where w.flow_id = f.id) as last_polled_at
from flow f;

-- Застрявшее ожидание — одной строкой, а не двумя (OPS-13.2, D30).
--
-- Обе стороны одного ожидания: строка отложенной операции и пара, стоящая
-- из-за неё в `DEFERRED`. TTL у них один и тот же параметр потока, а не два, и
-- поданные порознь они читаются как две проблемы, тогда как это одна.
--
-- Сам TTL здесь не вычисляется: он объявлен в документе потока секцией
-- `deferredWork`, значение по умолчанию знает читающий её код, и второе место,
-- где это значение написано, разошлось бы с первым. Отдаётся возраст ожидания
-- и объявленный TTL, если он объявлен; сравнивает их тот, кто читает.
create view v_deferred_stuck as
select p.flow_id,
       p.id                                                       as pair_id,
       p.selection,
       p.external_id_a,
       p.external_id_b,
       p.deferred_from,
       p.state_entered_at                                         as deferred_at,
       o.id                                                       as operation_id,
       o.dependency,
       o.recorded_at                                              as waiting_since,
       f.config -> 'deferredWork' ->> 'ttl'                       as declared_ttl
from entity_pair p
         join pending_operation o on o.pair_id = p.id and o.resolved_at is null
         join flow f on f.id = p.flow_id
where p.state = 'DEFERRED';
