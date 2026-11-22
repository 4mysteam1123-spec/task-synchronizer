# Участие в разработке

Правила распространяются на всех участников — как людей, так и агентов. Контекст проекта, стек и команды сборки — в [AGENTS.md](AGENTS.md).

## Языки документации и кода
Критерий выбора языка — кто обязан понять и одобрить документ, а не кто его поддерживает.

- **Русский** — всё, что читает и ревьюит человек:
  - `README.md`, `CONTRIBUTING.md`;
  - доменная спецификация и сопутствующие материалы (`docs/sync-platform-requirements-v2.0.md`, `docs/sync-platform-diagrams.md`, `docs/sync-platform-mapping-examples.md`);
  - артефакты OpenSpec — proposal, design, спецификации, tasks (в `openspec/specs/` и `openspec/changes/`): спецификация — контракт между заказчиком и исполнителем, она обязана читаться заказчиком без словаря. Переводится только содержимое: имена каталогов, файлов и способностей остаются по структуре openspec (латиницей). Структурные ключевые слова формата остаются английскими (`### Requirement:`, `#### Scenario:`, `WHEN`/`THEN`, `ADDED`/`MODIFIED`/`REMOVED`) — их разбирает инструмент. Нормативный глагол записывается как «ДОЛЖЕН/ДОЛЖНА (SHALL)»: маркер `(SHALL)` при первом нормативном глаголе каждого требования обязателен — валидатор openspec требует буквального SHALL/MUST в тексте требования. По той же схеме термины openspec употребляются по-русски с английским оригиналом в скобках при первом употреблении в документе: способность (capability), изменение (change), предложение (proposal), проектные решения (design), задачи (tasks), спецификация (spec), дельта (delta), требование (requirement), сценарий (scenario), архив (archive);
  - javadoc в коде.
- **Английский** — служебные и технические артефакты:
  - `AGENTS.md` — операционная память агентов;
  - код: идентификаторы, строки, сообщения логов и исключений;
  - технические руководства, плотно цитирующие код (`docs/connector-authoring.md`, `docs/flow-configuration.md`, `docs/mapping-configuration.md`, `docs/deployment.md`).
- Внутри одного документа язык не смешивать: дополнение к документу пишется на языке этого документа.
- Перевод документа на другой язык — отдельное решение, фиксируемое правкой этого раздела, а не побочный эффект очередного изменения.
- Архив (`openspec/changes/archive/`) не переводится — это исторические документы.

## Нумерация требований в спецификациях
- Каждое требование (requirement) получает идентификатор `<ПРЕФИКС>-<номер>` как часть имени: `### Requirement: IL-3 <имя>`; каждый сценарий (scenario) — `<ПРЕФИКС>-<номер>.<n>`: `#### Scenario: IL-3.1 <имя>`.
- Номера присваиваются только добавлением (следующий свободный), не переиспользуются и не переупорядочиваются; номер удалённого требования выбывает навсегда, разрывы в нумерации — норма.
- Идентификатор выражает только идентичность, не порядок и не зависимость; зависимости между требованиями и способностями выражаются явными ссылками в тексте.
- В дельтах изменения (change): MODIFIED/REMOVED/RENAMED сохраняют номер основной спецификации; ADDED к существующей способности продолжает её нумерацию (до архивации номера предварительные — при конфликте двух изменений позже архивируемое перенумеровывает свои добавленные требования); новая способность начинает с 1.
- Тест ссылается на идентификатор сценария, который он покрывает (в имени теста или `@DisplayName`).

Таблица префиксов (новая способность получает префикс в своём proposal и строку в этой таблице):

| Способность | Префикс | Способность | Префикс |
|---|---|---|---|
| project-bootstrap | PB | initial-load | IL |
| canon-model | CANON | links-attachments | LINK |
| orchestration | ORCH | flow-activation | FA |
| connector-contract | CONN | sfera-tasks-connector | SFERA |
| flow-config | FC | flow-selection | SEL |
| mapping-config | MAP | entity-pair-lifecycle | PAIR |
| change-detection | CD | ms-tfs-connector | TFS |
| conflict-resolution | CR | multi-scope | MS |
| cross-flow-dependencies | XF | operator-console | OPS |
| deletions | DEL | revision-replay-steady-state | RR |
| user-mapping | UM | tfs-sfera-products-flow | TSP |
| flow-admin-api | FAPI | flow-admin-ui | UI |
| conflict-console | OCC | field-catalog | FLD |
| enum-dictionary | ENM | mapping-dry-run | DRY |
| pair-inspection | INSP | tfs-sfera-kavkis-flow | TSK |
| tfs-sfera-monorepo-flow | TSMR | change-application | APL |
| tfs-sfera-alm-flow | TSA | public-api | PUB |
| mapping-coverage-report | COV | comment-transfer | CMT |
| entity-restore | RST | conflict-decisions | DEC |

## Ветки
- Ответвляться от `main`.
- Именовать ветки по схеме `<тип>/<краткое-описание>`, например `feat/jira-adapter`, `fix/sync-conflict-detection`.

## Коммиты
- Использовать [Conventional Commits](https://www.conventionalcommits.org/): `feat: ...`, `fix: ...`, `refactor: ...`, `docs: ...`, `test: ...`, `chore: ...`.
- Один коммит — одно логическое изменение; если *причина* изменения не очевидна из диффа, пояснять её в теле коммита.

## Pull request'ы
Все правила работы с pull request'ами — размер и границы PR, обязательная проверка сборки и тестов перед открытием, содержание описания, требования к новым коннекторам, порядок ревью и ответов на замечания — вынесены в навык `gh-workflow` ([.claude/skills/gh-workflow/SKILL.md](.claude/skills/gh-workflow/SKILL.md)) и поддерживаются там. При работе с PR — открытии, ревью, разборе замечаний — использовать этот навык; правила PR править в нём, а не здесь.

## Ревью кода
- Никаких секретов, токенов и учётных данных в коде, коммитах и описаниях PR.
- Предпочитать ясные имена комментариям; комментировать только неочевидное *почему*, а не *что*.
