-- Строка здоровья потока различает «такт опроса падает» и «источник молчит»
-- (#90, уровень 3).
--
-- До этого единственным признаком был `last_polled_at` — максимум
-- `watermark.advanced_at` по сторонам. Такт, отравленный одной записью, падал
-- каждый интервал без единого инцидента, и различить его с тихим источником
-- можно было только по логу: на экране это было одно и то же значение, а
-- сторона, которая встала, пряталась за соседней, которая шла.
--
-- Падения самого такта сюда не входят, и это не пропуск: расписание живёт в
-- таблице планировщика и читается через его же API (как расхождение UI-2.2),
-- а не запросом по его внутренней таблице — перечень потоков отдаёт их в
-- строке задания `POLL_MERGE_TICK`.
--
-- Колонка добавлена В КОНЕЦ: `create or replace` сохраняет имена, типы и
-- порядок прежних колонок, поэтому миграция катится в обе стороны — прежний
-- jar читает представление, не зная о новых колонках. `last_polled_at` не
-- меняется.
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
               is distinct from 'false'::jsonb)                        as least_recently_polled_at
from flow f;
