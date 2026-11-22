-- Перенос изменения связи на уже спаренную запись: база, против которой такое
-- изменение обнаруживается, носитель, который его довозит, и третий исход
-- ожидания.
--
-- Следующая свободная версия: `V26` занята отображаемым именем потока, `V27`
-- заявлена представлением `console-redesign`, `V28` — `polled-sides`. Версия
-- берётся за ними, а не в первый свободный номер, потому что номер, занятый
-- дважды, Flyway отвергает в развёртывании, а не в сборке.

-- Канонические связи пары — собственной частью снапшота, отличной от `fields`
-- (`CANON-10`, `D140`).
--
-- Почему не значениями внутри `fields`: там они хешировались бы и сравнивались
-- как обычные значения, а идентификатор цели на двух сторонах разный по
-- построению (D121) — каждая пара читалась бы как разошедшаяся на каждом
-- такте.
--
-- Почему идентификаторами **пар**, а не идентификаторами стороны: снапшот есть
-- база сравнения обеих сторон (`CANON-8`), и сторона в нём быть не должна.
-- Набор, записанный идентификаторами одной стороны, совпадает максимум с одной
-- из них, а вторая читается как разошедшаяся на каждом такте. Ссылки на
-- entity_pair.id внешним ключом здесь нет и быть не может: это значение внутри
-- jsonb, а не колонка, — и проверять её приходится разрешению, которое и так
-- ходит по `entity_pair`.
--
-- Nullable, и `NULL` ≠ пустой набор. `NULL` означает «связи этой пары ещё не
-- записаны» — то, что несёт каждая уже созданная пара, — а `'{}'` означает «у
-- этой записи связей нет». Прочтение `NULL` как отсутствия связей сняло бы на
-- противоположной стороне всё, что записала фаза связей загрузки, на первом же
-- такте и по всему объёму; прочтение пустого набора как «не записано» означало
-- бы, что первая связь, добавленная к записи без связей, записывается базой и
-- не переносится никогда. Та же форма, которой `V6` сделал `external_id_a/b`
-- nullable, чтобы «ещё не записано» отличалось от значения.
--
-- Без `default`: умолчание — это и есть то самое стирание различия, только
-- записанное в схеме.
alter table entity_pair
    add column links jsonb;

comment on column entity_pair.links is
    'Канонические связи пары: каноническое поле -> массив entity_pair.id целей '
        '(D140, CANON-10). NULL = связи ещё не записаны, ''{}'' = связей нет.';

-- Носитель того, что паре причитается по связям (`LINK-24`).
--
-- До этого изменения таблица означала «связи, которых создание не дало»: одна
-- строка на пару, заведённая загрузкой, закрытая фазой связей. Перенос
-- изменения связи на уже спаренную запись — работа установившегося режима, и
-- она причитается паре ровно так же, поэтому таблица обобщается, а не
-- форкается: второй носитель того же факта означал бы два прохода, два отчёта
-- о завершении и два места, где написано, что паре ещё предстоит записать.
--
-- Строка получает **происхождение**. Разбирая носитель, такт загрузки берёт
-- строки загрузки, такт опроса — строки применения: смешаны, они ломают отчёт
-- о завершении первичной загрузки (`IL-9.8`) — строку загрузки закрыл бы такт
-- опроса, и выборка отразилась бы готовой по признаку, который проверял другой
-- проход.
alter table link_attachment
    add column origin text not null default 'LOAD'
        constraint link_attachment_origin_is_known check (origin in ('LOAD', 'APPLICATION'));

-- Умолчание нужно было ровно на время `alter`: у существующих строк
-- происхождение одно, а новая строка обязана называть своё. Оставленное, оно
-- сделало бы «строку записал такт опроса» значением, которое можно не указать.
alter table link_attachment
    alter column origin drop default;

-- Перестаёт быть одной строкой на пару: у пары может быть и незакрытая строка
-- загрузки, и незакрытая строка применения.
--
-- Суррогатный ключ, а не составной (pair_id, origin): строка теперь
-- закрывается по себе, а не по паре, — и закрытых строк одного происхождения у
-- пары со временем становится много.
alter table link_attachment
    drop constraint link_attachment_pkey;
alter table link_attachment
    add column id uuid;
update link_attachment
    set id = pair_id
    where id is null;
alter table link_attachment
    alter column id set not null,
    add primary key (id);

-- Незакрытая строка у пары одна на происхождение, и это то, что делает «новое
-- чтение заменяет набор» (`LINK-26.1`) вставкой с `on conflict`, а не
-- чтением-и-обновлением. Частичный: закрытые строки копятся, и уникальность
-- по ним запретила бы паре получить вторую правку той же связи.
create unique index link_attachment_open_row_per_origin
    on link_attachment (pair_id, origin)
    where attached_at is null;

