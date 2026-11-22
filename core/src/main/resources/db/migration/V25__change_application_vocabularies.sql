-- Три закрытых перечисления, которые открывает применяющая половина
-- (`change-application`), и одна колонка, переставшая быть обязательной.
--
-- Все три расширяются, а не переопределяются: уже записанные строки не
-- меняются и не перечитываются. Цена централизованного словаря (D70) в том,
-- что новый код — это миграция; выгода в том, что кода, которого не знает
-- применяющий, не бывает, а значит не бывает и решения, которое молча никогда
-- не применится.

-- Обе стороны спаренной записи разошлись со снапшотом, и разрешить это нечем
-- (APL-5, OPS-5.3). На CONCURRENT_MODIFICATION не складывается: тот про гонку
-- между чтением и записью коннектора (D108) — про две записи, — а этот про
-- двух людей.
alter table sync_incident
    drop constraint sync_incident_classifier_is_known;
alter table sync_incident
    add constraint sync_incident_classifier_is_known check (classifier in (
        'USER_NOT_MAPPED', 'FIELD_MISSING', 'VALUE_NOT_MAPPED', 'DELETE_NOT_SUPPORTED',
        'DEPENDENCY_TIMEOUT', 'MATCH_AMBIGUOUS', 'TRANSFORM_ERROR', 'PERMISSION_DENIED',
        'RATE_LIMITED', 'ENTITY_RESTORED', 'CONCURRENT_MODIFICATION', 'REVISION_REPLAY_BLOCKED',
        'CREATE_UNCONFIRMED', 'LINK_TARGET_SUPPRESSED',
        'SKIP_REEVALUATION_FAILED', 'SKIP_REEVALUATION_RECORD_ABSENT',
        'SKIP_REEVALUATION_SELECTION_ABSENT', 'ATTACHMENT_CONTENT_INLINE',
        'BOTH_SIDES_DIVERGED'));

-- Откат watermark как названное решение оператора (APL-7, OPS-8.4).
--
-- Единственная форма, которая относится к **потоку**, а не к инциденту:
-- применение её не заканчивается переработкой одной пары. Поэтому же
-- `incident_id` перестаёт быть обязательным — заставить оператора назвать
-- посторонний инцидент значило бы, что такт по дороге ещё и повторит его пару
-- и проштампует его версией, чего никто не просил.
alter table resolution
    alter column incident_id drop not null;

alter table resolution
    drop constraint resolution_action_is_known;
alter table resolution
    add constraint resolution_action_is_known check (action in (
        'RETRY_CAUSE',
        'SKIP_REVISION',
        'REWIND_WATERMARK'));

-- Форма и её предмет связаны в схеме, а не только в конструкторе: строку
-- пишет и рука по runbook. Решение об инциденте обязано его называть, а откат
-- обязан не называть — иначе «относится к потоку» держалось бы только на том,
-- что никто не заполнил колонку.
alter table resolution
    add constraint resolution_names_its_subject check (
        (action = 'REWIND_WATERMARK' and incident_id is null)
            or (action <> 'REWIND_WATERMARK' and incident_id is not null));

-- Откат, который такт выполнил: с границей и причиной, которые назвал человек
-- (APL-7, OPS-12). Отдельное действие, а не DECISION_ACCEPTED: то говорит, что
-- решение принято, а это — что курсор действительно сдвинут назад, и лента, по
-- которой нельзя отличить одно от другого, хуже отсутствующей.
alter table operator_journal
    drop constraint operator_journal_action_is_known;
alter table operator_journal
    add constraint operator_journal_action_is_known check (action in (
        'FLOW_CREATED',
        'FLOW_STARTED',
        'FLOW_STOPPED',
        'FLOW_STOPPED_BY_PLATFORM',
        'CONFIGURATION_REPLACED',
        'DECISION_ACCEPTED',
        'WATERMARK_REWOUND'));
