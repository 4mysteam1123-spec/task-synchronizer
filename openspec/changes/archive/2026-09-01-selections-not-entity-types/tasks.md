## 1. Конверт и схема документа

- [x] 1.1 `core/src/main/resources/flowconfig/envelope-schema.json`: `entityTypes` → `selections`, включая `required` и текст описания, который сегодня опровергает имя ключа
- [x] 1.2 `FlowConfigEnvelope`: константа `ENTITY_TYPES` → `SELECTIONS`, методы и параметры `entityType` → `selection`
- [x] 1.3 `SectionLevel.ENTITY_TYPE` → `SectionLevel.SELECTION`, вместе с javadoc, объясняющим, почему уровней два
- [x] 1.4 `SectionValidator`: обход уровня по новому ключу; проверить, что документ с `entityTypes` отклоняется с указанием этого ключа (FC-3.4), а не молча читается как поток без выборок
- [x] 1.5 Тест на FC-3.4: документ со старым ключом уровня и документ со старым ключом секции отклоняются по имени; синонима нет

## 2. Секция `selection` → `scope`

- [x] 2.1 `core/.../selection/SelectionSections.java` → `ScopeSections.java`, `SELECTION_KEY` → `SCOPE_KEY` со значением `scope`
- [x] 2.2 `FlowSelection`: чтение секции по новому ключу; сигнатура `of(envelope, selection)`; `scopeFor(side)` не меняется
- [x] 2.3 Пакет `core/.../selection/` и способность `flow-selection` **не** переименовываются (решение по префиксу `SEL`); проверить, что в javadoc пакета это сказано, а не подразумевается

## 3. Контракт коннектора

- [x] 3.1 `Connector.discoverSchema(String entityType)` → `discoverSchema(String selection)`; сократить javadoc, который сегодня объясняет, что «entity type» — не тип
- [x] 3.2 `ConnectorSchema.entityType` → `ConnectorSchema.selection`, включая фабрику `of(...)`
- [x] 3.3 `EntityDraft.type()` → `EntityDraft.selection()`
- [x] 3.4 `ConnectorContractTestSuite`: переименовать проверки непрозрачности метки; смысл проверок не менять
- [x] 3.5 `connectors/sfera-tasks` и `connectors/ms-tfs`: сигнатуры и их тесты (3 файла)

## 4. Схема базы данных

- [x] 4.1 `V15__rename_entity_type_to_selection.sql`: четыре `alter table … rename column` для `entity_pair`, `load_progress`, `revision_replay_progress`, `link_attachment` — **плюс пятый, не предусмотренный design.md**: у `load_progress` уже есть колонка `selection` (V11, канонический вид scope-дескриптора курсора), поэтому имя сначала освобождается переименованием `selection` → `scope_descriptor`
- [x] 4.2 В комментарии миграции зафиксировать, что индексы и первичные ключи переименования не требуют — ни одно их имя слова `type` не содержит
- [x] 4.3 `./gradlew :core:generateJooq`

## 5. Ядро: остальные обращения

- [x] 5.1 `core/.../flowconfig/` (7 файлов)
- [x] 5.2 `core/.../initialload/` (16 файлов)
- [x] 5.3 `core/.../mapping/` (9 файлов)
- [x] 5.4 `core/.../connector/` (5 файлов, помимо задач группы 3)
- [x] 5.5 `core/.../links/` (4 файла), `core/.../pair/` (3 файла), `core/.../activation/` (2 файла), `core/.../selection/` (3 файла)
- [x] 5.6 `app/src/main` — проводка Spring (10 файлов вместе с тестами)
- [x] 5.7 Тесты `core/src/test` (57 файлов) и `app/src/test`: переименование обращений и ключей в JSON-фикстурах

## 6. Конфигурация потока и документация

- [x] 6.1 `config/flows/sfera-tfs-milestone/flow.json`: `entityTypes` → `selections`, `selection` → `scope`
- [x] 6.2 `docs/flow-configuration.md` (7 упоминаний), `docs/connector-authoring.md` (4), `docs/mapping-configuration.md` (1), `docs/sync-platform-diagrams.md` (3)
- [x] 6.3 `docs/tfs-sfera-field-mapping.md` (20 упоминаний) — аналитическая таблица; проверить каждое: часть из них говорит о типах задач «Сферы» и TFS, а не об уровне документа, и переименованию не подлежит
- [x] 6.4 `docs/sync-platform-requirements-v2.0.md` (14 упоминаний) плюс обе правки D78: формулировка («тип сущности именует выборку, адресуемую на каждой стороне конфигурацией самого потока») и сторона в ключе (`load_progress` — `(flow_id, selection, side, scope)`; то же причитается `watermark`)
- [x] 6.5 `AGENTS.md`: строки инвентаря и конвенций, включая абзац «An entity type names a selection…», который после переименования сокращается; добавить факт «версии документа до этого изменения не поддерживаются, синонима нет»

## 7. Спецификации способностей (правятся механически)

- [x] 7.1 `openspec/specs/initial-load/spec.md` (26 упоминаний)
- [x] 7.2 `openspec/specs/flow-selection/spec.md` (11) — включая имя `SEL-3`, которое после правки перестаёт опровергать имя ключа и начинает описывать, чем выборка адресуется
- [x] 7.3 `openspec/specs/links-attachments/spec.md` (10)
- [x] 7.4 `openspec/specs/tfs-sfera-milestone-flow/spec.md` (7)
- [x] 7.5 `openspec/specs/flow-activation/spec.md` (6)
- [x] 7.6 `openspec/specs/sfera-tasks-connector/spec.md` (5) и `openspec/specs/connector-contract/spec.md` (5)
- [x] 7.7 `openspec/specs/ms-tfs-connector/spec.md` (4) и `openspec/specs/entity-pair-lifecycle/spec.md` (4)
- [x] 7.8 `openspec/specs/mapping-config/spec.md` (3)
- [x] 7.9 `openspec/specs/flow-config/spec.md` **не править руками** — он придёт дельтой этого изменения при архивации. Исключения, которых дельта покрыть не может: `## Purpose` (не требование) и **заголовки** сценариев FC-3.1–3.3 и FC-5.5 — openspec сопоставляет сценарии по имени и читает переименованный сценарий как удалённый, синтаксиса переименования сценария у него нет; тела остаются за дельтой. `FC-1` добавлен в дельту как MODIFIED, потому что его сценарий называет уровень