-- Тот же единственный скан фазы присоединения, что и раньше, но по своему
-- происхождению: иначе каждый проход вычитывал бы и чужие строки, чтобы их
-- отбросить.
drop index link_attachment_outstanding;
create index link_attachment_outstanding
    on link_attachment (flow_id, selection, origin, pair_id)
    where attached_at is null;

-- Цель связи, которую спаривает другой поток развёртывания (`LINK-23`).
--
-- Не ожидание: пара цели существует, она просто принадлежит другому потоку, а
-- `LinkResolver` ищет по `flow_id`. Отложенная пара не дождётся никого и через
-- TTL уйдёт в `ERROR` (D30) — перестанет синхронизироваться целиком из-за
-- связи, которую этот поток и не несёт. И не сводится к соседям:
-- `MATCH_AMBIGUOUS` про идентификатор, назвавший несколько записей **этого**
-- потока, `LINK_TARGET_SUPPRESSED` — про цель, подавленную правилом, правку
-- которого ждать можно.
--
-- Ограничение переписывается **целиком**, с полным литеральным списком: это
-- единственная форма, которой Postgres даёт расширить `check`. Приехавший
-- вторым обязан включить чужой код (`polled-sides` заявляет
-- `SKIP_REEVALUATION_SIDE_NOT_POLLED`) — иначе тот молча исчезнет из словаря, и
-- первая же вставка такого инцидента отвергнется в работающем развёртывании.
-- На момент этой миграции `polled-sides` не приехала, и её кода здесь нет.
--
-- Цена, которую называет docs/deployment.md вслед за `V25`: additive к `check`
-- не значит additive к `valueOf`. Старая jar-ка примет схему и упадёт на первой
-- же строке с новым кодом.
alter table sync_incident
    drop constraint sync_incident_classifier_is_known;
alter table sync_incident
    add constraint sync_incident_classifier_is_known check (classifier in (
        'USER_NOT_MAPPED', 'FIELD_MISSING', 'VALUE_NOT_MAPPED', 'DELETE_NOT_SUPPORTED',
        'DEPENDENCY_TIMEOUT', 'MATCH_AMBIGUOUS', 'TRANSFORM_ERROR', 'PERMISSION_DENIED',
        'RATE_LIMITED', 'ENTITY_RESTORED', 'CONCURRENT_MODIFICATION', 'REVISION_REPLAY_BLOCKED',
        'CREATE_UNCONFIRMED', 'LINK_TARGET_SUPPRESSED', 'LINK_TARGET_IN_ANOTHER_FLOW',
        'SKIP_REEVALUATION_FAILED', 'SKIP_REEVALUATION_RECORD_ABSENT',
        'SKIP_REEVALUATION_SELECTION_ABSENT', 'ATTACHMENT_CONTENT_INLINE',
        'BOTH_SIDES_DIVERGED'));

-- Третий исход ожидания (`LINK-26`).
--
-- `V10` объяснил в комментарии к собственной схеме, почему исходов два, а не
-- одна колонка `closed_at`: «разрешено» означает «зависимость появилась» и даёт
-- паре возобновиться, «заброшено» означает просрочку и уводит в `ERROR`.
-- «Связь передумали» — третий факт того же рода: возобновляться можно, но
-- зависимость не появлялась, и карточка пары обязана показывать именно это
-- (`INSP-5.1`). Сведённый к `resolved_at`, он был бы той самой склейкой двух
-- фактов в одну колонку, от которой схема отказалась при заведении таблицы.
alter table pending_operation
    add column withdrawn_at timestamptz;

alter table pending_operation
    drop constraint pending_operation_ends_once;
alter table pending_operation
    add constraint pending_operation_ends_once check (
        (case when resolved_at is null then 0 else 1 end)
            + (case when abandoned_at is null then 0 else 1 end)
            + (case when withdrawn_at is null then 0 else 1 end) <= 1);

-- И два читателя третьего исхода, без которых он виден только тому, кто его
-- пишет (`INSP-5.1`, `OPS-13`).
--
-- `v_deferred_stuck` присоединяет `pending_operation` по `resolved_at is null`
-- и про `abandoned_at` не знает намеренно: брошенное ожидание уводит пару в
-- `ERROR`, а представление отбирает `state = 'DEFERRED'`, так что такая строка
-- отсеивается сама. Снятие же пару **не двигает** — она остаётся отложенной по
-- остальным ожиданиям, — и снятые строки остались бы в выдаче навсегда: на паре
-- с одним действующим ожиданием оператор увидел бы N застрявших вместо одного,
-- и ни одно из снятых никогда бы не сдвинулось.
--
-- Представление пересоздаётся целиком: Postgres не даёт изменить условие
-- соединения на месте, а `create or replace view` не даёт менять состав
-- колонок — он здесь и не меняется.
drop view if exists v_deferred_stuck;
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
         join pending_operation o
              on o.pair_id = p.id and o.resolved_at is null and o.withdrawn_at is null
         join flow f on f.id = p.flow_id
where p.state = 'DEFERRED';
