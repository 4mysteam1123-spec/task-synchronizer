-- Отказ принимающей системы на `create` (`create-refusal`, D149, issue #85).
--
-- Следующая свободная версия на момент реализации: `V36` занята `WRITE_REFUSED`,
-- `V37` — самым давним опросом в `v_flow_health`, `V28` — оставленная дыра,
-- заполнять которую нельзя. Изменение сначала взяло `V36` и разошлось с `main`
-- ровно так, как предупреждает AGENTS.md: номер берётся в момент слияния, а не
-- бронируется.

-- ОТМЕТКА ОТВЕРГНУТОГО СОЗДАНИЯ (`PAIR-25`). Пара в `PENDING` без двойника
-- означает «двойник мог быть создан» (`IL-8.2`) — и той же строкой выражает
-- «система отказала, ничего не создано». Отличить второе от первого может только
-- коннектор, в момент ответа, и эта колонка — где его ответ сохраняется. По ней,
-- и только по ней, путь создания вправе выдать для пары второй `create`
-- (`IL-21`).
--
-- Ставит её только та единица работы, что получила названный отказ, вместе с
-- переходом `PENDING -> ERROR`; повтор (`PAIR-24`) её сохраняет, фиксация
-- двойника снимает. Иного писателя нет — ни решения оператора, ни прямой записи
-- по runbook: отметка разрешает второй `create`, и поставленная без отказа в
-- руках она ставит на кон тихий дубликат (F13). Строки, записанные до этой
-- миграции, отметки не получают: вывести её задним числом нечем.
alter table entity_pair
    add column create_refused_at timestamptz;

-- Проход повторного создания выбирает помеченные пары потока и выборки, по
-- возрастанию отметки. Частичный индекс: в здоровом потоке таких строк нет, и
-- индекс пуст.
create index entity_pair_awaiting_refused_creation
    on entity_pair (flow_id, selection, create_refused_at)
    where create_refused_at is not null;

-- `CREATE_REFUSED` (`OPS-25`): система ответила на `create` названным отказом,
-- двойник не создан, и это известно. Не складывается на `CREATE_UNCONFIRMED` —
-- тот отправляет искать запись, которая, возможно, есть, а этот чинить причину,
-- по которой её нет.
--
-- Полным литеральным списком, включая коды, заявленные не приехавшими
-- изменениями: перечисленные заново, но не целиком, они молча исчезли бы.
--
-- ВНИМАНИЕ ПРИ ВЫКАТЕ: additive к `check` не значит additive к `valueOf`. Узел
-- прежней версии падает на первой же строке с новым кодом, и она появляется,
-- как только запущен хотя бы один узел новой. См. docs/deployment.md,
-- *Upgrading*.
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
        'WRITE_REFUSED'));