## 8. Проверка полноты

- [x] 8.1 `./gradlew build` зелёный на чистой сборке
- [x] 8.2 Поиск `entityType|entity_type|ENTITY_TYPE|EntityType` по `core/src`, `connectors/*/src`, `app/src`, `config/`, `docs/` и `openspec/specs/` возвращает только намеренные вхождения: сама `V15` и DDL применённых миграций `V2`–`V12`, которые она переименовывает (переписать их — значит оставить `V15` без того, что она переименовывает, на чистой базе); `targetEntityType` — снятое `untyped-link-targets` имя ключа, отклоняемое по имени; `LegacyDocumentKeysTest`, единственное место, где прежние написания выписаны намеренно; и `openspec/specs/flow-config/spec.md`, который придёт дельтой (8.9)
- [x] 8.3 Поиск ключа секции `"selection"` по `core/src`, `connectors/*/src`, `app/src` и `config/` возвращает пусто (имя пакета `selection` и класс `FlowSelection` остаются и под этот поиск не попадают)
- [x] 8.4 Убедиться, что **не тронуты**: `connectors/sfera-tasks/src/test/resources/recorded/` (поле `entityTypesStatusModels` — имя поля «Сферы» в зафиксированном ответе её API), `openspec/changes/archive/`, каталоги `build/` и `bin/` — проверено `git status`
- [x] 8.5 `openspec validate selections-not-entity-types --strict`

## 9. Замечания ревью PR #37

- [x] 9.1 Javadoc `SferaTasksConnector.discoverSchema` и сообщение `MsTfsConnector.requiredDraftValue`: слепая замена превратила запрет в тавтологию — «не разрешать метку против **выборки**» вместо «против **типа сущности** внешней системы». `entity type` — законный словарь там, где означает тип внешней системы
- [x] 9.2 `README.md` (глоссарий) и `.claude/skills/domain-modeling/GLOSSARY-FORMAT.md` (канонический пример записи) — в задачу 6.2 не входили: 6.2 перечисляет `docs/` поимённо, а поиск 8.2 не включает корень репозитория и `.claude/`
- [x] 9.3 `docs/deployment.md`: раздел *Upgrading* — `V15` не проходится rolling upgrade (узел на прежнем jar падает на каждом запросе с `column "entity_type" does not exist`, сжигая ретраи под advisory-lock потока), и тег метрик `initial_load.writes`/`records_read` переименован `entityType` → `selection`, отчего панель на старом теге молча возвращает пустоту. Оба факта продублированы в `AGENTS.md`
- [x] 9.4 `sourceEntityType` — третий отклонённый ключ документа: назван в `FC-3.4`, в `AGENTS.md` и закреплён двумя тестами в `LegacyDocumentKeysTest` (проверено мутацией схемы: с возвращённым синонимом тест краснеет). Три имени отклоняются тремя разными механизмами, ни один из которых не назван в их честь
- [x] 9.5 `AGENTS.md`: обязательство по `openspec/changes/` — `multi-scope`, `change-detection` и `cross-flow-dependencies` всё ещё специфицируют `entity_type`; реализация любой из них начинается с перевода её артефактов, новая колонка с этим именем запрещена
- [x] 9.6 `AGENTS.md` + javadoc `CanonEntity`: `CanonEntity.type` несёт метку выборки и не переименовывается без bump канон-версии (`CanonCodec` пишет ключ `"type"` в хэшируемую форму, D47/D48) — зафиксировано как решение, а не недосмотр
- [x] 9.7 `openspec/specs/flow-config/spec.md`: пометка о том, что файл до архивации отстаёт от кода, и куда смотреть за актуальным словарём
- [x] 9.8 Javadoc пакета `core/.../selection/`: причина, по которой пакет и способность не переименованы (префикс `SEL`, ссылки чужих спек) — то, чего требовала задача 2.3
- [x] 9.9 `LoadProgressRepository.commit` принимает `ScopeDescriptor`, а не его отпечаток: два соседних `String` (`scope` — имя, `scopeDescriptor` — отпечаток) перестановкой компилировались, и перестановка означала бы вечное перечитывание стороны с начала
- [x] 9.10 Имена тестов и формулировки, где «selection» осталось на месте «scope» (`ScopeSectionTest`, `FlowSelectionTest`, `InitialLoadSelectionTest`, `ScopeDescriptorTest`, `FlowSelection`, `ScopeDescriptor`, бин `selectionSection()`)
- [x] 9.11 Артефакты переноса строк в `docs/flow-configuration.md` и `docs/connector-authoring.md`
- [x] 9.12 Ключ секции остаётся `scope` в единственном числе: именованные scope `multi-scope` растут **внутри** этой секции, а не приезжают соседним ключом `scopes` — зафиксировано в javadoc `ScopeSections.SCOPE_KEY` и в реестре обязательств `AGENTS.md`. Фикстуры `"scopes"` в `SectionSchemaRegistryTest` и `FlowConfigWiringTest` — заглушки «какая-нибудь чужая секция», заведённые ещё в `flow-config`, а не модель будущей секции
