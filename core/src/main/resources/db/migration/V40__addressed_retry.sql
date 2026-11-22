-- Вердикт по инциденту пары — задолженное адресное перечитывание, а не перевод
-- состояния (`addressed-retry`, D150, issue #92).
--
-- Следующая свободная версия на момент реализации: `V39` занята проходом
-- повторного создания, `V28` — оставленная дыра, заполнять которую нельзя.

-- ДОЛГ ПЕРЕЧИТЫВАНИЯ (`PAIR-26`): момент, с которого запись этой стороны
-- задолжала прохождение через применяющую половину, либо NULL — долга нет.
--
-- Ставит его только вердикт по инциденту пары (`RETRY_CAUSE`, `SKIP_REVISION`,
-- тяга D69) под локом потока; снимает ответ — прохождение записи этой стороны по
-- чтению, сделанному после постановки, либо названный исход адресного чтения
-- (`CD-23`). Существующим парам миграция долга не ставит: открытые до неё
-- инциденты получают его новым решением (docs/deployment.md, *Upgrading*).
alter table entity_pair
    add column reread_owed_a timestamptz,
    add column reread_owed_b timestamptz;

-- Шаг перечитывания выбирает долги потока, самые старые первыми, с `LIMIT` в
-- запросе. `least` пропускает NULL, так что ключ — самый старый долг пары.
-- Частичный: в здоровом потоке долгов нет, и индекс пуст.
create index entity_pair_reread_owed
    on entity_pair (flow_id, (least(reread_owed_a, reread_owed_b)))
    where reread_owed_a is not null or reread_owed_b is not null;

-- `REREAD_FAILED` (`OPS-27`): задолженное адресное чтение отвергнуто постоянным
-- отказом, который коннектор не назвал. Не складывается на `WRITE_REFUSED`: там
-- отказано в записи, здесь не прочитана запись источника.
--
-- Полным литеральным списком: перечисленные заново, но не целиком, коды молча
-- исчезли бы.
--
-- ВНИМАНИЕ ПРИ ВЫКАТЕ: additive к `check` не значит additive к `valueOf`. Узел
-- прежней версии падает на первой же строке с новым кодом. См.
-- docs/deployment.md, *Upgrading*.
alter table sync_incident
    drop constraint sync_incident_classifier_is_known;
alter table sync_incident
    add constraint sync_incident_classifier_is_known check (classifier in (
        'USER_NOT_MAPPED', 'FIELD_MISSING', 'VALUE_NOT_MAPPED', 'DELETE_NOT_SUPPORTED',
        'DEPENDENCY_TIMEOUT', 'MATCH_AMBIGUOUS', 'TRANSFORM_ERROR', 'PERMISSION_DENIED',
        'RATE_LIMITED', 'ENTITY_RESTORED', 'CONCURRENT_MODIFICATION', 'REVISION_REPLAY_BLOCKED',
        'CREATE_UNCONFIRMED', 'CREATE_REFUSED', 'LINK_TARGET_SUPPRESSED', 'LINK_TARGET_IN_ANOTHER_FLOW',
        'SKIP_REEVALUATION_FAILED', 'SKIP_REEVALUATION_RECORD_ABSENT',
        'SKIP_REEVALUATION_SELECTION_ABSENT', 'ATTACHMENT_CONTENT_INLINE',
        'BOTH_SIDES_DIVERGED', 'DELETE_CONTESTED',
        'ATTACHMENT_TOO_LARGE', 'ATTACHMENT_CONTENT_MISSING', 'ATTACHMENT_TRANSFER_REFUSED',
        'COMMENT_READ_REFUSED', 'COMMENT_TRANSFER_REFUSED', 'COMMENT_UNCONFIRMED',
        'WRITE_REFUSED', 'REREAD_FAILED'));

-- ПРАВИЛО «РЕШЕНО» (`OPS-10`) — в одном месте. Строку инцидента отвечает
-- решение, применённое позже её последнего срабатывания: записанное по ней
-- самой, либо `RETRY_CAUSE`, записанное по любой строке той же причины
-- (классификатор и отпечаток) в этом потоке. Читают его и удержания
-- (`SyncIncidentRepository`), и сводка по причинам (`v_incidents_by_cause`):
-- два списания одного условия разошлись бы на первой правке одного из них.
--
-- Принятое, но не применённое решение — намерение, а не ответ: пару двигает
-- такт, который его применяет, и у остановленного потока тактов нет.
create function sync_incident_is_decided(
    p_flow_id       uuid,
    p_incident_id   uuid,
    p_classifier    text,
    p_fingerprint   text,
    p_last_seen_at  timestamptz)
returns boolean
language sql
stable
as $$
    select exists (
        select 1
          from resolution r
          join sync_incident decided on decided.id = r.incident_id
         where r.flow_id = p_flow_id
           and r.applied_at is not null
           and r.applied_at > p_last_seen_at
           and (decided.id = p_incident_id
                or (r.action = 'RETRY_CAUSE'
                    and decided.classifier = p_classifier
                    and decided.cause_fingerprint = p_fingerprint)))
$$;

-- Применён ли по причине хоть один `RETRY_CAUSE` — то, что отличает «решения не
-- было» от «решение было, и ничего не сработало снова» (`OPS-23.12`).
create function sync_cause_was_retried(
    p_flow_id      uuid,
    p_classifier   text,
    p_fingerprint  text)
returns boolean
language sql
stable
as $$
    select exists (
        select 1
          from resolution r
          join sync_incident decided on decided.id = r.incident_id
         where r.flow_id = p_flow_id
           and r.applied_at is not null
           and r.action = 'RETRY_CAUSE'
           and decided.classifier = p_classifier
           and decided.cause_fingerprint = p_fingerprint)
$$;

-- Сводка по причинам получает два числа (`OPS-23`, D150), посчитанных здесь, а
-- не в показывающей стороне:
--
--   `pairs_reread_owed` — пары причины, на стороне инцидента которых стоит долг
--   перечитывания. Инцидент без стороны считается по любой стороне пары.
--
--   `pairs_refired_after_decision` — пары, чей инцидент не отвечен применённым
--   решением, по тому же правилу «решено», что читают удержания; NULL, если по
--   причине не применено ни одного `RETRY_CAUSE`.
--
-- Колонки добавлены В КОНЕЦ: `create or replace` сохраняет имена, типы и
-- порядок прежних, поэтому `v_flow_health`, читающая `pairs`, не пересобирается,
-- а прежний jar читает представление, не зная о новых колонках.
create or replace view v_incidents_by_cause as
select i.flow_id,
       i.classifier,
       i.cause_fingerprint,
       -- Одна из деталей этой причины — они одинаковы по построению, потому что
       -- отпечаток берётся именно с неё.
       min(i.cause_detail::text)   as cause_detail,
       -- Число задетых пар: то самое, что считает порог (OPS-11).
       count(distinct i.pair_id)   as pairs,
       sum(i.occurrences)          as occurrences,
       min(i.first_seen_at)        as first_seen_at,
       max(i.last_seen_at)         as last_seen_at,
       count(distinct i.pair_id) filter (
           where case i.side
                     when 'A' then p.reread_owed_a
                     when 'B' then p.reread_owed_b
                     else coalesce(p.reread_owed_a, p.reread_owed_b)
                 end is not null)  as pairs_reread_owed,
       case when sync_cause_was_retried(i.flow_id, i.classifier, i.cause_fingerprint)
            then count(distinct i.pair_id) filter (
                where not sync_incident_is_decided(
                    i.flow_id, i.id, i.classifier, i.cause_fingerprint, i.last_seen_at))
       end                         as pairs_refired_after_decision
from sync_incident i
         left join entity_pair p on p.id = i.pair_id
where i.open
group by i.flow_id, i.classifier, i.cause_fingerprint;
