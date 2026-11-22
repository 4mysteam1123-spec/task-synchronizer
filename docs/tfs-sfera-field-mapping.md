# Сводная таблица атрибутов TFS → «Сфера.Задачи» с определением `kind`

Свод 16 документов из [temp_docs/](.) (`2.1.3.1`–`2.1.3.16`) в одну таблицу: каждый атрибут
«Сферы.Задач», сопоставленное ему поле рабочего элемента TFS, типы задач, в которых пара
встречается, и `kind` маппинга в терминах [docs/mapping-configuration.md](../docs/mapping-configuration.md) (D100).

## Как читать таблицу

**№ — идентификатор строки, а не её позиция.** Номера присваиваются только добавлением и не переиспользуются, как номера требований в спецификациях: строка, добавленная по реестру полей позже, получает следующий свободный номер и встаёт на своё место по алфавиту кода атрибута. Разрывы и немонотонность — норма; ссылаться на строку следует номером, а не порядком.

**Типы задач** (в каком из 16 документов встречается строка):

| Код | Тип задачи | TFS Work Item Type |
| --- | --- | --- |
| `PRD` | Продукт/программа | `Product/Program` |
| `MAJ` | Главная версия | `Major Version` |
| `PRL` | Выпуск продукта | `Product Release` |
| `REQ` | Требование | `Requirement` |
| `TSK` | Задача | `Task` |
| `CHR` | Запрос на изменение | `Change Request` |
| `RSK` | Риск | `Risk` |
| `BUG` | Дефект | `Bug` |
| `ISS` | Проблема | `Issue` |
| `MST` | Веха | `Milestone` |
| `APP` | Приложение | `Application` |
| `USR` | Пользовательская история | `User Story` |
| `EPC` | Эпик | `Epic` |
| `SUP` | Запрос в службу техподдержки | `Service Desk Request` |
| `FTR` | Функция | `Feature` |
| `DLV` | Запрос на доставку | `Delivery Request` |

**`kind`** — одно из шести значений контракта маппинга: `scalar`, `enum`, `user`,
`link`, `attachmentRef`, `crossFlowLookup`. Дополнительно:

- `—` — поле не маппится (нет поля TFS, служебный/вычисляемый атрибут UI либо принятое решение);
- `enum ⚠` — единственная оставшаяся неопределённость: `kind` зафиксирован как `enum`
  по названию поля, и его надо сверить с `allowedValues` схемы TFS (решение 13).

**`direction`** — `оба` (двунаправленно), `readOnly` (значение входит в канон, но не пишется
ни в одну систему, D105/D118), `не синхронизируется`. Это обозначение **таблицы**, а не ключ
конфигурации: в документе потока `readOnly` выражается тем, что поле не названо в секции
записи своей стороны — отдельного ключа для этого нет (D105, D122).

> **Этот документ источником истины по составу не является.** Источник истины —
> [реестр полей рабочих элементов](tfs-workitem-field-registry.md): он собран из карточек
> типов рабочих элементов, то есть из того, чем коллекция ответит на первую запись по
> полю, и у каждой его строки есть ссылочное имя, вид, перечень карточек и код атрибута
> «Сферы» — сформированный механическим правилом там, где эта таблица такого атрибута
> не знает. Сверка состава документа потока идёт **с реестром** (TSP-2); эту таблицу
> не читает ни один тест и ни один документ потока.
>
> Удалять её при этом нельзя: в ней закреплены решения о связях, направлениях и `kind`,
> которых в реестре нет, — раздел «Принятые решения» и колонка «Комментарий» каждой строки.
> Она остаётся **аналитикой**: местом, где записано, почему поле переносится так, а не
> перечнем того, что переносится.
>
> **Поток «Сфера.Задачи ↔ Microsoft TFS» — один на командный проект TFS.** Первый —
> `Products` (изменение (change) OpenSpec `tfs-sfera-products-flow`, способность с тем же
> именем), и он покрывает семь типов проекта разом, «Веху» (`MST`) в их числе: пилот на
> одной «Вехе» и полный поток проекта — один и тот же поток, а не два. Коды типов задач
> в таблице ниже — коды **этой** таблицы (16 документов); реестр с тех пор разбит по
> карточкам, и у типа, описанного несколькими карточками, код там несёт префикс шаблона
> (`KAV_TSK`, `MONO_BUG`, `ALM_ISS`). Пересечение с выборкой потока считается по кодам
> реестра, а не по кодам отсюда.

Если одному коду атрибута соответствуют разные поля TFS в разных типах задач
(`dueDate`, `estimation`, `owner`, `release`, …) — это отдельные строки таблицы.
Все 15 вопросов закрыты; решения перечислены в разделе «Принятые решения» и внесены
в колонку «Комментарий» каждой затронутой строки.

## Итог по объёму

- уникальных атрибутов «Сферы.Задач»: **552** (45 системных + 507 пользовательских);
- строк в сводной таблице (с учётом разных полей TFS по типам задач): **594**;
- распределение по `kind`:

| `kind` | строк | из них требуют подтверждения |
| --- | ---: | ---: |
| `scalar` | 391 | 0 |
| `enum` | 110 | 53 |
| `user` | 45 | 0 |
| `—` | 44 | 0 |
| `link` | 4 | 0 |

## Правила, по которым определён `kind`

1. **`user`** — поле хранит человека (`System.AssignedTo`, `System.CreatedBy`, `KL.Owner`,
   `KL.ProjectManager`, `Microsoft.VSTS.CMMI.SubjectMatterExpert*`, …). В TFS это `String`,
   и по типу поля они неотличимы от обычных строк — отобраны по смыслу названия
   и подтверждены решением 11.
2. **`enum`** — значение переводится через **обратимую** таблицу (D44): `System.State`
   (составным ключом «тип/статус»), `System.WorkItemType`, `System.Tags`,
   `Microsoft.VSTS.Common.Priority`, `Severity`, `Triage`, `ValueArea`, `Reason`,
   Area Path и Iteration Path, а также поля-флаги `Yes/No`, реализованные в TFS строкой.
3. **`link`** — ссылка на другую синхронизируемую сущность: `parent`
   (`rel = Hierarchy-Reverse`, `cardinality: one`) и `relations`, которое разделяется
   на `relatedTasks` (`rel = Related`) и `testedBy` (`rel = TestedBy-Forward`), оба
   `cardinality: many`. `children` — зеркало `parent` и не маппится (решения 2, 2b).
   Ссылки пишутся отдельной фазой после создания сущности (D29, D31).
4. **`attachmentRef`** — ни одного: вложения вынесены за рамки этапа (решение 14).
5. **`crossFlowLookup`** — ни одного кандидата: все сопоставления идут между двумя
   сторонами одного потока, а не из снапшота другого потока (D92).
6. **`scalar`** — всё остальное: строки, тексты/HTML, числа, даты.
7. **`—`** — атрибуты кнопок UI, вычисляемые и производные поля (решение 15),
   идентичность пары (`id`, `number`), метаданные схемы (`relationTypes`, `history`),
   строки с `–` в исходных документах и поля, исключённые принятыми решениями
   (`children`, `worklog`, `comments`, `attachments`, `affectedReleases`, `ownerGroup`).

## Сводная таблица

