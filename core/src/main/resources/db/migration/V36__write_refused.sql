-- #90, APL-9.3: `WRITE_REFUSED` — the receiving system refused a write to one
-- record, permanently, and the connector could not name why. Filed against the
-- pair, which goes to ERROR, while the poll cycle goes on; before it, such a
-- refusal raised no incident at all and failed the whole tick every interval.
--
-- Полным литеральным списком, как в V33: перечисленные заново, но не целиком,
-- коды молча исчезли бы.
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
        'CREATE_UNCONFIRMED', 'LINK_TARGET_SUPPRESSED', 'LINK_TARGET_IN_ANOTHER_FLOW',
        'SKIP_REEVALUATION_FAILED', 'SKIP_REEVALUATION_RECORD_ABSENT',
        'SKIP_REEVALUATION_SELECTION_ABSENT', 'ATTACHMENT_CONTENT_INLINE',
        'BOTH_SIDES_DIVERGED', 'DELETE_CONTESTED',
        'ATTACHMENT_TOO_LARGE', 'ATTACHMENT_CONTENT_MISSING', 'ATTACHMENT_TRANSFER_REFUSED',
        'COMMENT_READ_REFUSED', 'COMMENT_TRANSFER_REFUSED', 'COMMENT_UNCONFIRMED',
        'WRITE_REFUSED'));
