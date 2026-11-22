-- Строка здоровья потока обязана быть НАЗЫВАЕМОЙ (OPS-20).
--
-- Дашборд развёртывания читает `v_flow_health` по строке на поток и обновляется
-- сам (UI-16, UI-19). Назвать строку сегодня нечем: имя потока лежит колонкой
-- `flow.name` (V26), а у потока без имени показывается ярлык, выведенный из его
-- документа (UI-22) — и выводится он сегодня скачиванием документа целиком, по
-- документу на безымянный поток. Документы отгруженных потоков весят 57–207 КБ,
-- а сразу после обновления развёртывания безымянны ВСЕ потоки: на экране,
-- который перерисовывается по таймеру, это ровно та цена, ради избегания
-- которой здоровье и отдаётся одним чтением.
--
-- Отдаются СОСТАВНЫЕ ярлыка, а не склеенный ярлык, и это не экономия.
-- Склейка здесь была бы вторым вычислением того, что оболочка уже вычисляет
-- над открытым документом (D135), и первая же правка одного из двух разошлась
-- бы с другим молча — без отказа, без строки в логе и без единого красного
-- теста. Поэтому представление отдаёт ровно то, что оболочка читает с
-- документа: коннекторы сторон и ключи выборок.
--
-- Порядок в обоих перечнях — тот же, в котором его видит оболочка над
-- документом, и это тоже сознательно. Коннекторы упорядочены по метке стороны
-- (оболочка сортирует ключи `sides`), ключи выборок — в порядке хранения
-- jsonb, который и есть порядок, в котором `Object.keys()` перечислит объект,
-- собранный из прочитанного документа. Два пути к одному ярлыку обязаны
-- совпадать посимвольно, иначе поток, открытый с дашборда, назван иначе, чем
-- тот же поток на своём экране.
--
-- Миграция трогает ОДНО представление и ни одной таблицы: данных в ней нет,
-- backfill'а нет, и катится она в обе стороны — прежний jar новых колонок не
-- спрашивает, а `create or replace` сохраняет и имена, и типы, и порядок
-- существующих. Колонки поэтому добавлены в ХВОСТ: `create or replace view`
-- иного и не допускает, и это же свойство делает её безопасной.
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

       (select min(w.watermark) from watermark w where w.flow_id = f.id) as oldest_watermark,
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
            limit 1) = 'FLOW_STOPPED_BY_PLATFORM')                     as stopped_by_platform
from flow f;