| № | Код атрибута «Сферы.Задач» | Название | Сист./польз. | Тип в «Сфере» | Поле рабочего элемента TFS (код: тип) | Типы задач | `kind` | `direction` | Комментарий |
| ---: | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | `actualSprint` | Спринт | Сист. | Объект | Iteration Path (System.IterationPath: TreePath) | все 16 | `enum` | оба | РЕШЕНО (вопрос 1): enumMap «Iteration Path → id спринта «Сферы»», обратимая (D44). Новый спринт в TFS требует дополнения таблицы, иначе сработает onUnmapped. |
| 2 | `affectedReleases` | Затронуты релизы | Сист. | Объект | – | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, MST, APP, USR, EPC, SUP, FTR | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 3 | `affectedReleases` | Затронуты релизы | Сист. | Объект | Product Release (KL.ProductRelease: String) | DLV | `—` | не синхронизируется | РЕШЕНО (вопрос 3): KL.ProductRelease достаётся атрибуту release; один canonField на поле, поэтому affectedReleases остаётся без источника. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 4 | `area` | Пространство | Сист. | Объект | Area Path (System.AreaPath: TreePath) | все 16 | `enum` | оба | РЕШЕНО (вопрос 1): enumMap «Area Path → id пространства «Сферы»», обратимая (D44). |
| 5 | `assignee` | Исполнитель | Сист. | Пользователь | Assigned to (System.AssignedTo: String) | все 16 | `user` | оба | $resolveUser по логину/email из System.AssignedTo. |
| 6 | `attachments` | Вложения | Сист. | Объект | Attached Files (System.AttachedFiles: Object) • Attached File Count (System.AttachedFileCount: Integer) | все 16 | `—` | не синхронизируется | РЕШЕНО (вопрос 14): переносится, но **двумя каналами**. Ссылки едут полем `kind: attachmentRef` обычным чтением, байты — заданием вложений (D16, D17, `LINK-27`). Канал байтов у «Сферы» есть — прежнее утверждение об обратном опровергнуто прогоном 2026-09-15 (`connectors/sfera-tasks/README.md`). Выражение `read` обязано **спроецировать** нативный элемент до плоского вида: элемент «Сферы» несёт объект `createdBy`, отношение TFS — `attributes`, и взятый целиком он поднимает `ATTACHMENT_CONTENT_INLINE` на каждой записи (`LINK-34`). `write` для такого поля отвергается при сохранении (`MAP-23`). Снятие вложения не переносится и в «Сфере» не наблюдаемо (`LINK-19`). |
| 7 | `checklists` | Чек-лист | Сист. | Список | – | PRD, MAJ, REQ, TSK, CHR, RSK, BUG, ISS, MST, APP, USR, EPC, SUP, FTR, DLV | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 8 | `checklists` | Чек-лист | Сист. | Список | TR Checklist Items Collection (KL.TrChecklistItemsCollection: PlainText) | PRL | `scalar` | оба | РЕШЕНО (вопрос 5): KL.TrChecklistItemsCollection переносится текстом двунаправленно (только «Выпуск продукта»). У остальных 15 типов поля TFS нет. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 9 | `children` | Дочерние задачи | Сист. | Список | Relations (Relations: Object) • "rel": "System.LinkTypes.Hierarchy-Forward" | все 16 | `—` | не синхронизируется | РЕШЕНО (вопрос 2): иерархия синхронизируется только со стороны parent; children — зеркало той же связи TFS и восстанавливается приёмником само. |
| 10 | `cloneEntityAction` | Атрибут для кнопки-иконки «Клонировать задачу» | Сист. | Объект | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 11 | `closedSprints` | Закрытые спринты | Сист. | Объект | Revisions (Revisions: Array of Object) • Iteration Path (System.IterationPath: TreePath) • Finish Date (FinishedDate: DateTime) > Now() | все 16 | `—` | не синхронизируется | Вычисляется из истории ревизий TFS (Revisions + IterationPath + FinishDate). Производное, обратной записи нет. |
| 12 | `comments` | Комментарии | Сист. | Список | Comments (System.History: History) • Comment Count (System.CommentCount: Integer) | все 16 | `—` | не синхронизируется | РЕШЕНО (вопрос 14): не поле маппинга, а отдельный канал — способность `comment-transfer` (реализована): поток объявляет его секцией `comments`, комментарии едут своим заданием через ресурс комментариев TFS и атрибут `comments` «Сферы» (D147, `CMT-4`). Запись в атрибут `comments` полем маппинга дописывает в «Сфере» комментарий (измерено), и при сохранении её ничто не отвергает. |
| 13 | `component` | Компоненты | Сист. | Объект | – | PRD, MAJ, REQ, TSK, CHR, RSK, ISS, MST, USR, EPC, SUP, FTR, DLV | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 14 | `component` | Компоненты | Сист. | Объект | Component Ids (KL.ComponentIds: PlainText) | PRL, APP | `scalar` | оба | РЕШЕНО (вопрос 6): KL.ComponentIds переносится строкой идентификаторов. Сопоставление component → KL.IsComponentWf для «Дефекта» признано ошибкой документа и исключено. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 15 | `component` | Компоненты | Сист. | Объект | Is Component Wf (KL.IsComponentWf: String) | BUG | `scalar` | оба | РЕШЕНО (вопрос 6): KL.ComponentIds переносится строкой идентификаторов. Сопоставление component → KL.IsComponentWf для «Дефекта» признано ошибкой документа и исключено. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 16 | `createChildEntityAction` | Атрибут для кнопки-иконки «Создать дочернюю задачу» | Сист. | Объект | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 17 | `createDate` | Создано | Сист. | Дата-время | Created Date (System.CreatedDate: DateTime) | все 16 | `scalar` | readOnly | Проставляется системой-приёмником при создании; переносится только при первичной загрузке, если API «Сферы» это позволяет. |
| 18 | `createdBy` | Автор задачи | Сист. | Пользователь | Created by (System.CreatedBy: String) | все 16 | `user` | readOnly | Проставляется системой-приёмником. |
| 19 | `createRelatedEntityAction` | Атрибут для кнопки-иконки «Создать связанную задачу» | Сист. | Объект | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 20 | `description` | Описание | Сист. | Текст | Description (System.Description: HTML) | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `scalar` | оба | HTML ↔ формат описания «Сферы»; нужна нормализация разметки в read/write. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 21 | `description` | Описание | Сист. | Текст | Description (System.Description: HTML) | MST | `scalar` | оба | ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 696): `System.Description` объявлено у всех 16 типов, в том числе у `MST`. HTML TFS переносится в текстовое поле «Сферы» как есть, без нормализации. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 22 | `directLink` | Ссылка на задачу | Сист. | Строка | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 23 | `dueDate` | Срок исполнения | Сист. | Дата | – | PRD, RSK, MST, APP | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 24 | `dueDate` | Срок исполнения | Сист. | Дата | Finish Date (Microsoft.VSTS.Scheduling.FinishDate: DateTime) | PRL, REQ, TSK, USR | `scalar` | оба | Поле TFS различается по типу рабочего элемента: read ветвится по System.WorkItemType через JSONata. ЗАВИСИМОСТЬ: запись в разные поля требует изменения ядра — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 25 | `dueDate` | Срок исполнения | Сист. | Дата | Target Date (Microsoft.VSTS.Scheduling.TargetDate: DateTime) | MAJ, EPC, FTR | `scalar` | оба | Поле TFS различается по типу рабочего элемента: read ветвится по System.WorkItemType через JSONata. ЗАВИСИМОСТЬ: запись в разные поля требует изменения ядра — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 26 | `dueDate` | Срок исполнения | Сист. | Дата | Due Date (Microsoft.VSTS.Scheduling.DueDate: DateTime) | ISS, SUP | `scalar` | оба | Поле TFS различается по типу рабочего элемента: read ветвится по System.WorkItemType через JSONata. ЗАВИСИМОСТЬ: запись в разные поля требует изменения ядра — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 27 | `dueDate` | Срок исполнения | Сист. | Дата | Expected Resolve Date (KL.RnD.ExpectedResolveDate: DateTime) | CHR, BUG | `scalar` | оба | Поле TFS различается по типу рабочего элемента: read ветвится по System.WorkItemType через JSONata. ЗАВИСИМОСТЬ: запись в разные поля требует изменения ядра — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 28 | `dueDate` | Срок исполнения | Сист. | Дата | Done Date (KL.DoneDate: DateTime) | DLV | `scalar` | оба | Поле TFS различается по типу рабочего элемента: read ветвится по System.WorkItemType через JSONata. ЗАВИСИМОСТЬ: запись в разные поля требует изменения ядра — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 29 | `estimation` | Оценка | Сист. | Число | Original Estimate (Microsoft.VSTS.Scheduling.OriginalEstimate: Double) | PRL, TSK, RSK, BUG, SUP, DLV | `scalar` | оба | Поле TFS различается по типу рабочего элемента (Effort / StoryPoints / OriginalEstimate / Size): read ветвится через JSONata. ЗАВИСИМОСТЬ: запись — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 30 | `estimation` | Оценка | Сист. | Число | Effort (Microsoft.VSTS.Scheduling.Effort: Double) | PRD, APP, EPC, FTR | `scalar` | оба | Поле TFS различается по типу рабочего элемента (Effort / StoryPoints / OriginalEstimate / Size): read ветвится через JSONata. ЗАВИСИМОСТЬ: запись — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 31 | `estimation` | Оценка | Сист. | Число | – | MAJ, ISS, MST | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 32 | `estimation` | Оценка | Сист. | Число | Story Points (Microsoft.VSTS.Scheduling.StoryPoints: Double) | CHR, USR | `scalar` | оба | Поле TFS различается по типу рабочего элемента (Effort / StoryPoints / OriginalEstimate / Size): read ветвится через JSONata. ЗАВИСИМОСТЬ: запись — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 33 | `estimation` | Оценка | Сист. | Число | Size (Microsoft.VSTS.Scheduling.Size: Double) | REQ | `scalar` | оба | Поле TFS различается по типу рабочего элемента (Effort / StoryPoints / OriginalEstimate / Size): read ветвится через JSONata. ЗАВИСИМОСТЬ: запись — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 34 | `exportEntityAction` | Атрибут для кнопки-иконки «Экспортировать задачу» | Сист. | Объект | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 35 | `externalLinks` | Внешние ссылки | Сист. | Объект | Relations (Relations: Object) • "rel": "Hyperlink" | все 16 | `scalar` | оба | РЕШЕНО (вопрос 4): список внешних URL, двунаправленно. read собирает URL из Relations rel=Hyperlink, write возвращает их обратно. kind=link неприменим — цель вне синхронизации. |
| 36 | `history` | История изменений | Сист. | Список | History (System.History: History) | все 16 | `—` | не синхронизируется | Журнал изменений; у платформы собственная история ревизий (D83). |
| 37 | `id` | Идентификатор | Сист. | Строка | – (см. ниже пользовательский атрибут «Сферы.Задач» workItemId) | все 16 | `—` | не синхронизируется | Внутренний id «Сферы» = идентичность стороны в entity_pair, не поле маппинга. |
| 38 | `isAllChecklistsCompleted` | Атрибут для настройки реакции чек-листа | Сист. | Объект | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 39 | `label` | Метки | Сист. | Объект | Tags (System.Tags: PlainText) | все 16 | `enum` | оба | РЕШЕНО (вопрос 7): метки — справочник. read разбирает System.Tags по «;» и переводит каждую через обратимую таблицу, write собирает обратно. Незнакомая метка уйдёт в onUnmapped. |
| 40 | `name` | Название | Сист. | Строка | Title (System.Title: String) | все 16 | `scalar` | оба | Прямое соответствие System.Title. |
| 41 | `number` | Ключ | Сист. | Строка | – (см. ниже пользовательский атрибут «Сферы.Задач» workItemId) | все 16 | `—` | не синхронизируется | Ключ «Сферы»; идентичность стороны, см. workItemId для TFS. |
| 42 | `owner` | Владелец | Сист. | Пользователь | – | PRD, MAJ, REQ, CHR, RSK, BUG, MST, APP, USR, EPC, SUP, FTR, DLV | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 43 | `owner` | Владелец | Сист. | Пользователь | Owner Group (KL.OwnerGroup: String) | PRL, ISS | `—` | не синхронизируется | РЕШЕНО (вопрос 8): KL.OwnerGroup — группа, а не пользователь, и есть только у 2 типов из 16. Отдельный canonField ownerGroup заводить не стали, поле исключено из маппинга. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 44 | `owner` | Владелец | Сист. | Пользователь | Owner (KL.Owner: String) | TSK | `user` | оба | РЕШЕНО (вопрос 8): единственное сопоставление owner, которое остаётся, — KL.Owner у «Задачи». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 45 | `parent` | Родительская задача | Сист. | Список | Relations (Relations: Object) • "rel": "System.LinkTypes.Hierarchy-Reverse" | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, MST, APP, USR, EPC, FTR, DLV | `link` | оба | РЕШЕНО (вопросы 2, 2a): единственная синхронизируемая сторона иерархии, cardinality: one. ЗАВИСИМОСТЬ: ссылка без типа-цели требует изменения ядра — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 46 | `parent` | Родительская задача | Сист. | Список | Relations (Relations: Object) • "rel": "System.LinkTypes.Hierarchy-Reverse" • Parent (System.Parent: Integer) | SUP | `link` | оба | РЕШЕНО (вопросы 2, 2a): единственная синхронизируемая сторона иерархии, cardinality: one. ЗАВИСИМОСТЬ: ссылка без типа-цели требует изменения ядра — см. раздел «Зависимости от изменений ядра». ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 47 | `path` | Цепочка родителей | Сист. | Объект | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 48 | `position` | Позиция | Сист. | Объект | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 49 | `priority` | Приоритет | Сист. | Список | Priority (Microsoft.VSTS.Common.Priority: Integer) | MAJ, REQ, TSK, CHR, RSK, BUG, ISS, USR, EPC, SUP, FTR, DLV | `enum` | оба | Microsoft.VSTS.Common.Priority (1..4) → справочник приоритетов «Сферы»; таблица обязана быть обратимой (D44). ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 50 | `priority` | Приоритет | Сист. | Список | – | PRD, PRL, MST, APP | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 51 | `rank` | Ранг | Сист. | Строка | Stack Rank (Microsoft.VSTS.Common.StackRank: Double) | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR | `scalar` | оба | Double в TFS ↔ строка в «Сфере»: нужна явная нормализация в read/write. ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 672): `MST` в перечне типов отсутствует — у «Вехи» атрибут не синхронизируется. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 52 | `rank` | Ранг | Сист. | Строка | – | DLV | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 53 | `relations` | Связанные задачи | Сист. | Список | Relations (Relations: Object) • "rel": ("System.LinkTypes.Related" \| "Microsoft.VSTS.Common.TestedBy-Forward") • Related Link Count (System.RelatedLinkCount: Integer) | PRD, MAJ, PRL, REQ, ISS, MST, APP, EPC, SUP, DLV | `link` | оба | РЕШЕНО (вопрос 2b): разделяется на ДВА канонических поля — relatedTasks (rel=System.LinkTypes.Related) и testedBy (rel=Microsoft.VSTS.Common.TestedBy-Forward), каждое cardinality: many. Один общий список сделал бы обратную запись неоднозначной. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 54 | `relations` | Связанные задачи | Сист. | Список | Relations (Relations: Object) • "rel": ("System.LinkTypes.Related" \| "Microsoft.VSTS.Common.TestedBy-Forward") | TSK, CHR, RSK, BUG, USR, FTR | `link` | оба | РЕШЕНО (вопрос 2b): разделяется на ДВА канонических поля — relatedTasks (rel=System.LinkTypes.Related) и testedBy (rel=Microsoft.VSTS.Common.TestedBy-Forward), каждое cardinality: many. Один общий список сделал бы обратную запись неоднозначной. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 55 | `relationTypes` | Типы связей | Сист. | Список | AttachedFile • Hyperlink • System.LinkTypes.Hierarchy-Forward • System.LinkTypes.Hierarchy-Reverse • System.LinkTypes.Related • Microsoft.VSTS.Common.TestedBy-Forward | все 16 | `—` | не синхронизируется | Перечень поддерживаемых типов связей — метаданные схемы, не значение. |
| 56 | `release` | 5 – Release | Сист. | Объект/Число | – | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, MST, APP, USR, EPC, SUP, FTR | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 57 | `release` | 5 – Release | Сист. | Объект/Число | Product Release (KL.ProductRelease: String) | DLV | `scalar` | оба | РЕШЕНО (вопрос 3): KL.ProductRelease переносится строкой. Сопоставление release → KL.Products.5_Release в «Выпуске продукта» признано ошибкой документа и исключено. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 58 | `release` | 5 – Release | Сист. | Объект/Число | 5 – Release (KL.Products.5_Release: Double) | PRL | `scalar` | оба | РЕШЕНО (вопрос 3): KL.ProductRelease переносится строкой. Сопоставление release → KL.Products.5_Release в «Выпуске продукта» признано ошибкой документа и исключено. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 59 | `securityLevel` | Уровень доступа | Сист. | Список | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 60 | `slaCounter` | Счётчики задач | Сист. | Список | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 61 | `sprint (атрибут устарел и был разделён на actualSprint и closedSprints)` | Спринт | Сист. | Объект | – | все 16 | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. |
| 62 | `status` | Рабочий статус | Сист. | Строка | State (System.State: String) | все 16 | `enum` | оба | РЕШЕНО (следствие вопроса 9): составной ключ «тип/статус» — read переводит WorkItemType & '/' & State через одну таблицу, write отрезает префикс типа. Обратимость (D44) сохраняется, каждый тип ведёт свою часть таблицы. ИСПРАВЛЕНО (касается всех 16 типов): **код атрибута — `status`**, а не `state`. Исходный документ называл приёмником `state`, а это `Draft`/`Normal`/`Archived`/`Deleted` — канал, которым коннектор «Сферы» выполняет удаление; запись статуса туда либо отклоняется, либо архивирует запись, а архивная неотличима от удалённой в листингах. Сам `state` внесён отдельной строкой 594 как несинхронизируемый. |
| 594 | `state` | Состояние | Сист. | Объект | – | все 16 | `—` | не синхронизируется | ДОБАВЛЕНО вместе с исправлением строки 62: атрибут существует и **сознательно не маппится**. Это канал удаления (`Normal → Archived → Deleted`), которым коннектор «Сферы» выполняет `delete`; поток, называющий его, либо получает отказ, либо архивирует запись. См. `connectors/sfera-tasks/README.md`, раздел «Fields a flow must not map». |
| 63 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Milestone') | MST | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 64 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Application') | APP | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 65 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'User Story') | USR | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 66 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Epic') | EPC | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 67 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Service Desk Request') | SUP | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 68 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Feature') | FTR | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 69 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Delivery Request') | DLV | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 70 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Product/Program') | PRD | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 71 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Major Version') | MAJ | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 72 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Product Release') | PRL | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 73 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Requirement') | REQ | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 74 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Task') | TSK | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 75 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Change Request') | CHR | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 76 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Risk') | RSK | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 77 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Bug') | BUG | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 78 | `type` | Тип задачи | Сист. | Список | Work Item Type (System.WorkItemType: String = 'Issue') | ISS | `enum` | оба | РЕШЕНО (вопрос 9): одна `selection` на все 16 типов задач, тип переносится значением поля. Это же поле сообщает коннектору TFS, какой рабочий элемент создавать, — EntityDraft.selection несёт метку потока и коннектору непрозрачен. |
| 79 | `updateDate` | Обновлено | Сист. | Дата-время | Changed Date (System.ChangedDate: DateTime) | все 16 | `scalar` | readOnly | System.ChangedDate; используется как watermark, не как обычное записываемое поле. |
| 80 | `updatedBy` | Автор обновления | Сист. | Пользователь | Changed by (System.ChangedBy: String) | все 16 | `user` | readOnly | Проставляется системой-приёмником. |
| 81 | `worklog` | Учёт рабочего времени | Сист. | Список | Completed Work (Microsoft.VSTS.Scheduling.CompletedWork: Double) | REQ, TSK, CHR, BUG, ISS, USR, SUP, FTR, DLV | `—` | не синхронизируется | РЕШЕНО (вопрос 10): в TFS это одно число CompletedWork, в «Сфере» — список записей учёта времени; число в список не разворачивается. Переносится только workLogRemain. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 82 | `worklog` | Учёт рабочего времени | Сист. | Список | – | PRD, MAJ, PRL, RSK, MST, APP, EPC | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 83 | `workLogRemain` | Остаток трудозатрат | Сист. | Объект | Remaining Work (Microsoft.VSTS.Scheduling.RemainingWork: Double) | REQ, TSK, CHR, BUG, ISS, USR, SUP, FTR, DLV | `scalar` | оба | РЕШЕНО (вопрос 10): число ↔ число, двунаправленно. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 84 | `workLogRemain` | Остаток трудозатрат | Сист. | Объект | – | PRD, MAJ, PRL, RSK, MST, APP, EPC | `—` | не синхронизируется | Нет соответствующего поля рабочего элемента TFS для этих типов задач. ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 85 | `acceptanceCriteria` | Acceptance Criteria | Поль. | Текст | Acceptance Criteria (Microsoft.VSTS.Common.AcceptanceCriteria: HTML) | USR | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 86 | `acceptanceTestPlan` | Acceptance Test Plan | Поль. | Текст | Acceptance Test Plan (KL.AcceptanceTestPlan: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 87 | `activatedBy` | Activated by | Поль. | Строка | Activated by (Microsoft.VSTS.Common.ActivatedBy: String) | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `user` | readOnly | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 88 | `activatedDate` | Activated Date | Поль. | Дата-время | Activated Date (Microsoft.VSTS.Common.ActivatedDate: DateTime) | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. |
| 89 | `activeBugsQuery` | Active Bugs Query | Поль. | Текст | Active Bugs Query (KL.ActiveBugsQuery: PlainText) | PRL | `scalar` | оба |  |
| 90 | `activeCertificatesTill` | Active Certificates till | Поль. | Дата | Active Certificates till (KL.ActiveCertificatesTill: DateTime) | PRL | `scalar` | оба |  |
| 91 | `activePullRequestDate` | Active Pull Request Date | Поль. | Дата | Active Pull Request Date (KL.ActivePullRequestDate: DateTime) | CHR | `scalar` | оба |  |
| 92 | `activeVulnerabilityQuery` | Active Vulnerability Query | Поль. | Текст | Active Vulnerability Query (KL.ActiveVulnerabilityQuery: PlainText) | PRL | `scalar` | оба |  |
| 93 | `activity` | Activity | Поль. | Строка | Activity (Microsoft.VSTS.Common.Activity: String) | TSK, BUG, ISS, USR, SUP, FTR | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 94 | `additionalFiles` | Additional Files | Поль. | Текст | Additional Files (KL.Additional_Files: PlainText) | PRL | `scalar` | оба |  |
| 95 | `addLocsTestPlans` | Add Locs Test Plans | Поль. | Текст | Add Locs Test Plans (KL.Add_Locs_Test_Plans: PlainText) | PRL | `scalar` | оба |  |
| 96 | `affectedUser` | Affected User | Поль. | Строка | Affected User (KL.AffectedUser: String) | PRL | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 97 | `affectedUsers` | Affected Users | Поль. | Строка | Affected Users (KL.AffectedUsers: String) | SUP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 98 | `analysisExpectedDate` | Analysis Expected Date | Поль. | Дата | Analysis Expected Date (KL.AnalysisExpectedDate: DateTime) | REQ, CHR | `scalar` | оба |  |
| 99 | `analysisReadyDate` | Analysis Ready Date | Поль. | Дата | Analysis Ready Date (KL.AnalysisReadyDate: DateTime) | REQ, CHR | `scalar` | оба |  |
| 100 | `analyst` | Analyst | Поль. | Строка | Analyst (KL.Analyst: String) | MAJ, PRL, APP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 101 | `anyProjectRisks` | Any Project Risks | Поль. | Текст | Any Project Risks (KL.AnyProjectRisks: PlainText) | PRL | `scalar` | оба |  |
| 102 | `applicability` | Applicability | Поль. | Строка | Applicability (KL.Applicability: String) | REQ | `scalar` | оба |  |
| 103 | `applicabilityRequirement` | Applicability Requirement | Поль. | Строка | Applicability Requirement (KL.Applicability_Requirement: String) | BUG | `scalar` | оба |  |
| 104 | `applicationBacklog` | Application Backlog | Поль. | Строка | Application Backlog (KL.ApplicationBacklog: String) | APP | `scalar` | оба |  |
| 105 | `applicationCode` | Application Code | Поль. | Строка | Application Code (KL.Application_Code: String) | PRD, APP | `scalar` | оба |  |
| 106 | `applicationLifecycle` | Application Lifecycle | Поль. | Строка | Application Lifecycle (KL.ApplicationLifecycle: String) | APP | `scalar` | оба |  |
| 107 | `applicationPlatform` | Application Platform | Поль. | Строка | Application Platform (KL.Application_Platform: String) | APP | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 108 | `appsFlyerProjects` | AppsFlyer Projects | Поль. | Строка | AppsFlyer Projects (KL.AppsFlyerProjects: String) | APP | `scalar` | оба |  |
| 109 | `architect` | Architect | Поль. | Строка | Architect (KL.Architect: String) | PRD, PRL, REQ, CHR, APP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 110 | `areaId` | Area Id | Поль. | Число | Area Id (System.AreaId: Integer) | все 16 | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 111 | `areaPathValidation` | Area Path Validation | Поль. | Строка | Area Path Validation (KL.RnD.AreaPathValidation: String) | MAJ, PRL, BUG, APP | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 112 | `areaPathValidation2` | Area Path Validation 2 | Поль. | Строка | Area Path Validation 2 (KL.AreaPathValidation: String) | SUP | `scalar` | оба |  |
| 113 | `assignedFromParent` | Assigned from Parent | Поль. | Строка | Assigned from Parent (KL.BC.AssignedFromParent: String) | BUG | `scalar` | оба |  |
| 114 | `assignedToChildPDK` | Assigned to Child PDK | Поль. | Строка | Assigned to Child PDK (KL.BC.AssignedToChildPDK: String) | BUG | `scalar` | оба |  |
| 115 | `assignedToDate` | Assigned to Date | Поль. | Дата | Assigned to Date (KL.AssignedToDate: DateTime) | CHR | `scalar` | оба |  |
| 116 | `assignedToPDK` | Assigned to PDK | Поль. | Строка | Assigned to PDK (KL.AssignedToPDK: String) | BUG | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 117 | `assignToChild` | Assign to Child | Поль. | Строка | Assign to Child (KL.BC.AssignToChild: String) | BUG | `scalar` | оба |  |
| 118 | `atDate` | AT Date | Поль. | Дата | AT Date (KL.AT_Date: DateTime) | CHR | `scalar` | оба |  |
| 119 | `atDDDate` | AT DD Date | Поль. | Дата | AT DD Date (KL.AT_DD_Date: DateTime) | CHR | `scalar` | оба |  |
| 120 | `atDRDPlanningDate` | AT DRD Planning Date | Поль. | Дата | AT DRD Planning Date (KL.AT_DRD_Planning_Date: DateTime) | CHR | `scalar` | оба |  |
| 121 | `atHLEDate` | AT HLE Date | Поль. | Дата | AT HLE Date (KL.AT_HLE_Date: DateTime) | CHR | `scalar` | оба |  |
| 122 | `atInitialDRDDate` | AT Initial DRD Date | Поль. | Дата | AT Initial DRD Date (KL.AT_Initial_DRD_Date: DateTime) | CHR | `scalar` | оба |  |
| 123 | `authorizedAs` | Authorized As | Поль. | Строка | Authorized As (System.AuthorizedAs: String) | все 16 | `user` | readOnly | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (690): поле объявлено у всех 16 типов, перечень строки пропускал `MST`. |
| 124 | `authorizedDate` | Authorized Date | Поль. | Дата-время | Authorized Date (System.AuthorizedDate: DateTime) | все 16 | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (691): поле объявлено у всех 16 типов, перечень строки пропускал `MST`. |
| 125 | `autoTestFailAnalysis` | AutoTest Fail Analysis | Поль. | Строка | AutoTest Fail Analysis (KL.AutoTest_Fail_Analysis: String) | BUG | `scalar` | оба | ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 40): код атрибута — `autoTestFailAnalysis`; написание `autoTestFail Analysis` — с пробелом — описка транскрипции, а код уезжает в «Сферу» именем атрибута. |
| 126 | `autoTestsScripts` | Auto Tests Scripts | Поль. | Текст | Auto_Tests Scripts (KL.Auto_Tests_Scripts: PlainText) | PRL | `scalar` | оба |  |
| 127 | `b2bCommonComment` | B2BCommon Comment | Поль. | Текст | B2BCommon Comment (KL.B2BCommonComment: PlainText) | APP | `scalar` | оба |  |
| 128 | `b2bCommonReqs` | B2BCommon Reqs | Поль. | Строка | B2BCommon Reqs (KL.B2BCommonReqs: String) | APP | `scalar` | оба |  |
| 129 | `b2bCommonWorkItemType` | B2BCommon Work Item Type | Поль. | Строка | B2BCommon Work Item Type (KL.B2BCommonBRqType: String) | APP | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 130 | `backlogAreaPath` | Backlog Area Path | Поль. | Строка | Backlog Area Path (KL.BacklogAreaPath: String) | APP | `scalar` | оба |  |
| 131 | `backlogIteration` | Backlog Iteration | Поль. | Строка | Backlog Iteration (KL.BacklogIteration: String) | APP | `scalar` | оба |  |
| 132 | `backlogPriority` | Backlog Priority | Поль. | Число | Backlog Priority (Microsoft.VSTS.Common.BacklogPriority: Double) | FTR | `scalar` | оба |  |
| 133 | `backlogQuery` | Backlog Query | Поль. | Строка | Backlog Query (KL.BacklogQuery: String) | APP | `scalar` | оба |  |
| 134 | `backwardCompatibility` | Backward Compatibilitу | Поль. | Строка | Backward Compatibility (KL.BackwardCompatibility: String) | CHR | `scalar` | оба |  |
| 135 | `backwardCompatibilityText` | Backward Compatibilitу Text | Поль. | Текст | Backward Compatibility Text (KL.BackwardCompatibilityText: PlainText) | CHR | `scalar` | оба |  |
| 136 | `bcPools` | BC Pools | Поль. | Текст | BC Pools (KL.BC_Pools: HTML) | CHR | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 137 | `betaWasReleased` | Beta Was Released | Поль. | Строка | Beta Was Released (KL.BetaWasReleased: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 138 | `binDeliveryType` | Bin Delivery Type | Поль. | Строка | Bin Delivery Type (KL.BindeliveryType: String) | DLV | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 139 | `blocked` | Blocked | Поль. | Строка | Blocked (Microsoft.VSTS.CMMI.Blocked: String) | REQ, CHR, RSK, DLV | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 140 | `boardColumn` | Board Column | Поль. | Строка | Board Column (System.BoardColumn: String) | все 16 | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (раздел readOnly): поле объявлено у всех 16 типов, перечень строки пропускал `MST`. |
| 141 | `boardColumnDone` | Board Column Done | Поль. | Логический | Board Column Done (System.BoardColumnDone: Boolean) | все 16 | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (раздел readOnly): поле объявлено у всех 16 типов, перечень строки пропускал `MST`. |
| 142 | `boardLane` | Board Lane | Поль. | Строка | Board Lane (System.BoardLane: String) | все 16 | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (раздел readOnly): поле объявлено у всех 16 типов, перечень строки пропускал `MST`. |
| 143 | `brqAutoCreationMode` | BRq Auto Creation Mode | Поль. | Строка | BRq Auto Creation Mode (KL.BRqAutoCreationMode: String) | APP | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 144 | `brqPriorityField` | BRq Priority Field | Поль. | Строка | BRq Priority Field (KL.BRq_PriorityField: String) | APP | `scalar` | оба |  |
| 145 | `brqScopeQuery` | BRq Scope Query | Поль. | Текст | BRq Scope Query (KL.BRqScopeQuery: PlainText) | PRL | `scalar` | оба |  |
| 146 | `brqSentToPatentReview` | BRq Sent to Patent Review | Поль. | Строка | BRq Sent to Patent Review (KL.BRqSentToPatentReview: String) | PRL | `scalar` | оба |  |
| 147 | `brqValue` | BRq Value | Поль. | Строка | BRq Value (KL.BRq_Value: String) | REQ | `scalar` | оба |  |
| 148 | `brqWorkItemType` | BRq Work Item Type | Поль. | Строка | BRq Work Item Type (KL.BRq_WorkItemType: String) | APP | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 149 | `bugsIteration` | Bugs Iteration | Поль. | Строка | Bugs Iteration (KL.Bugs_Iteration: String) | APP | `scalar` | оба |  |
| 150 | `buildEnvironments` | Build Environments | Поль. | Текст | Build Environments (KL.BuildEnvironments: PlainText) | PRL | `scalar` | оба |  |
| 151 | `buildInstalledURS` | Build Installed URS | Поль. | Строка | Build installed URS (KL.Build_Installed_URS: String) | PRL, APP | `scalar` | оба |  |
| 152 | `buildNumberInstalledToURS` | Build Number Installed to URS | Поль. | Строка | Build Number Installed to URS (KL.Build_Number_Installed_to_URS: String) | PRL | `scalar` | оба |  |
| 153 | `buildResultsPath` | Build Results Path | Поль. | Строка | Build Results Path (KL.BuildResultsPath: String) | DLV | `scalar` | оба |  |
| 154 | `buildScripts` | Build Scripts | Поль. | Текст | Build Scripts (KL.Build_Scripts: PlainText) | PRL | `scalar` | оба |  |
| 155 | `businessValue` | Business Value | Поль. | Число | Business Value (Microsoft.VSTS.Common.BusinessValue: Integer) | PRD, MAJ, APP, EPC, FTR | `scalar` | оба |  |
| 156 | `calculatedReadyDate` | Calculated Ready Date | Поль. | Дата | Calculated Ready Date (KL.CalculatedReadyDate: DateTime) | FTR | `scalar` | оба |  |
| 157 | `ccDate` | CC Date | Поль. | Дата | CC Date (KL.CCDate: DateTime) | APP | `scalar` | оба | В документе «Выпуск продукта» код напечатан с кириллической «С» (KL.CСDate) — опечатка исходного .docx, поле одно. |
| 158 | `ccDate` | CC Date | Поль. | Дата | CC Date (KL.CСDate: DateTime) | PRL | `scalar` | оба | В документе «Выпуск продукта» код напечатан с кириллической «С» (KL.CСDate) — опечатка исходного .docx, поле одно. |
| 159 | `ccReviewId` | CC Review Id | Поль. | Строка | CC Review Id (KL.CC_ReviewId: String) | CHR | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 160 | `certificates` | Certificates | Поль. | Строка | Certificates (KL.Certificates: String) | PRL | `scalar` | оба |  |
| 161 | `certificationManager` | Certification Manager | Поль. | Строка | Certification Manager (KL.CertificationManager: String) | PRL | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 162 | `certificationRegulators` | Certification Regulators | Поль. | Текст | Certification Regulators (KL.Certification_Regulators: PlainText) | PRL, APP | `scalar` | оба |  |
| 163 | `certificationRequirementsStatus` | Certification Requirements Status | Поль. | Строка | Certification Requirements Status (KL.Certification_Requirements_Status: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 164 | `certificationSupportTill` | Certification Support till | Поль. | Дата | Certification Support till (KL.Certification_Support_till: DateTime) | PRL | `scalar` | оба |  |
| 165 | `certifiedApplication` | Certified Application | Поль. | Строка | Certified Application (KL.CertifiedApplication: String) | APP | `scalar` | оба |  |
| 166 | `certifiedRelease` | Certified Release | Поль. | Строка | Certified Release (KL.CertifiedRelease: String) | PRL | `scalar` | оба |  |
| 167 | `changesetNumbers` | Changeset Numbers | Поль. | Текст | Changeset Numbers (KL.Changesetnumbers: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 168 | `childBugState` | Child Bug State | Поль. | Строка | Child Bug State (KL.BC.ChildBugState: String) | BUG | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 169 | `childPDK` | Child PDK | Поль. | Строка | Child PDK (KL.BC.ChildPDK: String) | BUG | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 170 | `childPDKBugState` | Child PDK Bug State | Поль. | Строка | Child PDK Bug State (KL.BC.ChildPDKBugState: String) | BUG | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 171 | `childProject` | Child Project | Поль. | Строка | Child Project (KL.BC.ChildProject: String) | BUG | `scalar` | оба |  |
| 172 | `chinaDate` | China Date | Поль. | Дата | China Date (KL.ChinaDate: DateTime) | PRL, APP | `scalar` | оба |  |
| 173 | `closedBy` | Closed by | Поль. | Строка | Closed by (Microsoft.VSTS.Common.ClosedBy: String) | PRD, MAJ, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `user` | readOnly | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 174 | `closedDate` | Closed Date | Поль. | Дата-время | Closed Date (Microsoft.VSTS.Common.ClosedDate: DateTime) | PRD, MAJ, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. |
| 175 | `codebaseReleaseName` | Codebase Release Name | Поль. | Строка | Codebase Release Name (KL.CodebaseReleaseName: String) | PRL | `scalar` | оба |  |
| 176 | `codeSigningCertificates` | Code Signing Certificates | Поль. | Текст | Code Signing Certificates (KL.Code_Signing_Certificates: PlainText) | PRL | `scalar` | оба |  |
| 177 | `commentForPatents` | Comment for Patents | Поль. | Текст | Comment for Patents (KL.CommentForPatents: PlainText) | REQ | `scalar` | оба |  |
| 178 | `commentForRequest` | Comment for Request | Поль. | Текст | Comment for Request (KL.CommentForRequest: PlainText) | PRL, REQ, APP | `scalar` | оба |  |
| 179 | `commentForRollback` | Comment for Rollback | Поль. | Текст | Comment for Rollback (KL.CommentForRollback: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 180 | `commentsForApprovers` | Comments for Approvers | Поль. | Текст | Comments for Approvers (KL.CommentsforApprovers: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 181 | `commentsForCustomSupportChannel` | Comments for Custom Support Channel | Поль. | Текст | Comments for Custom Support Channel (KL.CommentsforCustomSupportChannel: PlainText) | PRL | `scalar` | оба |  |
| 182 | `commentsMarking` | Comments Marking | Поль. | Текст | Comments Marking (KL.CommentsMarking: PlainText) | SUP | `scalar` | оба |  |
| 183 | `committed` | Committed | Поль. | Строка | Committed (Microsoft.VSTS.CMMI.Committed: String) | REQ | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 184 | `compliedWithInfoSecReqs` | Complied with InfoSec Reqs | Поль. | Строка | Complied with InfoSec Reqs (KL.CompliedWithInfoSecReqs: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 185 | `configurationTestResults` | Configuration Test Results | Поль. | Текст | Configuration Test Results (KL.Configuration_Test_Results: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 186 | `contactForURS` | Contact for URS | Поль. | Строка | Contact for URS (KL.ContactForURS: String) | MAJ, PRL, APP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 187 | `containsExperimentalFeatures` | Contains Experimental Features | Поль. | Строка | Contains Experimental Features (KL.ContainsExperimentalFeatures: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 188 | `containsTheFeaturesForMarketing` | Contains the Features for Marketing | Поль. | Строка | Contains the Features for Marketing (KL.Contains_the_Ffeatures_for_Marketing: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 189 | `contingencyPlan` | Contingency Plan | Поль. | Текст | Contingency Plan (Microsoft.VSTS.CMMI.ContingencyPlan: HTML) | RSK | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 190 | `contractTemplate` | Contract Template | Поль. | Строка | Contract Template (KL.ContractTemplate: String) | ISS | `scalar` | оба |  |
| 191 | `conversationId` | Conversation Id | Поль. | Строка | Conversation Id (KL.ConversationId: String) | SUP | `scalar` | оба |  |
| 192 | `conversionToPubDate` | Conversion to Pub Date | Поль. | Дата | Conversion to Pub Date (KL.ConversiontoPubDate: DateTime) | DLV | `scalar` | оба |  |
| 193 | `cosmeticsAndLinguisticsTestResults` | Cosmetics and Linguistics Test Results | Поль. | Текст | Cosmetics and Linguistics Test Results (KL.Cosmetics_and_Linguistics_Test_Results: PlainText) | PRL | `scalar` | оба |  |
| 194 | `countActiveBugs` | Count Active Bugs | Поль. | Строка | Count Active Bugs (KL.Count_Active_Bugs: String) | PRL | `scalar` | оба |  |
| 195 | `countOfDeferredBugs` | Count of Deferred Bugs | Поль. | Строка | Count of Deferred Bugs (KL.Count_of_Deferred_Bugs: String) | PRL | `scalar` | оба |  |
| 196 | `countOfFixedBug` | Count of Fixed Bug | Поль. | Текст | Count of Fixed Bug (KL.CountOfFixedBug: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 197 | `coveredWithTests` | Covered with Tests | Поль. | Строка | Covered with Tests (KL.CoveredWithTests String) | REQ | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 198 | `crDate` | CR Date | Поль. | Дата | CR Date (KL.CRDate: DateTime) | PRL | `scalar` | оба |  |
| 199 | `createRiskGPM` | Create Risk GPM | Поль. | Строка | Create Risk GPM (KL.CreateRiskGPM: String) | RSK | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 200 | `currentEffort` | Current Effort | Поль. | Число | Current Effort (KL.CurrentEffort: Double) | REQ, TSK, CHR, BUG, USR, FTR, DLV | `scalar` | оба |  |
| 201 | `currentUser` | Current User | Поль. | Строка | Current User (KL.CurrentUser: String) | REQ, TSK, CHR, BUG, USR, FTR, DLV | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 202 | `customer` | Customer | Поль. | Строка | Customer (KL.Customer: String) | MAJ, PRL | `scalar` | оба |  |
| 203 | `customerCountry` | Customer Country | Поль. | Строка | Customer Country (KL.CustomerCountry: String) | ISS | `scalar` | оба |  |
| 204 | `customerJourneyPhase` | Customer Journey Phase | Поль. | Строка | Customer Journey Phase (KL.Risk.CustomerJourneyPhase: String) | RSK | `scalar` | оба |  |
| 205 | `customerName` | Customer Name | Поль. | Строка | Customer Name (KL.CustomerName: String) | ISS | `scalar` | оба |  |
| 206 | `databaseUpdateOnlyTill` | Database Update Only till | Поль. | Дата | Database Update Only till (KL.DatabaseUpdateOnlyTill: DateTime) | PRL | `scalar` | оба |  |
| 207 | `daysForReleaseDecision` | Days for Release Decision | Поль. | Число | Days for Release Decision (KL.DaysForReleaseDecision: Integer) | PRD | `scalar` | оба |  |
| 208 | `daysForReleaseNotification` | Days for Release Notification | Поль. | Число | Days for Release Notification (KL.DaysForReleaseNotification: Integer) | PRD | `scalar` | оба |  |
| 209 | `daysForTestsProgramRelease` | Days for Tests Program Release | Поль. | Строка | Days for Tests Program Release (KL.DaysForTestsProgramRelease: Integer) | PRD | `scalar` | оба |  |
| 210 | `deadlineDate` | Deadline Date | Поль. | Дата | Deadline Date (KL.Deadline_Date: DateTime) | CHR | `scalar` | оба |  |
| 211 | `deadlineForCustomer` | Deadline for Customer | Поль. | Дата | Deadline for Customer (KL.RnD.DeadlineForCustomer: DateTime) | CHR | `scalar` | оба |  |
| 212 | `debugSymbolFiles` | Debug Symbol Files | Поль. | Текст | Debug Symbol Files (KL.Debug_Symbol_Files: PlainText) | PRL | `scalar` | оба |  |
| 213 | `decompositionDone` | Decomposition Done | Поль. | Строка | Decomposition Done (KL.DecompositionDone: String) | REQ | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 214 | `decompositionExpectedDate` | Decomposition Expected Date | Поль. | Дата | Decomposition Expected Date (KL.DecompositionExpectedDate: DateTime) | REQ | `scalar` | оба |  |
| 215 | `decompositionReadyDate` | Decomposition Ready Date | Поль. | Дата | Decomposition Ready Date (KL.DecompositionReadyDate: DateTime) | REQ, CHR | `scalar` | оба |  |
| 216 | `deferBugGroup` | Defer Bug Group | Поль. | Строка | Defer Bug Group (KL.DeferBugGroup: String) | PRD | `scalar` | оба |  |
| 217 | `deferredBugs` | Deferred Bugs | Поль. | Текст | Deferred Bugs (KL.Deferred_Bugs: PlainText) | PRL | `scalar` | оба |  |
| 218 | `deferredBugsWithJustification` | Deferred Bugs with Justification | Поль. | Текст | Deferred Bugs with Justification (KL.Deferred_Bugs_with_Justification: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 219 | `definitionReadyDate` | Definition Ready Date | Поль. | Дата | Definition Ready Date (KL.DefinitionReadyDate: DateTime) | CHR | `scalar` | оба |  |
| 220 | `delayCategory` | Delay Category | Поль. | Строка | Delay Category (KL.DelayCategory: String) | PRL | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 221 | `delivery` | Delivery | Поль. | Строка | Delivery (KL.Delivery: String) | CHR | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 222 | `deliveryState` | Delivery State | Поль. | Строка | Delivery State (KL.DeliveryState: String) | CHR | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 223 | `deliveryStateChangedDate` | Delivery State Changed Date | Поль. | Дата | Delivery State Changed Date (KL.DeliveryStateChangedDate: DateTime) | CHR | `scalar` | оба |  |
| 224 | `deliveryStateWorkingHours` | Delivery State Working Hours | Поль. | Число | Delivery State Working Hours (KL.Delivery_State_Working_Hours: Integer) | CHR | `scalar` | оба |  |
| 225 | `deliveryType` | Delivery Type | Поль. | Строка | Delivery Type (KL.DeliveryType: String) | PRL | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 226 | `design` | Design | Поль. | Строка | Design (KL.Design: String) | REQ | `scalar` | оба |  |
| 227 | `designDevelopment` | 3 – Design/Development | Поль. | Число | 3 – Design/Development (KL.Products.3_DesignDevelopment: Double) | PRL | `scalar` | оба |  |
| 228 | `devMajorVersion` | Dev Major Version | Поль. | Строка | Dev Major Version (KL.DevMajorVersion: String) | MAJ | `scalar` | оба |  |
| 229 | `discipline` | Discipline | Поль. | Строка | Discipline (Microsoft.VSTS.Common.Discipline: String) | REQ, TSK, CHR, BUG, USR, SUP, DLV | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 230 | `dlAssignedTo` | DL Assigned to | Поль. | Строка | DL Assigned to (KL.DLAssignedTo: String) | REQ | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 231 | `dlDetails` | DL Details | Поль. | Текст | DL Details (KL.DLDetails: PlainText) | REQ | `scalar` | оба |  |
| 232 | `dlEstimation` | DL Estimation | Поль. | Число | DL Estimation (KL.DLEstimation: Double) | REQ | `scalar` | оба |  |
| 233 | `dlStatus` | DL Status | Поль. | Строка | DL Status (KL.DLStatus: String) | REQ | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 234 | `docLocManager` | DocLoc Manager | Поль. | Строка | DocLoc Manager (KL.DocLocManager: String) | MAJ, PRL, APP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 235 | `documentations` | Documentations | Поль. | Текст | Documentations (KL.Documentations: PlainText) | PRL | `scalar` | оба |  |
| 236 | `doR` | DoR | Поль. | Строка | DoR (KL.DoR: String) | FTR | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 237 | `eaDescriptionHTML` | EA Description HTML | Поль. | Текст | EA Description HTML (KL.EA_DescriptionHTML: HTML) | REQ | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 238 | `education` | 1 – Education | Поль. | Число | 1 – Education (KL.Products.1_Education: Double) | PRL | `scalar` | оба |  |
| 239 | `effortDate` | Effort Date | Поль. | Дата | Effort Date (KL.EffortDate: DateTime) | REQ, TSK, CHR, BUG, USR, FTR, DLV | `scalar` | оба |  |
| 240 | `endOfSupportApprovalState` | End Of Support Approval State | Поль. | Строка | End of Support Approval State (KL.End_of_Support_Approval_State: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 241 | `endOfSupportDate` | End of Support Date | Поль. | Дата | End of Support Date (KL.EndOfSupportDate: DateTime) | PRL | `scalar` | оба |  |
| 242 | `endOfSupportReason` | End of Support Reason | Поль. | Текст | End of Support Reason (KL.EndOfSupportReason: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 243 | `escalationLevel` | Escalation Level | Поль. | Строка | Escalation Level (KL.EscalationLevel: String) | ISS | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 244 | `estimationExpectedDate` | Estimation Expected Date | Поль. | Дата | Estimation Expected Date (KL.EstimationExpectedDate: DateTime) | REQ, CHR | `scalar` | оба |  |
| 245 | `estimationReadyDate` | Estimation Ready Date | Поль. | Дата | Estimation Ready Date (KL.EstimationReadyDate: DateTime) | REQ, CHR | `scalar` | оба |  |
| 246 | `eula` | EULA | Поль. | Текст | EULA (KL.EULA: PlainText) | PRL | `scalar` | оба |  |
| 247 | `excludeFromPublicSecurityIssue` | Exclude from Public Security Issue | Поль. | Строка | Exclude from Public Security Issue (KL.PSI.Exclude: String) | APP | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 248 | `excludeFromPublicSecurityIssueReason` | Exclude from Public Security Issue Reason | Поль. | Строка | Exclude from Public Security Issue Reason (KL.PSI.ExcludeReason String) | APP | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 249 | `expectedDevResolveDate` | Expected Dev Resolve Date | Поль. | Дата | Expected Dev Resolve Date (KL.RnD.ExpectedDevResolveDate: DateTime) | BUG | `scalar` | оба |  |
| 250 | `extendedSupportTill` | Extended Support till | Поль. | Текст | Extended Support till (KL.Extended_Support_till: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 251 | `extendedSupportTillDate` | Extended Support till Date | Поль. | Дата | Extended Support till Date (KL.Extended_Support_till_Date: DateTime) | PRL | `scalar` | оба |  |
| 252 | `externalAutomation` | External Automation | Поль. | Текст | External Automation (KL.External_Automation: HTML) | PRL, REQ, CHR, RSK, FTR | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 253 | `externalLinkCount` | External Link Count | Поль. | Число | External Link Count (System.ExternalLinkCount: Integer) | все 16 | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 254 | `externalQAStatus` | External QA Status | Поль. | Строка | External QA Status (KL.External_QA_Status: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 255 | `externalTestResults` | External Test Results | Поль. | Текст | External Test Results (KL.External_Test_Results: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 256 | `fastTrackState` | Fast Track State | Поль. | Строка | Fast Track State (UrbanTurtle.FastTrackState: String) | REQ | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 257 | `finalBuildTestDuration` | Final Build Test Duration | Поль. | Число | Final Build Test Duration (KL.FinalBuildTestDuration: Integer) | PRL | `scalar` | оба |  |
| 258 | `finalTestReport` | Final Test Report | Поль. | Текст | Final Test Report (KL.Final_Test_Report: PlainText) | PRL | `scalar` | оба |  |
| 259 | `firebaseProjects` | Firebase Projects | Поль. | Строка | Firebase Projects (KL.FirebaseProjects: String) | APP | `scalar` | оба |  |
| 260 | `fixedBugsQuery` | Fixed Bugs Query | Поль. | Текст | Fixed Bugs Query (KL.FixedBugsQuery: PlainText) | PRL | `scalar` | оба |  |
| 261 | `forbiddentContentProfile` | Forbiddent Content Profile | Поль. | Текст | Forbiddent Content Profile (KL.ForbiddentContentProfile: PlainText) | APP | `scalar` | оба |  |
| 262 | `forProductNameAndVersionNumber` | For Product Name and Version Number | Поль. | Строка | For Product Name and Version Number (KL.ForProductNameAndVersionNumber: String) | PRL | `scalar` | оба |  |
| 263 | `foundIn` | Found in | Поль. | Строка | Found in (Microsoft.VSTS.Build.FoundIn: String) | RSK, BUG, ISS | `scalar` | оба |  |
| 264 | `fsbDate` | FSB Date | Поль. | Дата | FSB Date (KL.FSBDate: DateTime) | PRL, APP | `scalar` | оба |  |
| 265 | `fstecDate` | FSTEC Date | Поль. | Дата | FSTEC Date (KL.FstecDate: DateTime) | PRL, APP | `scalar` | оба |  |
| 266 | `fteProfit` | FTE Profit | Поль. | Число | FTE Profit (KL.FTE_Profit: Double) | FTR | `scalar` | оба |  |
| 267 | `fullSupportTill` | Full Support till | Поль. | Дата | Full Support till (KL.Full_Support_till: DateTime) | PRL | `scalar` | оба |  |
| 268 | `functionalTestPlan` | Functional Test Plan | Поль. | Текст | Functional Test Plan (KL.FunctionalTestPlan: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 269 | `gitLinesAdd` | Git Lines Add | Поль. | Число | Git_Lines_Add (KL.Git_Lines_Add Integer) | TSK, CHR, BUG, ISS, USR, FTR | `scalar` | оба |  |
| 270 | `gitLinesRemove` | Git Lines Remove | Поль. | Число | Git_Lines_Remove (KL.Git_Lines_Remove: Integer) | TSK, CHR, BUG, ISS, USR, FTR | `scalar` | оба |  |
| 271 | `globalPrio` | Global Prio | Поль. | Число | Global Prio (KL.GlobalPrio: Double) | CHR, EPC, FTR | `scalar` | оба |  |
| 272 | `hiddenFiledForReqsState` | Hidden Filed for Reqs State | Поль. | Строка | Hidden Filed for Reqs State (KL.HiddenFiledforReqsState: String) | CHR | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 273 | `highLevelEstimationStatus` | High Level Estimation Status | Поль. | Строка | High Level Estimation Status (KL.High_Level_Estimation_Status: String) | REQ | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 274 | `hleAMTD` | HLE AMTD | Поль. | Число | HLE AMTD (KL.HLE_AMTD: Double) | CHR | `scalar` | оба |  |
| 275 | `hleCommon` | HLE Common | Поль. | Число | HLE Common (KL.HLE_Common: Double) | CHR | `scalar` | оба |  |
| 276 | `hleDays` | HLE Days | Поль. | Число | HLE Days (KL.HLE_Days: Integer) | FTR | `scalar` | оба |  |
| 277 | `hleEncryption` | HLE Encryption | Поль. | Число | HLE Encryption (KL.HLE_Encryption: Double) | CHR | `scalar` | оба |  |
| 278 | `hleNetwork` | HLE Network | Поль. | Число | HLE Network (KL.HLE_Network: Double) | CHR | `scalar` | оба |  |
| 279 | `hleProtection` | HLE Protection | Поль. | Число | HLE Protection (KL.HLE_Protection: Double) | CHR | `scalar` | оба |  |
| 280 | `howFound` | How Found | Поль. | Строка | How Found (Microsoft.VSTS.CMMI.HowFound: String) | BUG | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 281 | `hyperlinkCount` | Hyperlink Count | Поль. | Число | Hyperlink Count (System.HyperLinkCount: Integer) | все 16 | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 282 | `impactAssessmentHTML` | Impact Assessment HTML | Поль. | Текст | Impact Assessment HTML (Microsoft.VSTS.CMMI.ImpactAssessmentHTML: HTML) | REQ | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 283 | `impactOn` | Impact on | Поль. | Текст | Impact on (KL.ZUF.ImpactOn: PlainText) | RSK | `scalar` | оба |  |
| 284 | `impactOnArchitecture` | Impact on Architecture | Поль. | Текст | Impact on Architecture (Microsoft.VSTS.CMMI.ImpactOnArchitecture: HTML) | REQ, CHR, DLV | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 285 | `impactOnDevelopment` | Impact on Development | Поль. | Текст | Impact on Development (Microsoft.VSTS.CMMI.ImpactOnDevelopment: HTML) | CHR, DLV | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 286 | `impactOnLegal` | Impact on Legal | Поль. | Строка | Impact on Legal (KL.ImpactOnLegal: String) | PRL, REQ, CHR | `scalar` | оба |  |
| 287 | `impactOnLegalText` | Impact on Legal Text | Поль. | Текст | Impact on Legal Text (KL.ImpactOnLegalText PlainText) | CHR | `scalar` | оба |  |
| 288 | `impactOnTechnicalPublications` | Impact on Technical Publications | Поль. | Текст | Impact on Technical Publications (Microsoft.VSTS.CMMI.ImpactOnTechnicalPublications: HTML) | CHR, DLV | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 289 | `impactOnTest` | Impact on Test | Поль. | Текст | Impact on Test (Microsoft.VSTS.CMMI.ImpactOnTest: HTML) | CHR, DLV | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 290 | `impactOnTestingPresent` | Impact on Testing Present | Поль. | Строка | Impact on Testing Present (KL.Impact_on_Testing_Present: String) | CHR | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 291 | `impactOnUserExperience` | Impact on User Experience | Поль. | Текст | Impact on User Experience (Microsoft.VSTS.CMMI.ImpactOnUserExperience: HTML) | CHR, DLV | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 292 | `implementation` | Implementation | Поль. | Строка | Implementation (KL.Implementation: String) | REQ | `scalar` | оба |  |
| 293 | `incidentCategory` | Incident Category | Поль. | Строка | Incident Category (KL.IncidentCategory: String) | ISS | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 294 | `infoSecRequirementsQuery` | InfoSec Requirements Query | Поль. | Текст | InfoSec Requirements Query (KL.InfoSec_Requirements_Query: PlainText) | PRL | `scalar` | оба |  |
| 295 | `infoSecurityAcceptance` | InfoSecurity Acceptance | Поль. | Строка | InfoSecurity Acceptance (KL.InfoSecurity_Acceptance: String) | REQ, CHR, USR, FTR | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 296 | `infrastructure` | Infrastructure | Поль. | Строка | Infrastructure (KL.Infrastructure: String) | PRL, REQ | `scalar` | оба |  |
| 297 | `initialCustomer` | Initial Customer | Поль. | Строка | Initial Customer (KL.InitialCustomer: String) | CHR | `scalar` | оба |  |
| 298 | `integratedInDelivery` | Integrated in Delivery | Поль. | Строка | Integrated in Delivery (KL.Integrated_in_Delivery: String) | CHR | `scalar` | оба |  |
| 299 | `integratedInDriver` | Integrated in Driver | Поль. | Строка | Integrated in Driver (KL.IntegratedInDriver: String) | CHR | `scalar` | оба |  |
| 300 | `integrationBuild` | Integration Build | Поль. | Строка | Integration Build (Microsoft.VSTS.Build.IntegrationBuild: String) | MAJ, REQ, TSK, CHR, RSK, BUG, ISS, USR, EPC, SUP, FTR, DLV | `scalar` | оба |  |
| 301 | `integrationEndDate` | Integration End Date | Поль. | Дата | Integration End Date (KL.IntegrationEndDate: DateTime) | DLV | `scalar` | оба |  |
| 302 | `integrationStartDate` | Integration Start Date | Поль. | Дата | Integration Start Date (KL.IntegrationStartDate: DateTime) | DLV | `scalar` | оба |  |
| 303 | `integrationTestResults` | Integration Test Results | Поль. | Текст | Integration Test Results (KL.Integration_Test_Results: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 304 | `intranetReleaseId` | Intranet Release Id | Поль. | Число | Intranet Release Id (KL.IntranetReleaseId: Integer) | PRL | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 305 | `ipmsLegalBRSSRS` | IPMS Legal BRS SRS | Поль. | Текст | IPMS Legal BRS SRS (KL.IPMS_Legal_BRS_SRS: PlainText) | REQ | `scalar` | оба |  |
| 306 | `ipmsLegalId` | IPMS Legal Id | Поль. | Число | IPMS Legal Id (KL.IPMSLegalId: Integer) | REQ | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 307 | `ipmsPatentClearance` | IPMS Patent Clearance | Поль. | Текст | IPMS Patent Clearance (KL.IPMS_Patent_Clearance: PlainText) | REQ | `scalar` | оба |  |
| 308 | `ipmsPatentId` | IPMS Patent Id | Поль. | Число | IPMS Patent Id (KL.IPMSPatentId: Integer) | REQ | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 309 | `iroDone` | IRO Done | Поль. | Строка | IRO Done (KL.IRODone: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 310 | `isKBR` | Is KBR | Поль. | Строка | Is KBR (KL.Is_KBR: String) | REQ, CHR | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 311 | `issueType` | Issue Type | Поль. | Строка | Issue Type (KL.IssueType: String) | ISS, SUP | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 312 | `isSupported` | Is Supported | Поль. | Строка | Is Supported (KL.IsSupported: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 313 | `isTRDateAutoConfirmed` | Is TR Date Auto Confirmed | Поль. | Строка | Is TR Date Auto Confirmed (KL.IsTRDateAutoConfirmed: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 314 | `iterationEstimate` | Iteration Estimate | Поль. | Число | Iteration Estimate (KL.IterationEstimate: Double) | CHR | `scalar` | оба |  |
| 315 | `iterationId` | Iteration Id | Поль. | Число | Iteration Id (System.IterationId: Integer) | все 16 | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 316 | `iterationPathValidation` | Iteration Path Validation | Поль. | Строка | Iteration Path Validation (KL.RnD.IterationPathValidation: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 317 | `itsKART` | Its KART | Поль. | Строка | Its KART (KL.itsKART: String) | PRL | `scalar` | оба |  |
| 318 | `jiraDRBugs` | Jira DR Bugs | Поль. | Текст | Jira DR Bugs (KL.Jira_DR_Bugs: HTML) | RSK | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 319 | `jiraId` | Jira Id | Поль. | Строка | Jira Id (KL.JiraID: String) | PRD, MAJ, PRL, REQ, RSK, MST, APP | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 281): имя поля — `KL.JiraID`, и `MST` входит в перечень типов. ⚠ Остаточное расхождение за пределами «Вехи»: реестр относит поле к `MAJ`, `PRL`, `TSK`, `CHR`, `BUG`, `MST`, `APP`, а строка называет `PRD`, `REQ`, `RSK` — разбирается полным потоком, не пилотом. |
| 320 | `justification` | Justification | Поль. | Текст | Justification (Microsoft.VSTS.CMMI.Justification: HTML) | CHR, DLV | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 321 | `kbrKPICheckDate` | KBR KPI Check Date | Поль. | Дата | KBR KPI Check Date (KL.KBR_KPI_Check_Date: DateTime) | REQ | `scalar` | оба |  |
| 322 | `klResolution` | KL Resolution | Поль. | Строка | KL Resolution (KL.KL_Resolution: String) | ISS | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 323 | `knowledgeBaseNeed` | Knowledge Base Need | Поль. | Строка | Knowledge Base Need (KL.KnowledgeBaseNeed: String) | PRL | `scalar` | оба |  |
| 324 | `kpcReady` | KPC Ready | Поль. | Строка | KPC Ready (KL.KPCReady: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 325 | `ksnUsage` | KSN Usage | Поль. | Строка | KSN Usage (KL.KSN_Usage: String) | PRL | `scalar` | оба |  |
| 326 | `kzDate` | KZ Date | Поль. | Дата | KZ Date (KL.KzDate: DateTime) | PRL, APP | `scalar` | оба |  |
| 327 | `lastCompletedPRDate` | Last Completed PR Date | Поль. | Дата | Last Completed PR Date (KL.LastCompletedPRDate: DateTime) | CHR | `scalar` | оба |  |
| 328 | `lastPDK` | Last PDK | Поль. | Строка | Last PDK (KL.LastPDK: String) | CHR | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 329 | `launchManager` | Launch Manager | Поль. | Строка | Launch Manager (KL.LaunchManager: String) | PRL, APP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 330 | `legalExpertiseDone` | Legal Expertise Done | Поль. | Строка | Legal Expertise Done (KL.LegalExpertiseDone: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 331 | `legalQuestionnaireComplete` | Legal Questionnaire Complete | Поль. | Строка | Legal Questionnaire Complete (KL.LegalQuestionnaireComplete: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 332 | `legalStatus` | Legal Status | Поль. | Строка | Legal Status (KL.LegalStatus: String) | REQ | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 333 | `lifecycleSupportPassport` | Lifecycle Support Passport | Поль. | Строка | Lifecycle Support Passport (KL.LifecycleSupportPassport: String) | PRL | `scalar` | оба |  |
| 334 | `limitedSupportTill` | Limited Support till | Поль. | Дата | Limited Support till (KL.Limited_Support_till: DateTime) | PRL | `scalar` | оба |  |
| 335 | `linkedSizingCalculator` | Linked Sizing Calculator | Поль. | Строка | Linked Sizing Calculator (KL.LinkedSizingCalculator: String) | PRL | `scalar` | оба |  |
| 336 | `linkToInstructionForInstalling` | Link to Instruction for Installing | Поль. | Текст | Link to Instruction for Installing (KL.LinkToInstructionForInstalling: PlainText) | PRL | `scalar` | оба |  |
| 337 | `linkToIPMSProject` | Link to IPMS Project | Поль. | Текст | Link to IPMS Project (KL.LinkToIPMSProject: PlainText) | PRL | `scalar` | оба |  |
| 338 | `linkToIPMSTopLevelProject` | Link to IPMS Top-Level Project | Поль. | Строка | Link to IPMS Top-Level Project (KL.LinktoIPMSTopLevelProject: String) | PRD, MAJ | `scalar` | оба |  |
| 339 | `linkToTheParentProductRelease` | Link to the Parent Product Release | Поль. | Текст | Link to the Parent Product Release (KL.ParentProductRelease: PlainText) | PRL | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 340 | `localizationNameAndRegion` | Localization Name and Region | Поль. | Текст | Localization Name and Region (KL.LocalizationNameAndRegion: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 341 | `marketingDescription` | Marketing Description | Поль. | Текст | Marketing Description (KL.MarketingDescription: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 342 | `marketingFeature` | Marketing Feature | Поль. | Строка | Marketing Feature (KL.MarketingFeature: String) | PRL, REQ | `scalar` | оба |  |
| 343 | `marketingManager` | Marketing Manager | Поль. | Строка | Marketing Manager (KL.MarketingManager: String) | REQ | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 344 | `marketingTitle` | Marketing Title | Поль. | Строка | Marketing Title (KL.Marketing_Title: String) | CHR | `scalar` | оба |  |
| 345 | `marketingTitleEng` | Marketing Title Eng | Поль. | Строка | Marketing Title Eng (KL.Marketing_Title_Eng: String) | CHR | `scalar` | оба |  |
| 346 | `marketingVersion` | Marketing Version | Поль. | Строка | Marketing Version (KL.MarketingVersion: String) | PRL | `scalar` | оба |  |
| 347 | `milestonesDate` | Milestone Date | Поль. | Дата | Date (KL.MilestonesDate: DateTime) | MST | `scalar` | оба | ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 319): код атрибута — `milestonesDate`, поле — `KL.MilestonesDate`; написание `Custom.MilestoneDate` было ошибкой исходного документа. Обязательное поле типа. |
| 593 | `milestonesType` | Milestone Type | Поль. | Строка | Type (KL.MilestonesType: String) | MST | `enum` | оба | ДОБАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 320): обязательное поле типа «Веха», строки в исходной таблице не было вовсе. Список значений зависит от области — двадцать значений, объединение двух списков; перечень в реестре, раздел «Статусная модель и обязательность полей». |
| 348 | `mitigationDate` | Mitigation Date | Поль. | Дата | Mitigation Date (KL.MitigationDate: DateTime) | RSK | `scalar` | оба |  |
| 349 | `mitigationPlan` | Mitigation Plan | Поль. | Текст | Mitigation Plan (Microsoft.VSTS.CMMI.MitigationPlan: HTML) | RSK | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 350 | `mitigationTriggers` | Mitigation Triggers | Поль. | Текст | Mitigation Triggers (Microsoft.VSTS.CMMI.MitigationTriggers: HTML) | RSK | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 351 | `mockups` | Mockups | Поль. | Строка | Mockups (KL.Mockups: String) | PRL, REQ | `scalar` | оба |  |
| 352 | `mockupsLinks` | Mockups Links | Поль. | Текст | Mockups Links (KL.MockupsLinks: HTML) | REQ | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 353 | `moDate` | MO Date | Поль. | Дата | MO Date (KL.MoDate: DateTime) | PRL, APP | `scalar` | оба |  |
| 354 | `multiplePlatform` | Multiple Platform | Поль. | Строка | Multiple Platform (KL.MultiplePlatform: String) | PRL | `scalar` | оба |  |
| 355 | `ncirccDate` | NCIRCC Date | Поль. | Дата | NCIRCC Date (KL.NCIRCCDate: DateTime) | PRL, APP | `scalar` | оба |  |
| 356 | `needMockups` | Need Mockups | Поль. | Строка | Need Mockups (KL.NeedMockups: String) | REQ | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 357 | `needTaskForAnalyst` | Need Task for Analyst | Поль. | Строка | Need Task for Analyst (KL.NeedTaskForAnalyst: String) | REQ | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 358 | `nodeName` | Node Name | Поль. | Строка | Node Name (System.NodeName: String) | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 359 | `onMaintenance` | On Maintenance | Поль. | Строка | On Maintenance (KL.OnMaintenance: String) | APP | `scalar` | оба |  |
| 360 | `originalBugFixEstimate` | Original BugFix Estimate | Поль. | Число | Original BugFix Estimate (KL.OriginalBugFixEstimate: Double) | CHR | `scalar` | оба |  |
| 361 | `originalEstimate` | Original Estimate | Поль. | Число | Original Estimate (Microsoft.VSTS.Scheduling.OriginalEstimate: Double) | REQ, CHR, USR, FTR | `scalar` | оба |  |
| 362 | `originalProduct` | Original Product | Поль. | Строка | Original Product (KL.Original_Product: String) | BUG | `scalar` | оба |  |
| 363 | `originalProductReleaseVerdict` | Original Product Release Verdict | Поль. | Текст | Original Product Release Verdict (KL.OriginalProductReleaseVerdict: PlainText) | PRL | `scalar` | оба |  |
| 364 | `originator` | Originator | Поль. | Строка | Originator (KL.Originator: String) | REQ, SUP, FTR | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 365 | `originatorForIT` | Originator for IT | Поль. | Строка | Originator for IT (KL.OriginatorForIT: String) | BUG | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 366 | `osVersion` | OS Version | Поль. | Строка | OS Version (KL.RnD.OSVersion: String) | BUG | `scalar` | оба |  |
| 367 | `parentBugChain` | Parent Bug Chain | Поль. | Строка | Parent Bug Chain (KL.ParentBugChain: String) | BUG | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 368 | `parentFoundIn` | Parent Found in | Поль. | Строка | Parent Found in (KL.BC.ParentFoundIn: String) | BUG | `scalar` | оба |  |
| 369 | `parentInfoProvider` | Parent Info Provider | Поль. | Строка | Parent Info Provider (KL.BC.ParentInfoProvider: String) | BUG | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 370 | `parentOriginator` | Parent Originator | Поль. | Строка | Parent Originator (KL.ParentOriginator: String) | CHR | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 371 | `parentPrioIndex` | Parent Prio Index | Поль. | Число | Parent Prio Index (KL.Parent_PrioIndex: Double) | CHR | `scalar` | оба |  |
| 372 | `parentProduct` | Parent Product | Поль. | Строка | Parent Product (KL.Parent_Product: String) | CHR | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 373 | `parentProject` | Parent Project | Поль. | Строка | Parent Project (KL.BC.ParentProject: String) | BUG | `scalar` | оба |  |
| 374 | `parentTeam` | Parent Team | Поль. | Строка | Parent Team (KL.Parent_Team: String) | CHR | `scalar` | оба |  |
| 375 | `parentTitke` | Parent Title | Поль. | Строка | Parent Title (KL.ParentTitle: String) | DLV | `scalar` | оба |  |
| 376 | `partner` | Partner | Поль. | Строка | Partner (KL.Partner: String) | PRL | `scalar` | оба |  |
| 377 | `patentsCheckStatus` | Patents Check Status | Поль. | Строка | Patents Check Status (KL.PatentsCheckStatus: String) | REQ | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 378 | `pathTo3PCFile` | Path to 3PC File | Поль. | Строка | Path to 3PC File (KL.Path_to_3PC_File: String) | APP | `scalar` | оба |  |
| 379 | `pdk` | PDK | Поль. | Строка | PDK (KL.PDK: String) | PRL, REQ, BUG | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 380 | `pdkPriority` | PDK Priority | Поль. | Число | PDK Priority (KL.PDKPriority: Double) | CHR | `scalar` | оба |  |
| 381 | `penTestingResults` | Pen Testing Results | Поль. | Текст | Pen Testing Results (KL.PenTestingResults: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 382 | `performanceTestResult` | Performance Test Result | Поль. | Текст | Performance Test Result (KL.PerformanceTestResult: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 383 | `platform` | Platform | Поль. | Строка | Platform (KL.Platform: String) | PRL | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 384 | `pluginsIncludedInTheBuild` | Plugins Included in the Build | Поль. | Текст | Plugins Included in the Build (KL.PluginsIncludedInTheBuild: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 385 | `pmoLine` | PMO Line | Поль. | Строка | PMO Line (KL.PMOLine: String) | PRD, CHR, APP, DLV | `scalar` | оба |  |
| 386 | `popularity` | Popularity | Поль. | Строка | Popularity (KL.Popularity: String) | RSK | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 387 | `prioIndex` | Prio Index | Поль. | Число | Prio Index (KL.PrioIndexDouble: Double) | PRL, REQ, CHR, FTR | `scalar` | оба |  |
| 388 | `probability` | Probability | Поль. | Число | Probability (Microsoft.VSTS.CMMI.Probability: Integer) | RSK | `scalar` | оба |  |
| 389 | `prodExpectedDate` | Prod Expected Date | Поль. | Дата | Prod Expected Date (KL.ProdExpectedDate: DateTime) | REQ, CHR, USR, FTR | `scalar` | оба |  |
| 390 | `prodReadyDate` | Prod Ready Date | Поль. | Дата | Prod Ready Date (KL.ProdReadyDate: DateTime) | REQ, CHR, USR, FTR | `scalar` | оба |  |
| 391 | `product` | Product | Поль. | Строка | Product (KL.Product: String) | PRL, REQ, TSK, CHR, BUG, USR, EPC, SUP, FTR, DLV | `scalar` | оба |  |
| 392 | `productFather` | Product Father | Поль. | Строка | Product Father (KL.ProductFather: String) | PRL, APP | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 393 | `productFoundIn` | Product Found in | Поль. | Строка | Product Found in (KL.ProductFoundIn: String) | BUG | `scalar` | оба |  |
| 394 | `productGroup` | Product Group | Поль. | Строка | Product Group (KL.ProductGroup: String) | DLV | `scalar` | оба |  |
| 395 | `productGUId` | Product GUId | Поль. | Строка | Product GUId (KL.ProductGUId: String) | CHR, BUG, DLV | `scalar` | оба |  |
| 396 | `productInformationProvider` | Product Information Provider | Поль. | Строка | Product Information Provider (KL.ProductInformationProvider: String) | BUG | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 397 | `productLine` | Product Line | Поль. | Строка | Product Line (KL.ProductLine: String) | TSK, CHR, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `scalar` | оба |  |
| 398 | `productManager` | Product Manager | Поль. | Строка | Product Manager (KIS.ProductManager: String) | PRD, MAJ, PRL, REQ, APP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 399 | `productMarketing` | Product Marketing | Поль. | Строка | ProductMarketing (KL.ProductMarketing: String) | APP | `scalar` | оба |  |
| 400 | `productPriority` | Product Priority | Поль. | Число | Product Priority (KL.ProductPriority: Integer) | CHR | `scalar` | оба |  |
| 401 | `productType` | Product Type | Поль. | Строка | Product Type (KL.ProductType: String) | PRD, PRL | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 402 | `productUsesOnlineHelp` | Product Uses Online Help | Поль. | Строка | Product Uses Online Help (KL.OnlineHelp: String) | PRL | `scalar` | оба |  |
| 403 | `productWorkItemId` | Product Work Item Id | Поль. | Число | Product Work Item Id (KL.ProductWorkItemId: Integer) | BUG | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 404 | `programTestCases` | Program Test Cases | Поль. | Строка | Program Test Cases (KL.ProgramTestCases: String) | REQ | `scalar` | оба |  |
| 405 | `programTestCasesNotes` | Program Test Cases Notes | Поль. | Текст | Program Test Cases Notes (KL.ProgramTestCasesNotes: HTML) | REQ | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 406 | `projectAreaPath` | Project Area Path | Поль. | Строка | Project Area Path (KL.PSI.ProjectAreaPath: String) | APP | `scalar` | оба |  |
| 407 | `projectAssignedTo` | Project Assigned to | Поль. | Строка | Project Assigned to (KL.PSI.ProjectAssignedTo: String) | APP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 408 | `projectDashboard` | Project Dashboard | Поль. | Текст | Project Dashboard (KL.ProjectDashboard: PlainText) | PRL | `scalar` | оба |  |
| 409 | `projectIterationPath` | Project Iteration Path | Поль. | Строка | Project Iteration Path (KL.PSI.ProjectIterationPath: String) | APP | `scalar` | оба |  |
| 410 | `projectManager` | Project Manager | Поль. | Строка | Project Manager (KL.ProjectManager: Striпg) | PRD, MAJ, PRL | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. В документах «Продукт/программа», «Главная версия», «Выпуск продукта» тип напечатан как «Striпg» с кириллической «п» — опечатка исходного .docx, поле одно. |
| 411 | `projectManager` | Project Manager | Поль. | Строка | Project Manager (KL.ProjectManager: String) | APP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. В документах «Продукт/программа», «Главная версия», «Выпуск продукта» тип напечатан как «Striпg» с кириллической «п» — опечатка исходного .docx, поле одно. |
| 412 | `projectWIType` | Project WI Type | Поль. | Строка | Project WI Type (KL.PSI.ProjectWIType: String) | APP | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 413 | `proposedFix` | Proposed Fix | Поль. | Текст | Proposed Fix (Microsoft.VSTS.CMMI.ProposedFix: HTML) | CHR, DLV | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 414 | `qaExecutiveSummary` | QA Executive Summary | Поль. | Текст | QA Executive Summary (KL.QA_Executive_Summary: PlainText) | PRL | `scalar` | оба |  |
| 415 | `qaraAcceptanceDecisionApprovalState` | QARA Acceptance Decision Approval State | Поль. | Строка | QARA Acceptance Decision Approval State (KL.QARA_Acceptance_Decision_Approval_State: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 416 | `qaraAcceptanceTestPlan` | QARA Acceptance Test Plan | Поль. | Текст | QARA Acceptance Test Plan (KL.QARAAcceptanceTestPlan: PlainText) | PRL | `scalar` | оба |  |
| 417 | `qaraReleaseAcceptanceApprovalState` | QARA Release Acceptance Approval State | Поль. | Строка | QARA Release Acceptance Approval State (KL.QARA_Release_Acceptance_Approval_State: String) | PRL | `enum ⚠` | оба | ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 423): код атрибута — `qaraReleaseAcceptanceApprovalState`; написание `qaraReleaseAcceptance ApprovalState` — с пробелом — описка транскрипции, а код уезжает в «Сферу» именем атрибута. Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 418 | `qualityProfile` | Quality Profile | Поль. | Текст | Quality Profile (KL.QualityProfile: PlainText) | PRL | `scalar` | оба |  |
| 419 | `qualityProfileLink` | Quality Profile Link | Поль. | Строка | Quality Profile Link (KL.QualityProfileLink: String) | MAJ | `scalar` | оба |  |
| 420 | `qualityProfileTemplate` | Quality Profile Template | Поль. | Строка | Quality Profile Template (KL.QualityProfileTemplate: String) | APP | `scalar` | оба |  |
| 421 | `rbDate` | RB Date | Поль. | Дата | RB Date (KL.RBDate: DateTime) | PRL, APP | `scalar` | оба |  |
| 422 | `rdkS` | RDK S | Поль. | Текст | RDK S (KL.RDK_S: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 423 | `reason` | Reason | Поль. | Строка | Reason (System.Reason: String) | все 16 | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 424 | `reasonOfDelay` | Reason of Delay | Поль. | Текст | Reason of Delay (KL.Reason_of_Delay: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 425 | `receiveDate` | Receive Date | Поль. | Дата | Receive Date (KL.RnD.ReceiveDate: DateTime) | PRL, REQ | `scalar` | оба |  |
| 426 | `regressionTestPlan` | Regression Test Plan | Поль. | Текст | Regression Test Plan (KL.RegressionTestPlan: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 427 | `relatedLinkCount` | Related Link Count | Поль. | Число | Related Link Count (System.RelatedLinkCount: Integer) | TSK, CHR, RSK, BUG, USR, FTR | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 428 | `relatedRiskId` | Related Risk Id | Поль. | Строка | Related Risk Id (KL.RelatedRiskId: String) | REQ, CHR, RSK, BUG, ISS, USR, FTR | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 429 | `releaseCompletenessState` | Release Completeness State | Поль. | Строка | Release Completeness State (KL.Release_Completeness_State: String) | PRL, MST | `enum` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 461): `kind` — `enum`, `MST` входит в перечень типов, и для «Вехи» список закрыт четырьмя значениями. ⚠ реестра помечает расхождение списков `MST` и `PRL`, а не неопределённость вида поля. |
| 430 | `releaseCompletenessStateComments` | Release Completeness State Comments | Поль. | Текст | Release Completeness State Comments (KL.Release_Completeness_State_Comments: PlainText) | PRL | `scalar` | оба |  |
| 431 | `releaseContainsKBRRequirements` | Release Contains KBR Requirements | Поль. | Строка | Release Contains KBR Requirements (KL.ReleaseContainsKBRRequirements: String) | PRL | `scalar` | оба |  |
| 432 | `releaseContainsTechInnovation` | Release Contains Tech Innovation | Поль. | Строка | Release Contains Tech Innovation (KL.ReleaseContainsTechInnovation: String) | PRL | `scalar` | оба |  |
| 433 | `releaseEngineer` | Release Engineer | Поль. | Строка | Release Engineer (KL.ReleaseEngineer: String) | MAJ, PRL | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 434 | `releaseIteration` | Release Iteration | Поль. | Строка | Release Iteration (KL.ReleaseIteration: String) | PRL | `scalar` | оба |  |
| 435 | `releaseManager` | Release Manager | Поль. | Строка | Release Manager (KL.ReleaseManager: String) | MAJ, PRL | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 436 | `releaseNotes` | Release Notes | Поль. | Текст | Release Notes (KL.Release_Notes: PlainText) | PRL, MST | `scalar` | оба | ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 463): `MST` входит в перечень типов. |
| 437 | `releaseState` | Release State | Поль. | Строка | Release State (KL.ReleaseState: String) | PRL, MST | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). ИСПРАВЛЕНО по [реестру полей](tfs-workitem-field-registry.md) (строка 460): `MST` входит в перечень типов. |
| 438 | `releaseType` | Release Type | Поль. | Строка | Release Type (KL.RnD.ReleaseType: String) | PRL | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 439 | `remoteLinkCount` | Remote Link Count | Поль. | Число | Remote Link Count (System.RemoteLinkCount: Integer) | все 16 | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 440 | `reproSteps` | Repro Steps | Поль. | Текст | Repro Steps (Microsoft.VSTS.TCM.ReproSteps: HTML) | BUG | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 441 | `reqsApprovedDate` | Reqs Approved Date | Поль. | Дата | Reqs Approved Date (KL.ReqsApprovedDate: DateTime) | CHR | `scalar` | оба |  |
| 442 | `reqSetRequestComment` | ReqSet Request Comment | Поль. | Текст | ReqSet Request Comment (KL.ReqSetRequestComment: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 443 | `reqsState` | Reqs State | Поль. | Строка | Reqs State (KL.ReqsState: String) | CHR | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 444 | `requestedCertificationComment` | Requested Certification Comment | Поль. | Текст | Requested Certification Comment (KL.RequestedCertificationComment: PlainText) | APP | `scalar` | оба |  |
| 445 | `requestedCertifications` | Requested Certifications | Поль. | Текст | Requested (Certifications KL.Requested_Certifications: PlainText) | PRL, APP | `scalar` | оба |  |
| 446 | `requestType` | Request Type | Поль. | Строка | Request Type (KL.RequestType: String) | CHR, USR, FTR | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 447 | `requiredChangesInProduct` | Required Changes in Product | Поль. | Строка | Required Changes in Product (KL.RequiredChangesInProduct: String) | CHR | `scalar` | оба |  |
| 448 | `requiredChangesInProductText` | Required Changes in Product Text | Поль. | Текст | Required Changes in Product Text (KL.RequiredChangesInProductText: PlainText) | CHR | `scalar` | оба |  |
| 449 | `requirements` | 2 – Requirements | Поль. | Число | 2 – Requirements (KL.Products.2_Requirements: Double) | PRL | `scalar` | оба |  |
| 450 | `requirementType` | Requirement Type | Поль. | Строка | Requirement Type (Microsoft.VSTS.CMMI.RequirementType: String) | REQ, CHR | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 451 | `requirementType` | Requirement Type | Поль. | Строка | Request Type (KL.RequestType: String) | USR | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). ⚠ В разных типах задач этому атрибуту сопоставлены РАЗНЫЕ поля TFS — см. соседние строки. |
| 452 | `research` | Research | Поль. | Строка | Research (KL.Research: String) | REQ | `scalar` | оба |  |
| 453 | `resolvedBy` | Resolved by | Поль. | Строка/Текст | Resolved by (Microsoft.VSTS.Common.ResolvedBy: String) | PRD, MAJ, REQ, TSK, CHR, RSK, BUG, APP, USR, EPC, FTR, DLV | `user` | readOnly | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 454 | `resolvedDate` | Resolved Date | Поль. | Дата/Дата-время | Resolved Date (Microsoft.VSTS.Common.ResolvedDate: DateTime) | PRD, MAJ, REQ, TSK, CHR, RSK, BUG, APP, USR, EPC, SUP, FTR, DLV | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. |
| 455 | `resolvedReason` | Resolved Reason | Поль. | Строка | Resolved Reason (Microsoft.VSTS.Common.ResolvedReason: String) | PRD, MAJ, REQ, TSK, CHR, RSK, BUG, APP, USR, EPC, FTR, DLV | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 456 | `responsibleManager` | Responsible Manager | Поль. | Строка | Responsible Manager (KIS.ResponsibleManager: String) | REQ | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 457 | `resultsOfSecurityTestsRuns` | Results of Security Tests Runs | Поль. | Текст | Results of Security Tests Runs (KL.SecurityTestRunResults: PlainText) | PRL | `scalar` | оба |  |
| 458 | `rev` | Rev | Поль. | Число | Rev (System.Rev: Integer) | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 459 | `revisedDate` | Revised Date | Поль. | Дата-время | Revised Date (System.RevisedDate: DateTime) | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 460 | `risk` | Risk | Поль. | Строка | Risk (Microsoft.VSTS.Common.Risk: String) | MAJ, USR, EPC, FTR | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 461 | `riskAnalyst` | Risk Analyst | Поль. | Строка | Risk Analyst (KL.Risk_Analyst: String) | PRL | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 462 | `rndManagement` | RnDManagement | Поль. | Строка | RnDManagement (KL.RnDManagement: String) | APP | `scalar` | оба |  |
| 463 | `roadMapBundle` | RoadMap Bundle | Поль. | Строка | RoadMap Bundle (KL.RoadMapBundle: String) | PRD, APP | `scalar` | оба |  |
| 464 | `roadMapPPtXOrderEng` | RoadMap PPtX Order Eng | Поль. | Число | RoadMap PPtX Order Eng KL.RoadMapPPtXOrderEng: Integer) | PRD, APP | `scalar` | оба |  |
| 465 | `roadMapPPtXOrderRu` | RoadMap PPtX Order Ru | Поль. | Число | RoadMap PPtX Order Ru KL.RoadMapPPtXOrderRu: Integer) | PRD, APP | `scalar` | оба |  |
| 466 | `robotTagLong` | Robot Tag Long | Поль. | Текст | Robot Tag Long (KL.KAVKIS.RobotTag_Long: PlainText) | REQ, CHR | `scalar` | оба |  |
| 467 | `sandMStakeholders` | SandM Stakeholders | Поль. | Текст | SandM Stakeholders (KL.SandMStakeholders: HTML) | MAJ, PRL | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 468 | `scopeApproved` | Scope Approved | Поль. | Строка | Scope Approved (KL.ScopeApproved: String) | REQ, CHR | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 469 | `scopeOfNextStages` | Scope of Next Stages | Поль. | Текст | Scope of Next Stages (KL.Scope_of_Next_Stages: HTML) | CHR | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 470 | `sdlArtefacts` | SDL Artefacts | Поль. | Текст | SDL Artefacts (KL.SDL_Artefacts: PlainText) | PRL | `scalar` | оба |  |
| 471 | `sdlAuditor` | SDL Auditor | Поль. | Строка | SDL Auditor (KL.SDL_Auditor: String) | PRL | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 472 | `sdlAuditStatus` | SDL Audit Status | Поль. | Строка | SDL Audit Status (KL.SDL_Audit_Status: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 473 | `sdlMaturity` | SDL Maturity | Поль. | Число | SDL Maturity (KL.SDL_Maturity: Double) | PRL | `scalar` | оба |  |
| 474 | `sdlScore` | SDL Score | Поль. | Число | SDL Score (KL.SDL_Score: Double) | RSK | `scalar` | оба |  |
| 475 | `sdlStage` | SDL Stage | Поль. | Строка | SDL Stage (KL.SDL_Stage: String) | RSK | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 476 | `securityTestCases` | Security Test Cases | Поль. | Текст | Security Test Cases (KL.SecurityTestCases: PlainText) | PRL | `scalar` | оба |  |
| 477 | `securityTestResults` | Security Test Results | Поль. | Текст | Security Test Results (KL.Security_Test_Results: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 478 | `sendRequestDate` | Send Request Date | Поль. | Дата | Send Request Date (KL.SendRequestDate: DateTime) | APP | `scalar` | оба |  |
| 479 | `services` | Services | Поль. | Текст | Services (KL.Services: HTML) | RSK | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 480 | `severity` | Severity | Поль. | Строка | Severity (Microsoft.VSTS.Common.Severity: String) | RSK, BUG | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 481 | `sharedReqsDeliveryType` | Shared Reqs Delivery Type | Поль. | Строка | Shared Reqs Delivery Type (KL.SharedReqsDeliveryType: String) | APP | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 482 | `sharedReqsDueDate` | Shared Reqs Due Date | Поль. | Дата | Shared Reqs Due Date (KL.SharedReqsDueDate: DateTime) | PRL, APP | `scalar` | оба |  |
| 483 | `sharedReqsStatus` | Shared Reqs Status | Поль. | Строка | Shared Reqs Status (KL.SharedReqsStatus: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 484 | `shortName` | Short Name | Поль. | Строка | Short Name (KL.ShortName: String) | PRD, MAJ, APP | `scalar` | оба |  |
| 485 | `size` | Size | Поль. | Число | Size (Microsoft.VSTS.Scheduling.Size: Double) | CHR, USR | `scalar` | оба |  |
| 486 | `sourceCode` | Source Code | Поль. | Текст | Source Code (KL.Source_Code: PlainText) | PRL | `scalar` | оба |  |
| 487 | `sourceWorkItem` | Source Work Item | Поль. | Число | Source Work Item (KL.SourceWorkItem: Integer) | TSK, CHR, RSK, BUG, USR, FTR | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 488 | `specialSupportSkills` | Special Support Skills | Поль. | Текст | Special Support Skills (KL.SpecialSupportSkills: PlainText) | PRL | `scalar` | оба |  |
| 489 | `srfId` | SRF Id | Поль. | Текст | SRF Id (KL.SRFId: PlainText) | REQ, ISS, DLV | `scalar` | оба |  |
| 490 | `srfIdForToolSet` | SRF Id for ToolSet | Поль. | Текст | SRF Id for ToolSet (KL.SRFId_ToolSet: PlainText) | DLV | `scalar` | оба |  |
| 491 | `srsLink` | SRS Link | Поль. | Текст | SRS Link (KL.SRSLink: PlainText) | PRL, REQ, CHR | `scalar` | оба |  |
| 492 | `srsLinks` | SRS Links | Поль. | Текст | SRS Links (KL.SRSLinks: HTML) | REQ | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 493 | `srsStatus` | SRS Status | Поль. | Строка | SRS Status (KL.SRSStatus: String) | REQ | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 494 | `stabilityTestResults` | Stability Test Results | Поль. | Текст | Stability Test Results (KL.Stability_Test_Results: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 495 | `stackRankTemp` | Stack Rank Temp | Поль. | Число | Stack Rank Temp (KL.StackRank_Temp: Double) | CHR | `scalar` | оба |  |
| 496 | `stage` | Stage | Поль. | Строка | Stage (KL.Stage: String) | REQ, CHR | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 497 | `stageNumber` | Stage Number | Поль. | Число | Stage Number (KL.Stage_Number: Integer) | REQ, CHR | `scalar` | оба |  |
| 498 | `stageTmp` | Stage Tmp | Поль. | Строка | StageTmp (KL.StageTmp: String) | CHR | `scalar` | оба |  |
| 499 | `stakeholders` | Stakeholders | Поль. | Строка | Stakeholders (KL.Stakeholders: String) | FTR | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 500 | `startDate` | Start Date | Поль. | Дата | Start Date (Microsoft.VSTS.Scheduling.StartDate: DateTime) | REQ, TSK, USR | `scalar` | оба |  |
| 501 | `stateChangeDate` | State Change Date | Поль. | Дата-время | State Change Date (Microsoft.VSTS.Common.StateChangeDate: DateTime) | PRD, MAJ, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. |
| 502 | `storyPoints` | Story Points | Поль. | Число | (Microsoft.VSTS.Scheduling.StoryPoints: Double) | TSK, BUG | `scalar` | оба |  |
| 503 | `stressTestResults` | Stress Test Results | Поль. | Текст | Stress Test Results (KL.Stress_Test_Results: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 504 | `subjectMatterExpert1` | Subject Matter Expert 1 | Поль. | Строка | Subject Matter Expert 1 (Microsoft.VSTS.CMMI.SubjectMatterExpert1: String) | REQ | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 505 | `subjectMatterExpert2` | Subject Matter Expert 2 | Поль. | Строка | Subject Matter Expert 2 (Microsoft.VSTS.CMMI.SubjectMatterExpert2: String) | REQ | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 506 | `subjectMatterExpert3` | Subject Matter Expert 3 | Поль. | Строка | Subject Matter Expert 3 (Microsoft.VSTS.CMMI.SubjectMatterExpert3: String) | REQ | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 507 | `subReason` | SubReason | Поль. | Строка | SubReason (KL.SubReason: String) | ISS | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 508 | `subState` | SubState | Поль. | Строка | SubState (KL.SubState: String) | ISS | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 509 | `supportAndMaintenance` | 6 – Support and Maintenance | Поль. | Число | 6 – Support and Maintenance (KL.Products.6_SupportAndMaintenance: Double) | PRL | `scalar` | оба |  |
| 510 | `supportChannelType` | Support Channel Type | Поль. | Строка | Support Channel Type (KL.SupportChannelType: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 511 | `supportDatesApprovalState` | Support Dates Approval State | Поль. | Строка | Support Dates Approval State (KL.Support_Dates_Approval_State: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 512 | `supportedOSVersions` | Supported OS Versions | Поль. | Текст | Supported OS Versions (KL.Supported_OSVersions: PlainText) | PRL, APP | `scalar` | оба |  |
| 513 | `supporter` | Supporter | Поль. | Строка | Supporter (KL.Supporter: String) | ISS | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 514 | `supportWorkingDays` | Support Working Days | Поль. | Число | Support Working Days (KL.SupportWorkingDays: Integer) | BUG | `scalar` | оба |  |
| 515 | `syncerLock` | Syncer Lock | Поль. | Строка | Syncer Lock (KL.BC.SyncerLock: String) | BUG | `scalar` | оба |  |
| 516 | `systemAnalyst` | System Analyst | Поль. | Строка | System Analyst (KIS.SystemAnalyst: String) | PRD, PRL, REQ | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 517 | `systemInfo` | System Info | Поль. | Текст | System Info (Microsoft.VSTS.TCM.SystemInfo: HTML) | BUG | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 518 | `tag` | Tag | Поль. | Строка | Tag (KL.Tag: String) | REQ, DLV | `scalar` | оба |  |
| 519 | `targetBranch` | Target Branch | Поль. | Строка | Target Branch (KL.Target_Branch: String) | CHR, DLV | `scalar` | оба |  |
| 520 | `team` | Team | Поль. | Строка | Team (KL.Team: String) | CHR, FTR | `scalar` | оба |  |
| 521 | `teamCompletedWork` | Team Completed Work | Поль. | Число | Team Completed Work (KL.TeamCompletedWork: Double) | CHR | `scalar` | оба |  |
| 522 | `teamLead` | Team Lead | Поль. | Строка | Team Lead (KL.Team_Lead: String) | CHR | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 523 | `teamProject` | Team Project | Поль. | Строка | Team Project (System.TeamProject: String) | все 16 | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. |
| 524 | `teamRemainingWork` | Team Remaining Work | Поль. | Число | Team Remaining Work (KL.Team_Remaining_Work: Double) | CHR | `scalar` | оба |  |
| 525 | `techInnovation` | Tech Innovation | Поль. | Строка | Tech Innovation (KL.TechInnovation: String) | REQ, CHR | `scalar` | оба |  |
| 526 | `techInnovationDescription` | Tech Innovation Description | Поль. | Текст | Tech Innovation Description (KL.TechInnovationDescription: HTML) | REQ, CHR | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 527 | `techSupportNeed` | Tech Support Need | Поль. | Строка | Tech Support Need (KL.TechSupportNeed: String) | PRL | `scalar` | оба |  |
| 528 | `techSupportType` | Tech Support Type | Поль. | Строка | Tech Support Type (KL.TechSupportType: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 529 | `testCases` | Test Cases | Поль. | Текст | Test Cases (KL.TestCases: PlainText) | PRL | `scalar` | оба |  |
| 530 | `testCoverage` | Test Coverage | Поль. | Строка | Test Coverage (KL.Test_Coverage: String) | PRL | `scalar` | оба |  |
| 531 | `testDuration` | Test Duration | Поль. | Число | Test Duration (KL.TestDuration: Integer) | PRL | `scalar` | оба |  |
| 532 | `testEnvironments` | Test Environments | Поль. | Текст | Test Environments (KL.TestEnvironments: PlainText) | PRL | `scalar` | оба |  |
| 533 | `tester` | Tester | Поль. | Строка | Tester (KL.Tester: String) | PRL, REQ | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 534 | `testing` | 4 – Testing | Поль. | Число | 4 – Testing (KL.Products.4_Testing: Double) | PRL | `scalar` | оба |  |
| 535 | `testingData` | Testing Data | Поль. | Текст | Testing Data (KL.TestingData: PlainText) | PRL | `scalar` | оба |  |
| 536 | `testingUtils` | Testing Utils | Поль. | Текст | Testing Utils (KL.TestingUtils: PlainText) | PRL | `scalar` | оба |  |
| 537 | `testManager` | Test Manager | Поль. | Строка | Test Manager (KL.TestManager: String) | PRD, MAJ, PRL, APP | `user` | оба | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 538 | `testPlans` | Test Plans | Поль. | Текст | Test Plans (KL.Test_Plans: PlainText) | PRL | `scalar` | оба |  |
| 539 | `testPlanToRun` | Test Plan to Run | Поль. | Текст | Test Plan to Run (KL.TestPlantoRun: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 540 | `testRequest` | Test Request | Поль. | Строка | Test Request (KL.TestRequest: String) | REQ | `scalar` | оба |  |
| 541 | `testRequestFor` | Test Request for | Поль. | Текст | Test Request for (KL.TestRequestFor: HTML) | REQ | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 542 | `testRunResults` | Test Run Results | Поль. | Текст | Test Run Results (KL.TestRunResults: PlainText) | PRL | `scalar` | оба |  |
| 543 | `testStrategy` | Test Strategy | Поль. | Текст | Test Strategy (KL.TestStrategy: PlainText) | PRL | `scalar` | оба |  |
| 544 | `tfsIdRA` | TFS Id RA | Поль. | Число | TFS Id RA (KL.TFS_Id_RA: Integer) | RSK | `scalar` | оба | РЕШЕНО (вопрос 12): идентификатор другой сущности переносится значением. kind=link не используется — часть таких полей ведёт во внешние системы (Jira, IPMS), где связь невозможна в принципе. |
| 545 | `tfsIterationPath` | TFS Iteration Path | Поль. | Строка | TFS Iteration Path (KL.TFSIterationPath: String) | PRL | `scalar` | оба |  |
| 546 | `tfsProject` | TFS Project | Поль. | Строка | TFS Project (KL.TFS_Project: String) | PRD | `scalar` | оба |  |
| 547 | `thirdParty` | 3rd Party | Поль. | Текст | 3rd Party (KL.3rd_Party: PlainText) | PRL | `scalar` | оба |  |
| 548 | `threatModel` | Threat Model | Поль. | Текст | Threat Model (KL.ThreatModel: PlainText) | PRL | `scalar` | оба |  |
| 549 | `timeCriticality` | Time Criticality | Поль. | Число | Time Criticality (Microsoft.VSTS.Common.TimeCriticality: Double) | EPC, FTR | `scalar` | оба |  |
| 550 | `totalCompletedWork` | Total Completed Work | Поль. | Число | Total Completed Work (KL.TotalCompletedWork: Double) | USR, FTR | `scalar` | оба |  |
| 551 | `totalRemainingWork` | Total Remaining Work | Поль. | Число | Total Remaining Work (KL.TotalRemainingWork: Double) | USR, FTR | `scalar` | оба |  |
| 552 | `transferDate` | Transfer Date | Поль. | Дата | Transfer Date (KL.RnD.TransferDate: DateTime) | PRL, REQ | `scalar` | оба |  |
| 553 | `trDate` | TR Date | Поль. | Дата | TR Date (KL.TRDate: DateTime) | PRL, DLV | `scalar` | оба |  |
| 554 | `trDateDeviation` | TR Date Deviation | Поль. | Число | TR Date Deviation (KL.TRDateDeviation: Integer) | PRL | `scalar` | оба |  |
| 555 | `trDateIsConfirmedByProductManager` | TR Date Is Confirmed by Product Manager | Поль. | Строка | TR Date Is Confirmed by Product Manager (KL.TRDateIsConfirmedByProductManager: String) | PRL | `scalar` | оба |  |
| 556 | `trDateIsConfirmedByProjectManager` | TR Date Is Confirmed by Project Manager | Поль. | Строка | TR Date Is Confirmed by Project Manager (KL.TRDateIsConfirmedByProjectManager: String) | PRL | `scalar` | оба |  |
| 557 | `trDateState` | TR Date State | Поль. | Строка | TR Date State (KL.TRDateState: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 558 | `triage` | Triage | Поль. | Строка | Triage (Microsoft.VSTS.Common.Triage: String) | REQ, CHR, DLV | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 559 | `typeOfPreliminaryBuild` | Type of Preliminary Build | Поль. | Строка | Type of Preliminary Build (KL.TypeOfPreliminary_Build: String) | PRL | `scalar` | оба |  |
| 560 | `uatDateConfirmation` | UAT Date Confirmation | Поль. | Строка | UAT Date Confirmation (KL.UATDateConfirmation: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 561 | `uatExpectedDate` | UAT Expected Date | Поль. | Дата | UAT Expected Date (KL.UATExpectedDate: DateTime) | REQ, CHR, FTR | `scalar` | оба |  |
| 562 | `uatPlanningDate` | UAT Planning Date | Поль. | Дата | UAT Planning Date (KL.UAT_Planning_Date: DateTime) | PRL | `scalar` | оба |  |
| 563 | `uatReadyDate` | UAT Ready Date | Поль. | Дата | UAT Ready Date (KL.UATReadyDate: DateTime) | REQ, CHR, FTR | `scalar` | оба |  |
| 564 | `uatUpdateSource` | UAT Update Source | Поль. | Дата | UAT Update Source (KL.UATUpdateSource: String) | DLV | `scalar` | оба |  |
| 565 | `undocumentedFeaturesReport` | Undocumented Features Report | Поль. | Текст | Undocumented Features Report (KL.UndocumentedFeaturesReport: PlainText) | PRL | `scalar` | оба |  |
| 566 | `unlinkedForWorkingDays` | Unlinked for (Working Days) | Поль. | Число | Unlinked for (Working Days) (KL.Unlinked_for_Working_Days: Integer) | PRL | `scalar` | оба |  |
| 567 | `upgradeConsistencyTestResults` | Upgrade Consistency Test Results | Поль. | Текст | Upgrade Consistency Test Results (KL.Upgrade_Consistency_Test_Results: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 568 | `urgentReleaseLimitedScope` | Urgent Release Limited Scope | Поль. | Строка | Urgent Release Limited Scope (KL.IsUrgentRelease: String) | PRL | `scalar` | оба |  |
| 569 | `useCreateSubRequest` | Use Create SubRequest | Поль. | Строка | Use Create SubRequest (KL.Use_CreateSubRequest: String) | FTR | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 570 | `usedRnDandITServices` | Used RnD and IT Services | Поль. | Текст | Used RnD and IT Services (KL.Used_RnD_and_IT_Services: PlainText) | APP | `scalar` | оба |  |
| 571 | `usePDK` | Use PDK | Поль. | Строка | Use PDK (KL.UsePDK: String) | PRL | `enum ⚠` | оба | Похоже на picklist / флаг Yes-No в TFS. Требуется сверка с allowedValues схемы TFS: если список закрытый — enum, иначе scalar. Вопрос 13. |
| 572 | `userAcceptanceTest` | User Acceptance Test | Поль. | Строка | User Acceptance Test (Microsoft.VSTS.CMMI.UserAcceptanceTest: String) | REQ | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 573 | `userBase` | User Base | Поль. | Строка | User Base (KL.UserBase: String) | APP | `scalar` | оба |  |
| 574 | `ux` | UX | Поль. | Строка | UX (KL.UX: String) | PRL, REQ | `scalar` | оба |  |
| 575 | `valueArea` | Value Area | Поль. | Строка | Value Area (Microsoft.VSTS.Common.ValueArea: String) | PRD, TSK, CHR, BUG, ISS, APP, USR, EPC, FTR | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 576 | `version` | Version | Поль. | Строка | Version (KL.Version: String) | MAJ | `scalar` | оба |  |
| 577 | `versionNumber` | Version Number | Поль. | Строка | Version Number (KL.VersionNumber: String) | PRL | `scalar` | оба |  |
| 578 | `versionOfTheProductToWhichThePatch` | Version of the Product to Which the Patch | Поль. | Текст | Version of the Product to Which the Patch (KL.VersionOfTheProductToWhichThePatch: HTML) | PRL | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 579 | `vulnDeferredBugsQuery` | Vuln Deferred Bugs Query | Поль. | Текст | Vuln Deferred Bugs Query (KL.VulnDeferredBugsQuery: PlainText) | PRL | `scalar` | оба |  |
| 580 | `vulnerabilityToBeFixed` | Vulnerability to Be Fixed | Поль. | Текст | Vulnerability to Be Fixed (KL.VulnerabilityQuery: PlainText) | PRL | `scalar` | оба |  |
| 581 | `watcherItemsCollection` | Watcher Items Collection | Поль. | Текст | Watcher Items Collection (KL.WatcherItemsCollection: PlainText) | PRL | `scalar` | оба |  |
| 582 | `watermark` | Watermark | Поль. | Число | Watermark (System.Watermark: Integer) | PRD, MAJ, PRL, REQ, TSK, CHR, RSK, BUG, ISS, APP, USR, EPC, SUP, FTR, DLV | `—` | не синхронизируется | РЕШЕНО (вопрос 15): производное или служебное поле TFS — приёмник вычисляет его сам, обратной записи нет. |
| 583 | `wayForControlTheExecutionOfAcceptanceTests` | Way for Control the Execution of Acceptance Tests | Поль. | Текст | Way for Control the Execution of Acceptance Tests (KL.WayControlExecutionAcceptanceTests: HTML) | PRD | `scalar` | оба | HTML-разметка: нужна нормализация в read/write. |
| 584 | `whatIsNotApplicable` | What Is Not Applicable | Поль. | Текст | What Is Not Applicable (KL.What_Is_Not_Applicable: PlainText) | REQ | `scalar` | оба |  |
| 585 | `whatWasNotImplemented` | What Was Not Implemented | Поль. | Текст | What Was Not Implemented (KL.What_Was_Not_Implemented: PlainText) | REQ | `scalar` | оба |  |
| 586 | `workingDays` | Working Days | Поль. | Число | Working Days (KL.WorkingDays: Integer) | BUG | `scalar` | оба |  |
| 587 | `workingDaysPrio` | Working Days Prio | Поль. | Число | Working Days Prio (KL.WorkingDaysPrio: Integer) | BUG | `scalar` | оба |  |
| 588 | `workItemChangedBy` | Work Item Changed by | Поль. | Строка | Changed by (System.ChangedBy: String) | все 16 | `user` | readOnly | РЕШЕНО (вопрос 11): поле хранит пользователя, идёт через $resolveUser. Пока реестр идентичностей пуст, сработает ветка onUnmapped (D26) — задать её политику до включения потока. |
| 589 | `workItemChangedDate` | Work Item Changed Date | Поль. | Дата-время | Changed Date (System.ChangedDate: DateTime) | все 16 | `scalar` | readOnly | Проставляется системой-приёмником: в канон входит, обратно не пишется. |
| 590 | `workItemId` | Work Item Id | Поль. | Строка | Id (System.Id: Integer) | MST | `scalar` | оба | **Не** `readOnly`. Это пользовательский атрибут «Сферы», заведённый чтобы хранить идентификатор рабочего элемента TFS. Ключом сопоставления он **не является**: двойник находится только по строке `entity_pair` (D123), и повторный прогон не задваивает запись потому, что пара есть, а не потому, что идентификатор записан. Пишется он затем, что нужен человеку видимым — по нему рабочий элемент находят в TFS, — и он же будет входом для наполнения пар, если поток направят на «Сферу», где записи уже есть. В TFS не пишется: там это собственный `System.Id`; выражается это записью на стороне «Сферы» и её отсутствием на стороне TFS (D-M5), а не пометкой `readOnly`, которая убрала бы оба канала. |
| 591 | `workItemKind` | Work Item Kind | Поль. | Строка | Work Item Kind (KL.BC.WorkItemKind: String) | BUG | `enum` | оба | Штатный справочник TFS: нужна обратимая enumMap (D44). |
| 592 | `workItemMetaData` | Work Item Meta Data | Поль. | Строка | Work Item MetaData (KL.WorkItemMetaData: String) | REQ, TSK, CHR, RSK, BUG, ISS, USR, FTR | `scalar` | оба |  |

## Принятые решения

Все 15 вопросов закрыты и внесены в таблицу. Два решения опираются на изменения ядра,
которых пока нет, — они собраны в разделе «Зависимости от изменений ядра».

| № | Вопрос | Решение |
| ---: | --- | --- |
| 1 | `area` (Area Path), `actualSprint` (Iteration Path) | `enum` с `enumMap` «путь TFS → id пространства/спринта», таблица обратима (D44) |
| 2 | Иерархия `parent` / `children` | синхронизируется только `parent` (`link`, `cardinality: one`); `children` — зеркало той же связи TFS, не маппится |
| 2a | `targetEntityType` для `parent` | ссылка разрешается без типа-цели — **требует изменения ядра** |
| 2b | `relations` | разделяется на два канонических поля: `relatedTasks` (`rel = System.LinkTypes.Related`) и `testedBy` (`rel = Microsoft.VSTS.Common.TestedBy-Forward`) |
| 3 | `release`, `affectedReleases` | `KL.ProductRelease` → `release` как `scalar`; `affectedReleases` остаётся без источника; `release` → `KL.Products.5_Release` — ошибка документа, исключено |
| 4 | `externalLinks` | `scalar`, список URL, двунаправленно |
| 5 | `checklists` | `scalar`, двунаправленно (только «Выпуск продукта») |
| 6 | `component` | `KL.ComponentIds` → `scalar`; `component` → `KL.IsComponentWf` для «Дефекта» — ошибка документа, исключено |
| 7 | `label` | `enum` — метки являются справочником |
| 8 | `owner` | остаётся `user` и только у «Задачи» (`KL.Owner`); `KL.OwnerGroup` не синхронизируется |
| 9 | `type` (`System.WorkItemType`) | **одна `selection` на все 16 типов задач**, тип переносится значением поля (`enum`) |
| 10 | `worklog`, `workLogRemain` | `worklog` не синхронизируется (число → список не разворачивается); `workLogRemain` — `scalar`, двунаправленно |
| 11 | Поля, хранящие человека | `user` у всех 45 строк, через `$resolveUser` |
| 12 | Поля-идентификаторы других сущностей | все `scalar` |
| 13 | Строковые справочники и флаги `Yes/No` | `enum` там, где список закрыт — **нужна выгрузка `allowedValues` из схемы TFS** |
| 14 | Комментарии и вложения | за рамками этапа: ни один поток этапа их каналов не объявляет. Каналы есть — вложения: ссылки полем `kind: attachmentRef` и байты заданием вложений (строка 6, `links-attachments`); комментарии: секция потока `comments`, а не поле маппинга (строка 12, `comment-transfer`) |
| 15 | Производные и служебные поля | исключены полностью |

### Следствия решения 9 (одна `selection`)

**`state` — составной ключ «тип/статус».** Таблица `enumMap` привязана к выборке
и обязана быть обратимой (D44), а 16 статусных моделей содержат одинаковые строки
(`Active`, `Closed`), которые у разных типов значат разное. Поэтому:

```json
{"canonField": "state", "kind": "enum", "nativeField": "System.State",
 "read":  "$mapEnum(fields.`System.WorkItemType` & '/' & fields.`System.State`)",
 "write": "$substringAfter($mapEnum($), '/')",
 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}
```

Каждый тип задачи ведёт свою часть одного набора соответствий (`Task/Active`,
`Bug/Active`, …), обратимость сохраняется, потому что составные ключи различны.
Это и есть разделяющий признак внутри нативного значения (D137): адрес соответствий
— код канонического поля `state`, и второй таблицы под второй тип завести нельзя. Наполнение таблицы требует
разбора статусных моделей из разделов `.3` каждого документа — они там картинками.

**`dueDate` и `estimation` — чтение ветвится по типу.** `read` получает весь нативный
объект записи, поэтому видит `System.WorkItemType`:

```json
{"canonField": "dueDate", "kind": "scalar",
 "nativeField": "Microsoft.VSTS.Scheduling.FinishDate",
 "read": "( $t := fields.`System.WorkItemType`; $t in ['Task','User Story','Requirement','Product Release'] ? fields.`Microsoft.VSTS.Scheduling.FinishDate` : $t in ['Feature','Epic','Major Version'] ? fields.`Microsoft.VSTS.Scheduling.TargetDate` : $t in ['Issue','Service Desk Request'] ? fields.`Microsoft.VSTS.Scheduling.DueDate` : $t in ['Bug','Change Request'] ? fields.`KL.RnD.ExpectedResolveDate` : $t = 'Delivery Request' ? fields.`KL.DoneDate` : undefined )"}
```

Запись в разные поля требует изменения ядра — см. ниже.

## Зависимости от изменений ядра

Оба решения, не реализуемые на прежнем контракте, закрыты изменениями OpenSpec.
Раздел оставлен как запись о том, что именно каждое из них поменяло.

### A. Ссылка, разрешаемая без типа-цели (решение 2a)

> Оформлено изменением OpenSpec **[`untyped-link-targets`](../openspec/changes/archive/2026-08-25-untyped-link-targets/)**.

`targetEntityType` объявлен строкой и обязателен для `kind: link`
([`mappings-schema.json:50`](../core/src/main/resources/mapping/mappings-schema.json#L50)),
потому что идентичность в `entity_pair` уникальна на поток, **выборку** и сторону.
Родителем работы в TFS может быть элемент другого типа, а id рабочего элемента TFS уникален
сквозь все типы — то есть тип для разрешения ссылки не нужен по данным, он нужен только
контракту.

Что меняется: `targetEntityType` **убирается из контракта маппинга целиком**, а `LinkResolver`
ищет контрагента по `(поток, сторона, внешний id)`. Уникальность идентификаторов принимается
как свойство всякой синхронизируемой системы — отдельного объявления в возможностях коннектора
и проверки при сохранении конфигурации не вводится. Нарушение допущения (один идентификатор
нашёл несколько пар) сообщается инцидентом, а связь не записывается.

Вместе с типом цели он уходит и из **ключа зависимости** отложенной операции — причём с обеих
сторон сразу: ключ строят и разрешение связи, и запись, узнавшая своего двойника, а завершение
ожидания — строковое сравнение этих ключей. Владелец — capability `links-attachments`.

### B. Адрес поля-приёмника при записи (следствие решения 9)

> Закрыто изменением OpenSpec **[`directional-mapping-sections`](../openspec/changes/archive/2026-08-26-directional-mapping-sections/)**.
> Изменение `write-target-addressing`, решавшее ту же задачу узко, им поглощено и удалено.

`dueDate` соответствует шести полям TFS, `estimation` — пяти, и выбор зависит от типа
рабочего элемента. На прежнем контракте цепочка обрывалась в трёх местах: выражение `write`
видело только значение поля, результатом его было значение, а не адрес, и коннектор
маршрутизировал по `canonField` и только по нему.

Что стало вместо этого:

1. **Маппинг стороны объявляется тремя частями** — `canonFields`, `read`, `write`. Одному
   каноническому полю в одной секции соответствует **список записей**, каждая со своим
   `nativeField` и условием применимости `when`; выбор — первое совпадение по порядку,
   безусловная запись допускается одна и обязана быть последней.
2. **Условие вычисляется над представлением своего направления**: на чтении — над нативной
   записью (`System.WorkItemType`), на записи — над канонической, потому что нативной записи
   в этот момент нет и читать её нельзя (D99, D108).
3. **Имя нативного поля едет в `CanonFieldChange`**, и коннектор пишет по нему. `canonField`
   остаётся тем, чем коннектор различает поля между собой, но перестаёт быть адресом.

Так что `dueDate` и `estimation` выражаются конфигурацией целиком:

```json
"canonFields": {"dueDate": {"kind": "scalar"}},
"write": {"dueDate": [
  {"when": "type = 'Дефект'",  "nativeField": "KL.RnD.ExpectedResolveDate"},
  {"when": "type = 'Эпик'",    "nativeField": "TargetDate"},
  {"nativeField": "Microsoft.VSTS.Scheduling.FinishDate"}
]}
```

Передача типа записи коннектору отвергнута: таблица `(WorkItemType, canonField) → имя поля`
внутри коннектора — это логика маппинга конкретного потока, выраженная в коде, и новый тип
рабочего элемента требовал бы редеплоя (F3, MAP-14).

Принятое вместе с этим допущение: **поле, по которому ветвится `when`, стабильно в течение
жизни записи**. Если тип рабочего элемента всё же сменится, значение останется по прежнему
нативному адресу, новый останется пустым, и следующее чтение прочитает это как отсутствие
значения. Для TFS это ограничение реальное — тип рабочего элемента сменить можно, — и его
стоит держать в виду при выборе различающего значения.

## Что нужно получить до написания маппинга

Перечисленное ниже нужно **полному потоку**. Пилот на «Вехе»
([`tfs-sfera-milestone-flow`](../openspec/changes/archive/2026-08-31-tfs-sfera-milestone-flow/proposal.md))
не ждёт ни одного из четырёх пунктов, и это причина, по которой он идёт первым: `allowedValues`
для единственного спорного поля «Вехи» закрыты реестром, её статусная модель внесена в реестр
разделом «Статусная модель и обязательность полей», политика `onUnmapped` объявляется в его
документе, а селектор стороны «Сферы» коннектор принимает начиная с `sfera-tasks-real-api`.

1. **Выгрузка `allowedValues` из схемы TFS** — закрывает 54 строки `enum ⚠` (решение 13).
2. **Статусные модели всех 16 типов** — для наполнения таблицы `state` составными ключами;
   в исходных документах они картинками в разделах `.3`.
3. **Политика `onUnmapped`** для `user`-полей, `label`, `area`, `actualSprint`, `state`.
   Реестр идентичностей пока пуст, поэтому все 45 `user`-полей на каждой записи пойдут
   по этой ветке (D26) — это специфицированное поведение, а не сбой.
4. **Селектор для стороны «Сферы»** — коннектор `sferaTasks` обслуживает единственный ключ
   выборки, `query`: предикат на `sfera-dsl`, компонуемый с его собственными предикатами
   состояния и watermark через `and` (`connectors/sfera-tasks/README.md`). Ключ, которого он
   не знает, отвергается по имени; неизвестное имя поля внутри `query` падает на первом же
   запросе (`400 Unsupported identifier`), а не находит молча ноль записей.

## Расхождения внутри исходных документов

Стоит уточнить у авторов; на `kind` уже не влияют — решения приняты.

| Атрибут | Расхождение |
| --- | --- |
| `requirementType` | «Требование»/«Запрос на изменение» → `Microsoft.VSTS.CMMI.RequirementType`, «Пользовательская история» → `KL.RequestType`. Разные поля TFS под одним кодом атрибута — и `requestType` (отдельный атрибут) сопоставлен тому же `KL.RequestType`. |
| `release` / `affectedReleases` | оба сопоставлены `KL.ProductRelease` в «Запросе на доставку» (закрыто решением 3). |
| `component` | `KL.ComponentIds` (PRL, APP) против `KL.IsComponentWf` (BUG) — поля разной природы (закрыто решением 6). |
| `ccDate` | в «Выпуске продукта» код напечатан кириллической «С»: `KL.CСDate`. |
| `projectManager` | в трёх документах тип напечатан как `Striпg` (кириллическая «п»). |
| `storyPoints` | в «Задаче» человекочитаемое название поля отсутствует, указан только код. |
| `size` | в одном документе не заполнен тип атрибута в «Сфере». |
| `dueDate` | шесть разных полей TFS на 16 типов — обрабатывается ветвлением в `read` (см. выше). |
