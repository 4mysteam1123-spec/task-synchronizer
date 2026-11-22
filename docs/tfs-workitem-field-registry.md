# Реестр полей рабочих элементов TFS (шаблоны `temp_docs/configs/шаблоны`)

Разобран **21 XML-шаблон** рабочих элементов. Файлы `global.xml`, `global_for_sfera.xml`
(глобальные списки) и `links.xml` (типы связей) карточками не являются и в реестр не входят.

Итог: **706 уникальных полей** (1668 объявлений поля в 21 шаблоне).

**Исключённые поля.** Из реестра убраны 15 полей, помеченных `не синхронизируется`
в [docs/tfs-sfera-field-mapping.md](tfs-sfera-field-mapping.md): служебные и производные
атрибуты TFS, которые приёмник вычисляет сам (`System.AreaId`, `System.IterationId`,
`System.NodeName`, `System.Rev`, `System.RevisedDate`, `System.Watermark`), счётчики связей
и вложений (`System.AttachedFileCount`, `System.CommentCount`, `System.ExternalLinkCount`,
`System.HyperLinkCount`, `System.RelatedLinkCount`, `System.RemoteLinkCount`) — все по
решению 15; `System.History` (журнал изменений: у платформы своя история ревизий, D83,
и комментарии — отдельный канал, решение 14); `KL.OwnerGroup` (группа, а не пользователь —
решение 8); `Microsoft.VSTS.Scheduling.CompletedWork` (одно число TFS в список записей
«Сферы» не разворачивается — решение 10).

Два поля, названные в строке `не синхронизируется`, **оставлены**: `System.IterationPath`
не синхронизируется как `closedSprints`, но синхронизируется как `actualSprint`,
а `KL.ProductRelease` — как `release`. Поле остаётся в реестре, если его синхронизирует
хотя бы один атрибут «Сферы».

Ещё три поля вынесены из основной таблицы в раздел
[«Поля только на чтение (readOnly)»](#поля-только-на-чтение-readonly): в маппинге они
помечены `readOnly`, то есть входят в канон, но обратно не пишутся.

## Соответствие шаблонов типам задач

Коды взяты из таблицы **Типы задач** в [docs/tfs-sfera-field-mapping.md](tfs-sfera-field-mapping.md).
Один и тот же тип рабочего элемента описан несколькими шаблонами разных TFS-проектов,
и **строка здесь — шаблон, а не тип**: у типа с несколькими шаблонами код каждой строки
получает префикс от имени шаблона (`kav_task.xml` → `KAV_TSK`, `mono_task.xml` → `MONO_TSK`),
`TFS Work Item Type` у всех строк такого типа один и тот же, а «Тип Sfera» — имя шаблона
в camelCase. Наборы полей шаблонов одного типа в объединение больше не сводятся: колонка
«Типы задач» основной таблицы реестра называет шаблон, в котором поле объявлено.
Итого **21 код на 21 шаблон** — против прежних 16 кодов.

«Полей в реестре» — сколько полей шаблона попало в основную таблицу реестра:
исключённые поля и три поля доски (readOnly) не считаются.

| Код | Тип задачи | TFS Work Item Type | Тип Sfera | Шаблон | Полей в реестре |
| --- | --- | --- | --- | --- | ---: |
| `PRD` | Продукт/программа | `Product or Program` | `productOrProgram` | `pr_or_prog.xml` | 50 |
| `MAJ` | Главная версия | `Major Version` | `majorVersion` | `mj.xml` | 48 |
| `PRL` | Выпуск продукта | `Product Release` | `productRelease` | `pr.xml` | 228 |
| `REQ` | Требование | `Requirement` | `requirement` | `kav_brq.xml` | 157 |
| `KAV_TSK` | Задача | `Task` | `kavTask` | `kav_task.xml` | 58 |
| `MONO_TSK` | Задача | `Task` | `monoTask` | `mono_task.xml` | 47 |
| `CHR` | Запрос на изменение | `Change Request` | `changeRequest` | `kav_request.xml` | 75 |
| `KAV_BUG` | Дефект | `Bug` | `kavBug` | `kav_bug.xml` | 124 |
| `MONO_BUG` | Дефект | `Bug` | `monoBug` | `mono_bug.xml` | 80 |
| `ALM_ISS` | Проблема | `Issue` | `almSupportIssue` | `alm-support_issue.xml` | 54 |
| `KAV_ISS` | Проблема | `Issue` | `kavIssue` | `kav_issue.xml` | 93 |
| `MONO_ISS` | Проблема | `Issue` | `monoIssue` | `mono_issue.xml` | 47 |
| `MST` | Веха | `Milestone` | `milestone` | `mil.xml` | 35 |
| `APP` | Приложение | `Application` | `application` | `appl.xml` | 100 |
| `USR` | Пользовательская история | `User Story` | `userStory` | `mono_us.xml` | 58 |
| `EPC` | Эпик | `Epic` | `epic` | `mono_epic.xml` | 38 |
| `SUP` | Запрос в службу техподдержки | `Service Desk Request` | `serviceDeskRequest` | `mono_sdr.xml` | 39 |
| `KAV_FTR` | Функция | `Feature` | `kavFeature` | `kav_feature.xml` | 34 |
| `MONO_FTR` | Функция | `Feature` | `monoFeature` | `mono_feature.xml` | 67 |
| `CRT` * | Сертификат совместимости | `Certificate of Compatibility` | `certificateOfCompatibility` | `cert.xml` | 41 |
| `SRV` * | Сервис | `Service` | `service` | `serv.xml` | 195 |

\* `CRT` и `SRV` — новые коды, введённые этим реестром: этих двух типов в таблице «Типы задач» нет.

Двум типам из таблицы «Типы задач» шаблон в этом каталоге **не соответствует**:
`RSK` (Risk) и `DLV` (Delivery Request) — их поля в реестр не попали.

## Как определён `kind`

Значения — из контракта маппинга: `scalar`, `enum`, `user`, `link`, `attachmentRef`,
`crossFlowLookup`; дополнительно `enum+` (справочник, перечень которого лежит вне карточки
и поставляется отдельной таблицей) и `enum ⚠` (kind зафиксирован по названию поля, список
значений в шаблоне отсутствует — требуется сверка с `allowedValues` схемы TFS).
Значения `—` в реестре больше нет: поле, которое не маппится, из реестра исключено —
см. «Исключённые поля» в шапке. Правила применены в этом порядке, первое совпадение выигрывает:

1. **исключение** — поле, помеченное `не синхронизируется` в
   [docs/tfs-sfera-field-mapping.md](tfs-sfera-field-mapping.md), в реестр не входит вовсе.
   Три поля доски (`System.BoardColumn`/`BoardColumnDone`/`BoardLane`) — `readOnly`,
   а не исключение, и вынесены в отдельный раздел в конце.
2. **`link`** — `System.Parent`. Прочие поля со ссылкой на рабочий элемент по id
   (`KL.BC.ParentWorkItemId`, `KL.ProductWorkItemId`, `KL.SourceWorkItem`, `KL.SyncedWorkItem`,
   `KL.RelatedRiskId`, `KL.CompBugLink`, `KL.ParentBugChain`) указывают вне области
   синхронизации и отнесены к `scalar`.
3. **`user`** — поле хранит **одного** человека. Группа, оргединица или список людей
   (`KL.Team`, `KL.Stakeholders`, `KL.AffectedUsers`, `KL.Customer`, …) — `scalar`,
   потому что `$resolveUser` разрешает одного пользователя по логину/email.
4. **`enum`** — поле объявляет `ALLOWEDVALUES` или `GLOBALLIST` хотя бы в одной карточке;
   плюс `System.State`, `System.Reason`, `System.WorkItemType`, `System.Tags`, `System.AreaPath`,
   `System.IterationPath`; плюс строковые флаги Yes/No — True/False без списка значений.
5. **`enum+`** — справочник, перечень значений которого карточка не объявляет и вывести
   из неё нельзя: `System.AreaPath`, `System.IterationPath` (деревья путей — 933 области
   и 1241 итерация на четыре командных проекта) и `System.Tags` (закреплённого списка нет
   вовсе). Отличие от `enum` — не в том, как поле переносится, а в том, что таблицу
   соответствий для него составляют с нуля и поставляют отдельно; `System.State`,
   `System.Reason` и `System.WorkItemType` сюда **не** входят: их левая половина
   извлекается из карточки машинно.
6. **`enum ⚠`** — String без списка значений, но по названию статус/причина/категория/тип.
7. **`scalar`** — всё остальное, включая `Boolean`, `DateTime`, `Double`, `HTML`, `PlainText`,
   строки с путём Area/Iteration (это настроечные параметры процессов TFS, а не пространство
   и спринт самой задачи) и теговые поля кроме `System.Tags`.

## Сводка

| `kind` | полей |
| --- | ---: |
| `scalar` | 425 |
| `enum` | 219 |
| `enum+` | 3 |
| `enum ⚠` | 11 |
| `user` | 47 |
| `link` | 1 |
| **всего** | **706** |

| Справочник | полей |
| --- | ---: |
| `Да` | 206 |
| `Нет` | 500 |
| **всего** | **706** |

| Системное в Sfera | полей |
| --- | ---: |
| `Да` | 25 |
| `Нет` | 681 |
| **всего** | **706** |

| Тип TFS | полей |
| --- | ---: |
| `String` | 388 |
| `DateTime` | 99 |
| `PlainText` | 76 |
| `HTML` | 64 |
| `Integer` | 40 |
| `Double` | 32 |
| `Boolean` | 5 |
| `TreePath` | 2 |

Три поля `readOnly` в этих сводках не учтены — см. раздел в конце.

## Расхождения между карточками

**Конфликтов типов данных нет.** Ни одно поле (`refname`) не объявлено с разным `type`
в разных карточках, и ни одно отображаемое имя не закреплено за разными `refname`.
Проверено по всем 1668 объявлениям.

Зато **26 полей различаются составом списка значений** (`ALLOWEDVALUES` / `GLOBALLIST`)
между карточками. Для `kind: enum` это существеннее типа: обратимость `enumMap` (D44)
строится на составе значений, и одна таблица на все типы задач для этих полей не годится.
В основной таблице такие поля помечены **⚠** в колонке «Расхождение» с расшифровкой в комментарии.

| Поле TFS | Название | `kind` | Типы задач | Варианты списка значений |
| --- | --- | --- | --- | --- |
| `KL.BC.ChildProject` | Child Project | `enum` | `KAV_BUG`, `MONO_BUG` | kav_bug — 35 знач.; mono_bug — 26 знач. |
| `KL.BRQ_WorkItemType` | BRQ Work Item Type | `enum` | `APP`, `SRV` | appl — «Feature», «Requirement», «User Story»; serv — «Change Request», «Feature», «Requirement», «Risk», «Task», «User Story» |
| `KL.ContractTemplate` | Contract Template | `enum` | `KAV_BUG`, `KAV_ISS`, `MONO_ISS` | kav_bug — без списка; kav_issue, mono_issue — «MSA Business», «MSA Enterprise», «MSA Start», «Standard» |
| `KL.Incident` | Incident | `enum` | `REQ`, `KAV_BUG`, `KAV_ISS` | kav_brq — «No», «Potenial», «Yes»; kav_bug, kav_issue — «No», «Potential», «Yes» |
| `KL.IncidentCategory` | Incident Category | `enum` | `ALM_ISS`, `KAV_ISS`, `MONO_ISS` | alm-support_issue — 44 знач.; kav_issue, mono_issue — 9 знач. |
| `KL.IsComponentWf` | IsComponentWf | `enum` | `KAV_BUG`, `MONO_BUG`, `KAV_ISS` | kav_bug, mono_bug — без списка; kav_issue — «No», «Yes» |
| `KL.IssueType` | Issue Type | `enum` | `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `SUP` | alm-support_issue — «Bug», «Incident», «RFC», «SR», «Service Request»; kav_issue, mono_issue — без списка + GLOBALLIST Issue Type; mono_sdr — «Issue», «KB», «Question» |
| `KL.KL_Resolution` | KL_Resolution | `enum` | `KAV_ISS`, `MONO_ISS` | kav_issue — 7 знач.; mono_issue — 10 знач. |
| `KL.Mockups` | Mockups | `enum` | `PRL`, `REQ` | kav_brq — 8 знач.; pr — «No», «Yes» |
| `KL.PDK` | PDK | `enum` | `PRL`, `REQ`, `KAV_BUG`, `MONO_BUG` | kav_brq, pr — «No», «Yes»; kav_bug — «(None)», «PDK: AF» + GLOBALLIST PDK; mono_bug — 27 знач. + GLOBALLIST PDK |
| `KL.PMOLine` | PMO Line | `enum` | `PRD`, `APP` | appl — 7 знач.; pr_or_prog — без списка |
| `KL.Product` | Product | `enum` | `PRL`, `MONO_TSK`, `CHR`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `USR`, `EPC`, `SUP`, `MONO_FTR` | alm-support_issue, pr — без списка; kav_issue — 28 знач.; kav_request — без списка + GLOBALLIST InitialCustomer_for_PDK/Products; mono_bug, mono_epic, mono_feature, mono_task, mono_us — без списка + GLOBALLIST Products; mono_sdr — без списка + GLOBALLIST Initial Customer |
| `KL.ProductLine` | Product Line | `enum` | `MONO_TSK`, `MONO_BUG`, `MONO_ISS`, `APP`, `USR`, `EPC`, `SUP`, `MONO_FTR` | appl — «b2b», «b2c»; mono_bug, mono_epic, mono_feature, mono_issue, mono_sdr, mono_task, mono_us — без списка |
| `KL.ProductType` | Product Type | `enum` | `PRD`, `PRL` | pr — 9 знач.; pr_or_prog — «Product», «Program» |
| `KL.RND.LocalizationLanguage` | Localization language | `enum` | `KAV_BUG`, `ALM_ISS` | alm-support_issue — без списка; kav_bug — 7 знач. + GLOBALLIST Localization Languages |
| `KL.ReleaseState` | Release State | `enum` | `PRL`, `MST` | mil — «Approval in progress», «Cancelled», «Project Planned», «Tech Release Signed off»; pr — 14 знач. |
| `KL.Release_Completeness_State` | Release Completeness State | `enum` | `PRL`, `MST` | mil — «Approved», «Not Started», «Returned for improvement», «Waiting for approval»; pr — «Approved», «Approved with comments», «Not Started», «Returned for improvement», «Waiting for approval» |
| `KL.SharedReqsStatus` | Shared Reqs Status | `enum` | `PRL`, `SRV` | pr — «Approved», «Initial», «Not required», «Provided», «Send Request»; serv — «Approved», «Initial», «Not required», «Provided», «Requested», «Send Request» |
| `KL.Stage` | Stage | `enum` | `REQ`, `CHR` | kav_brq — 18 знач.; kav_request — 12 знач. |
| `KL.SubState` | SubState | `enum` | `KAV_ISS`, `MONO_ISS` | kav_issue — «Analysis», «Blocked», «Development», «Done»; mono_issue — «Analysis», «Development», «Done» |
| `Microsoft.VSTS.CMMI.HowFound` | How Found | `enum` | `KAV_BUG`, `MONO_BUG` | kav_bug — без списка + GLOBALLIST How Found/How Found_KIS; mono_bug — без списка |
| `Microsoft.VSTS.Common.Discipline` | Discipline | `enum` | `KAV_TSK`, `MONO_TSK`, `MONO_BUG`, `KAV_ISS`, `USR`, `SUP`, `CRT` | cert, kav_issue, mono_bug, mono_sdr, mono_task, mono_us — «Analysis», «Development», «Test», «User Education», «User Experience»; kav_task — без списка |
| `Microsoft.VSTS.Common.ResolvedReason` | Resolved Reason | `enum` | `PRD`, `MAJ`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `APP`, `USR`, `EPC`, `KAV_FTR`, `MONO_FTR`, `CRT` | alm-support_issue, appl, cert, kav_brq, kav_feature, kav_issue, kav_request, kav_task, mj, mono_epic, mono_feature, mono_task, mono_us, pr_or_prog — без списка; kav_bug — «As Designed», «Cannot Reproduce», «Deferred», «Duplicate», «Fixed», «Obsolete»; mono_bug — 8 знач. |
| `Microsoft.VSTS.Common.Severity` | Severity | `enum` | `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS` | alm-support_issue — без списка; kav_bug, kav_issue, mono_bug — «1 - Critical», «2 - High», «3 - Medium», «4 - Low» |
| `Microsoft.VSTS.Common.Triage` | Triage | `enum` | `REQ`, `KAV_TSK`, `CHR`, `KAV_BUG`, `KAV_ISS`, `KAV_FTR` | kav_brq, kav_bug, kav_feature, kav_request, kav_task — «Info Received», «More Info», «Pending», «Triaged»; kav_issue — «Info Received», «More Info», «More Info from Customer», «Pending», «Triaged» |
| `Microsoft.VSTS.Common.ValueArea` | Value Area | `enum` | `PRD`, `MONO_TSK`, `MONO_BUG`, `MONO_ISS`, `APP`, `USR`, `EPC`, `MONO_FTR`, `SRV` | appl, pr_or_prog, serv — «Architectural», «Business»; mono_bug, mono_epic, mono_feature, mono_issue, mono_task, mono_us — без списка |

## Сверка с карточками

Состав реестра по семи карточкам командного проекта `Products` — `pr_or_prog.xml`, `mj.xml`,
`pr.xml`, `appl.xml`, `mil.xml`, `cert.xml`, `serv.xml` — **сверен с самими карточками**
(2026-09-07, изменение `tfs-sfera-products-flow`, задача 2.2). Сверялся блок `FIELDS`
карточки, а не блоки `FIELDS` состояний рабочего процесса: последние объявляют правила
`READONLY`/`REQUIRED` этого состояния и ссылаются на поля без типа, так что сложение их
вместе сравнивало бы правило с объявлением.

Расхождений нет ни одного: у всех семи карточек совпали и перечень `refname`, и объявленный
тип поля, и в обе стороны — ни одного поля, объявленного карточкой и пропущенного реестром,
ни одного числящегося в реестре и карточкой не объявленного.

| Код | Карточка | Полей в карточке (без исключённых) | Строк в реестре |
| --- | --- | ---: | ---: |
| `PRD` | `pr_or_prog.xml` | 53 | 53 |
| `MAJ` | `mj.xml` | 51 | 51 |
| `PRL` | `pr.xml` | 231 | 231 |
| `APP` | `appl.xml` | 103 | 103 |
| `MST` | `mil.xml` | 38 | 38 |
| `CRT` | `cert.xml` | 44 | 44 |
| `SRV` | `serv.xml` | 198 | 198 |

Тем же способом сверен состав по семи карточкам командного проекта `Monorepo` —
`mono_us.xml`, `mono_epic.xml`, `mono_feature.xml`, `mono_sdr.xml`, `mono_task.xml`,
`mono_bug.xml`, `mono_issue.xml` — (2026-09-08, изменение `tfs-sfera-monorepo-flow`,
задача 1.3). Расхождений тоже нет ни одного, ни по перечню `refname`, ни по объявленному
типу поля, ни в одну из сторон.

| Код | Карточка | Полей в карточке (без исключённых) | Строк в реестре |
| --- | --- | ---: | ---: |
| `USR` | `mono_us.xml` | 61 | 61 |
| `EPC` | `mono_epic.xml` | 41 | 41 |
| `MONO_FTR` | `mono_feature.xml` | 70 | 70 |
| `SUP` | `mono_sdr.xml` | 42 | 42 |
| `MONO_TSK` | `mono_task.xml` | 50 | 50 |
| `MONO_BUG` | `mono_bug.xml` | 83 | 83 |
| `MONO_ISS` | `mono_issue.xml` | 50 | 50 |

Состав реестра по шести карточкам командного проекта `KAVKIS` — `kav_brq.xml`,
`kav_request.xml`, `kav_task.xml`, `kav_bug.xml`, `kav_issue.xml`, `kav_feature.xml` —
сверен тем же способом (2026-09-08, изменение `tfs-sfera-kavkis-flow`, задача 1.1).
Расхождений тоже нет ни одного.

| Код | Карточка | Полей в карточке (без исключённых) | Строк в реестре |
| --- | --- | ---: | ---: |
| `REQ` | `kav_brq.xml` | 160 | 160 |
| `CHR` | `kav_request.xml` | 78 | 78 |
| `KAV_TSK` | `kav_task.xml` | 61 | 61 |
| `KAV_BUG` | `kav_bug.xml` | 127 | 127 |
| `KAV_ISS` | `kav_issue.xml` | 96 | 96 |
| `KAV_FTR` | `kav_feature.xml` | 37 | 37 |

Тем же способом сверен состав по единственной карточке командного проекта `ALM-Support` —
`alm-support_issue.xml` — (2026-09-09, изменение `tfs-sfera-alm-flow`, задачи 1.2 и 1.3).
Расхождений нет ни одного. Карточка объявляет 72 поля; 15 из них реестр исключает из себя
(см. «Исключённые поля» в шапке), и оставшиеся 57 — это ровно 54 строки основной таблицы
плюс три поля доски.

| Код | Карточка | Полей в карточке (без исключённых) | Строк в реестре |
| --- | --- | ---: | ---: |
| `ALM_ISS` | `alm-support_issue.xml` | 57 | 57 |

«Полей в карточке» во всех четырёх таблицах считается вместе с тремя полями доски, которые
лежат в реестре отдельной таблицей (см. [«Поля только на чтение»](#поля-только-на-чтение-readonly)),
поэтому эти числа на три больше, чем «Полей в реестре» в таблице соответствия шаблонов:
там поля доски (`readOnly`) не считаются, здесь считаются — они объявлены каждой карточкой
и переносятся потоком, как и всякое другое поле. `REQ` — это 157 строк основной таблицы
плюс три.

Сверка проведена разово и тестом не закреплена: каталог карточек в репозиторий не входит
(`temp_docs/` в `.gitignore`), а тест, читающий то, чего в дереве нет, зелен на пустом месте.
Что закреплено тестом — сходимость **документа потока** с этим реестром
(`ProductsFieldCoverageTest`, `MonorepoFieldCoverageTest`, `KavkisFieldCoverageTest`,
`AlmFieldCoverageTest` — один разбор реестра на все четыре потока, TSP-2, TSMR-2, TSK-2,
TSA-2).

## Статусная модель и обязательность полей

**Карточка описывает тип, а не установку.** Секция `WORKFLOW` карточки задаёт рабочий
процесс так, как он объявлен в выгруженном описании типа; действующие рабочие процессы
целевой коллекции **нам неизвестны**, а локализация значений TFS неровная — тип рабочего
элемента приходит по-русски, состояние то по-русски, то по-английски. Поэтому статусные
модели семи типов `Products` в конфигурацию потока не переносятся: поток проверяет
**механизм** перевода статуса — составной ключ «Тип/Статус», обратимость (D44) и политику
на неотображённом значении, — а сами соответствия наполняются в справочнике пары (D136)
по наблюдённым написаниям.

Раздел ниже заполняется **по типам, по мере надобности**: отсутствие типа здесь означает,
что его статусная модель ещё не разобрана, а **не** что у него нет обязательных полей.
Разобраны пятнадцать типов: `MST` («Веха»), на фактах которого стоял пилот
[`tfs-sfera-milestone-flow`](../openspec/changes/archive/2026-08-31-tfs-sfera-milestone-flow/design.md),
семь типов командного проекта `Monorepo` (изменение `tfs-sfera-monorepo-flow`), у которых
статусные модели различаются между собой и потому разобраны поимённо, шесть типов проекта
`KAVKIS` (изменение `tfs-sfera-kavkis-flow`) и единственный тип проекта `ALM-Support`
(изменение `tfs-sfera-alm-flow`). Цитировать такие факты мимо реестра — из исходных
выгрузок — нельзя.

### `MST` — «Веха» (`Milestone`)

**Статусы — три:** `New`, `Active`, `Closed`.

**Переход объявлен один:** создание (`"" → New`), и его единственная причина — `New`.
Значит, `System.Reason` у этого типа принимает ровно одно значение, а перевод статуса **в**
TFS невозможен: переходов, которыми его можно было бы выполнить, не объявлено. ⚠ Это либо
действительное устройство процесса, либо неполнота выгрузки, из которой собран реестр, —
подлежит проверке против живой коллекции.

**Создание проставляет значения по умолчанию:** `KL.Release_Completeness_State` →
`Not Started`, `KL.ReleaseState` → `Project Planned`, `KL.DateState` → `Planned`;
`System.AssignedTo`, `KL.JiraID`, `KL.DateDeviation` и `KL.TestCompletionDate` очищаются.

**Обязательные поля:**

| поле | когда обязательно |
| --- | --- |
| `KL.MilestonesType` | всегда |
| `KL.MilestonesDate` | всегда |
| `KL.Release_Completeness_State` | всегда |
| `KL.BuildsNumber` | когда `KL.FolderWithBuilds` не пуст |
| `KL.TestCompletionDate` | когда `KL.MilestonesType` — `IRO Start`, `Forum Testing Start` или `BETA Testing Start` |
| `KL.Target` | когда `KL.MilestonesType` — `Publication` |

**Поля, доступные только на чтение по условию:** `KL.DateState` и `KL.DateDeviation`
доступны для записи только при `KL.MilestonesType` из `BETA Release`, `Technical Preview`,
`Demo`; во всех прочих случаях — только на чтение.

**`KL.MilestonesType` — двадцать значений**, объединение двух списков, различающихся по
области (`System.AreaId = 75853` против всех остальных): `BETA Release`,
`BETA Testing Start`, `Build #1 ready for check`, `Build #2 ready for check`,
`Build #3 ready for check`, `Build #4 ready for check`, `Commercial Release`, `Demo`,
`End of Development`, `Final Build ready for check`, `Forum Testing Start`, `IRO Start`,
`Project Start`, `Publication`, `Scope Sign-Off`, `Strategic Planning Complete`,
`Technical Preview`, `URS install` — восемнадцать общих, плюс `Internal pentest` и
`Preparing for the internal pentest` только в области `75853`.

**`KL.Release_Completeness_State` — четыре значения** для этого типа: `Approved`,
`Not Started`, `Returned for improvement`, `Waiting for approval`. Пометка ⚠ в основной
таблице означает расхождение состава **с типом `PRL`**, а не неопределённость вида поля:
для «Вехи» список закрыт и перечислен здесь.

**`KL.ReleaseState` — четыре значения**: `Approval in progress`, `Cancelled`,
`Project Planned`, `Tech Release Signed off`. Пометка ⚠ — того же свойства.

**`System.Tags` закреплённого списка значений не имеет** — это `PlainText` без
`ALLOWEDVALUES`. Вид `enum` присвоен ему правилом 4 «Как определён `kind`», то есть
решением маппинга, а не объявлением типа: перевод метки опирается на таблицу
соответствий, которую ведёт поток, а не на справочник TFS.

### Семь типов `Monorepo` — три статусные модели

Разобраны карточки `mono_us.xml`, `mono_epic.xml`, `mono_feature.xml`, `mono_sdr.xml`,
`mono_task.xml`, `mono_bug.xml`, `mono_issue.xml` (2026-09-08, изменение
`tfs-sfera-monorepo-flow`, задача 1.1). Семь типов одного командного проекта дают **три**
разные статусные модели, а не одну:

| Модель | Статусы | Типы |
| --- | --- | --- |
| пятизначная | `New`, `Active`, `Resolved`, `Closed`, `Removed` | `USR`, `EPC`, `MONO_FTR` |
| четырёхзначная | `Proposed`, `Active`, `Resolved`, `Closed` | `SUP`, `MONO_TSK`, `MONO_BUG` |
| двузначная | `Active`, `Closed` | `MONO_ISS` |

`Active` и `Closed` объявляют все семь типов, но перечни, из которых эти строки взяты,
разные — поэтому таблица статусов, объединяющая типы по совпадению строк, необратима (D44)
именно там, где обратный перевод и нужен. Ключ остаётся составным «Тип/Статус» у всех семи,
включая те три пары типов, чьи модели совпадают между собой.

**`Removed` объявляют три типа из семи** — `USR`, `EPC` и `MONO_FTR`. Правило пропуска,
написанное на голый статус без перечня типов, на остальных четырёх не сработает никогда,
и непокрытие ничем не обнаружится: подавления не произошло, запись создалась, отказа не было.

Начальный статус создания — свой у каждой модели: `New` у пятизначной, `Proposed`
у `SUP`, `MONO_TSK` и `MONO_BUG`, `Active` у `MONO_ISS`.

Как и у `Products`, в конфигурацию потока эти модели **не переносятся**: действующий рабочий
процесс целевой коллекции нам неизвестен, а локализация значений неровная. Разобранное здесь
— левые половины будущих записей справочника пары (D136) и ничего сверх; правая половина
каждой записи есть код установки «Сферы», которая не выбрана.

**Списки значений, общие для нескольких типов проекта:** `Microsoft.VSTS.Common.Priority` —
`1`, `2`, `3`, `4` (умолчание `2` у всех семи); `Microsoft.VSTS.Common.Risk` — `1 - High`,
`2 - Medium`, `3 - Low` (`USR`, `EPC`, `MONO_FTR`); `Microsoft.VSTS.Common.Discipline` —
`Analysis`, `Development`, `Test`, `User Education`, `User Experience` (`USR`, `SUP`,
`MONO_TSK`, `MONO_BUG`).

**Семь полей — даты и авторы смены статуса** (`StateChangeDate`, `ActivatedDate`/`ActivatedBy`,
`ResolvedDate`/`ResolvedBy`, `ClosedDate`/`ClosedBy`) — во всех семи карточках доступны
на запись только в такте смены `System.State` и в остальное время только на чтение. В реестре
они и так помечены как поля, которые приёмник заполняет сам.

#### `USR` — «Пользовательская история» (`User Story`)

**Статусы — пять:** `New`, `Active`, `Resolved`, `Closed`, `Removed`. Создание — `"" → New`
с причиной `New`.

**Причины — четырнадцать:** `Abandoned`, `Acceptance tests fail`, `Acceptance tests pass`,
`Closed in error`, `Code complete and unit tests pass`, `Implementation halted`,
`Implementation started`, `Moved to the backlog`, `New`, `Out of scope`,
`Reconsidering the User Story`, `Reintroduced in Scope`, `Rejected`,
`Removed from the backlog`.

**Обязательное поле одно:** `System.Title`.

**Создание проставляет умолчания:** `Microsoft.VSTS.Common.Priority` → `2`,
`KL.RequestType` → `Business request`, `KL.Infosecurity_acceptance` → `None`;
`KL.TotalRemainingWork`, `KL.TotalCompletedWork` и `KL.RelatedRiskId` очищаются.

**Перечни значений карточки:** `Microsoft.VSTS.CMMI.RequirementType` — `Business Objective`,
`Feature`, `Functional`, `Interface`, `Operational`, `Quality of Service`, `Safety`,
`Scenario`, `Security`; `KL.Infosecurity_acceptance` — единственное значение `None`;
`KL.RequestType` — глобальный список `Request Type`, перечня которого карточка не несёт.

#### `EPC` — «Эпик» (`Epic`)

**Статусы — пять:** `New`, `Active`, `Resolved`, `Closed`, `Removed`. Создание — `"" → New`.

**Причины — четырнадцать**, те же, что у `USR`, с двумя своими: `Features complete`
вместо `Code complete and unit tests pass` и `Reconsidering the Epic` вместо
`Reconsidering the User Story`.

**Обязательные поля:** `System.Title`, `Microsoft.VSTS.Common.Priority`.

**Создание проставляет умолчания:** `Microsoft.VSTS.Common.Priority` → `2`,
`KL.Product` → `Monorepo`.

**Перечни значений карточки:** `KL.Product` — глобальный список `Products`;
`Microsoft.VSTS.Common.BusinessValue` в статусе `Closed` доступно только на чтение.

#### `MONO_FTR` — «Функция» (`Feature`)

**Статусы — пять:** `New`, `Active`, `Resolved`, `Closed`, `Removed`. Создание — `"" → New`.

**Причины — четырнадцать**, те же, что у `USR`, со своими `Stories complete`
и `Reconsidering the Feature`.

**Обязательные поля:** `System.Title`, `Microsoft.VSTS.Common.Priority`, `KL.Originator`.
`KL.DoR` доступно только на чтение всегда.

**Создание проставляет умолчания:** `Microsoft.VSTS.Common.Priority` → `2`,
`KL.RequestType` → `Business request`, `KL.Infosecurity_acceptance` → `None`,
`KL.Product` → `Monorepo`, `System.Description` → заготовка разметки `HTML`;
`Microsoft.VSTS.Common.ValueArea`, `KL.RelatedRiskId`, `KL.TotalCompletedWork`
и `KL.TotalRemainingWork` очищаются.

#### `SUP` — «Запрос в службу техподдержки» (`Service Desk Request`)

**Статусы — четыре:** `Proposed`, `Active`, `Resolved`, `Closed`. Создание — `"" → Proposed`.
Снятого статуса у типа нет.

**Причины — восемь:** `Active request`, `Inactive`, `Obsolete request`, `Proposed`,
`Reactivated`, `Reopened`, `Service Desk Request Closed`, `Service Desk Request Resolved`.

**Обязательное поле одно:** `System.Title`; при создании обязателен ещё
`Microsoft.VSTS.Common.ActivatedBy`, который карточка заполняет текущим пользователем.

**Перечень значений карточки:** `KL.IssueType` — `Issue`, `KB`, `Question`. Это тот же
`refname`, что у `MONO_ISS` и `ALM_ISS`, и составы списков у них **разные** — расхождение
уже отмечено в разделе «Расхождения между карточками».

#### `MONO_TSK` — «Задача» (`Task`)

**Статусы — четыре:** `Proposed`, `Active`, `Resolved`, `Closed`. Создание — `"" → Proposed`
с причинами `New` и `Build Failure`. Снятого статуса у типа нет.

**Причины — шестнадцать:** `Approved`, `Build Failure`, `Closed`, `Closed in error`,
`Complete and Requires Review/Test`, `Deferred`, `Duplicate`, `Investigate`,
`Investigation Complete`, `New`, `Not fixed`, `Proposed`, `Regression`, `Rejected`,
`Test Failed`, `Verified`.

**Обязательное поле одно всегда** — `System.Title`, — и ещё **по статусам**:
в `Active` — `System.AssignedTo`, `ActivatedDate`, `ActivatedBy`; в `Resolved` —
`System.AssignedTo`, `ResolvedDate`, `ResolvedBy`, `ResolvedReason`; в `Closed` —
`ClosedDate`, `ClosedBy`, а `ResolvedReason` там доступно только на чтение.

**Создание** заполняет `System.Description` заготовкой разметки `HTML`
и проставляет `Microsoft.VSTS.Common.Priority` → `2`.

#### `MONO_BUG` — «Дефект» (`Bug`)

**Статусы — четыре:** `Proposed`, `Active`, `Resolved`, `Closed`. Создание — `"" → Proposed`.
Снятого статуса у типа нет.

**Причины — девятнадцать:** `Approved`, `As Designed`, `Build Failure`, `Cannot Reproduce`,
`Closed`, `Closed in error`, `Deferred`, `Duplicate`, `Fixed`, `Investigate`,
`Investigation Complete`, `New`, `Not fixed`, `Obsolete`, `Proposed`, `Regression`,
`Rejected`, `Test Failed`, `Verified`.

**Обязательные поля** — `System.Title` всегда; в `Active` — `ActivatedDate`, `ActivatedBy`
и `System.AssignedTo`; в `Resolved` — `System.AssignedTo`, `ResolvedDate`, `ResolvedBy`,
`ResolvedReason`; в `Closed` — `ClosedDate`, `ClosedBy`.

**Создание проставляет умолчания:** `Microsoft.VSTS.Common.Priority` → `2`,
`Microsoft.VSTS.Common.Severity` → `3 - Medium`, `KL.WorkingDays` и `KL.WorkingDaysPrio` → `0`,
`KL.Product` → `Monorepo:Stream:Maintenance`, `Microsoft.VSTS.TCM.ReproSteps` → заготовка
разметки `HTML`; `KL.AssignedToPDK`, `KL.ProductInformationProvider`, `KL.ProductFoundIn`,
`KL.ProductWorkItemId` и `KL.RelatedRiskId` очищаются.

**Перечни значений карточки:** `Microsoft.VSTS.Common.Severity` — `1 - Critical`, `2 - High`,
`3 - Medium`, `4 - Low`; `Microsoft.VSTS.Common.ResolvedReason` — `As Designed`,
`Cannot Reproduce`, `Copied to Backlog`, `Deferred`, `Duplicate`, `Fixed`,
`Fixed and verified`, `Obsolete` (это **не** те же значения, что у причин перехода);
`KL.BC.ChildProject` — 26 значений; `KL.BC.ChildPDK` — 44 значения; `KL.PDK` — два разных
списка в зависимости от `KL.BC.WorkItemKind`; `KL.Autotest_Fail_Analysis` — `Bug in autotest`,
`Bug in not SUT`, `Bug in SUT`; `KL.AssignedToPDK`, `KL.BC.AssignToChild`
и `KL.BC.AssignedToChildPDK` — `False`/`True`; `KL.Original_product` — глобальный список
`Products`; `KL.RND.OSVersion` — глобальный список `OS Versions_ALL`.

**Три поля `enum ⚠` этого проекта — все в этой карточке, и списка значений она им
не объявляет.** Значения видны только в правилах `WHEN`, то есть косвенно, и полным перечнем
не являются: `KL.BC.WorkItemKind` — `ProductBug`, `ChildComponentBug`;
`KL.BC.ChildBugState` — десять пар «статус — причина» вида `Active - Approved`,
`Proposed - New`; `KL.BC.ChildPDKBugState` — те же десять плюс `Resolved - Fixed`.
Вид `enum ⚠` этим не снимается: перечень значений карточка по-прежнему не объявляет,
а выведенный из правил — это перечень значений, **на которые есть правило**, а не перечень
допустимых.

#### `MONO_ISS` — «Проблема» (`Issue`)

**Статусов два:** `Active` и `Closed`. Создание — `"" → Active`. Ни `New`, ни `Resolved`,
ни снятого статуса у типа нет — это самая узкая статусная модель каталога.

**Причины — три:** `Issue Resolved`, `New`, `Reactivated`.

⚠ **Правила статусов ссылаются на причины, которых рабочий процесс не объявляет:**
в статусе `Active` условия на `KL.SubReason` и `KL.KL_Resolution` написаны на
`System.Reason` = `Rework`, `Accepted` и `Investigate`, а таких причин нет ни у одного
перехода. Либо выгрузка неполна, либо правила пережили правку рабочего процесса; подлежит
проверке против живой коллекции. Для наполнения справочника это значит, что перечень причин
этого типа брать из правил нельзя — только из переходов.

**Обязательные поля:** `System.Title`, `KL.IssueType`, `KL.SubState` и `KL.OwnerGroup`,
причём **последнее в реестр не входит** — это группа, а не пользователь (решение 8), и поток
его не переносит вовсе. При создании обязателен ещё `Microsoft.VSTS.Build.FoundIn`,
а `KL.SRFID`, `KL.ContractTemplate`, `KL.IncidentCategory`, `KL.CustomerCountry`
и `KL.CustomerName` обязательны, когда `KL.IssueType` — `Support`.

**Создание проставляет умолчания:** `Microsoft.VSTS.Common.Priority` → `2`,
`KL.EscalationLevel` → `No`, `KL.OwnerGroup` → `Project`, `KL.SubState` → `Analysis`,
`KL.IssueType` → `Internal`, `KL.Supporter` → текущий пользователь; `KL.RelatedRiskId`
очищается.

**Перечни значений карточки:** `KL.SubState` — `Analysis`, `Development`, `Done`;
`KL.OwnerGroup` — `Customer`, `External`, `Project`, `Support`; `KL.KL_Resolution` —
десять значений; `KL.IncidentCategory` — девять; `KL.ContractTemplate` — `MSA Business`,
`MSA Enterprise`, `MSA Start`, `Standard`; `KL.SubReason` — `Cancelled`, `Verified`;
`KL.EscalationLevel` — `No`, `Yes`; `KL.IssueType` — глобальный список `Issue Type`.
Значение `Internal`, которым карточка заполняет `KL.IssueType` при создании, в перечне
`SUP` (`Issue`, `KB`, `Question`) отсутствует — списки у этих типов разные.

## Реестр полей

«Типы задач» — коды из таблицы выше, то есть **шаблоны**, в которых поле объявлено;
`все 21` означает, что поле объявлено во всех шаблонах каталога (типы `RSK` и `DLV`
шаблонов не имеют и здесь не учитываются).

**«Код «Сферы.Задач»»** — код атрибута из сводной таблицы
[docs/tfs-sfera-field-mapping.md](tfs-sfera-field-mapping.md), которому это поле TFS
сопоставлено. Правила заполнения:

- поле ищется по `refname` без учёта регистра — два документа расходятся в написании
  72 имён (`KL.RnD.ExpectedResolveDate` в маппинге против `KL.RND.ExpectedResolveDate`
  в шаблоне, `KL.EA_DescriptionHTML` против `KL.EA_DescriptionHtml`, …); регистр
  реестра взят из XML-шаблона и является исходным. Различие в подчёркиваниях
  за расхождение написания **не** считается: `KL.SRSLink` и `KL.SRS_Link` — два разных
  поля шаблона (`PlainText` и `HTML`), и код из сводной таблицы получает только первое;
- учитываются только строки маппинга, которые поле **синхронизируют**: строка
  с `kind` = `—` (`не синхронизируется`) кода не даёт. Поэтому `System.IterationPath`
  указан как `actualSprint`, а не как `closedSprints`;
- если полю сопоставлено несколько атрибутов «Сферы» (в разных типах задач), перечислены
  все: `Microsoft.VSTS.Scheduling.StoryPoints` → `estimation`, `storyPoints`.

Код из сводной таблицы есть у **428** из 706 полей реестра. Остальные **278** — поля,
которых нет среди 550 атрибутов «Сферы.Задач»: это не системные атрибуты, а пользовательские,
и код для них **сформирован** из `refname` TFS. Правило одно, применяется механически:

- берётся последний сегмент `refname` — пространство имён (`KL.`, `KL.IS.`, `KL.RND.`,
  `Microsoft.VSTS.CMMI.`, …) отбрасывается, как и в кодах из сводной таблицы
  (`KL.PSI.ProjectAreaPath` → `projectAreaPath`);
- сегмент разбивается на слова по подчёркиваниям и границам camelCase, слова склеиваются:
  первое — со строчной буквы (целиком строчными, если это аббревиатура), остальные —
  с прописной, внутренний регистр слова сохраняется. `KL.AreaPathForISYRisks` →
  `areaPathForISYRisks`, `KL.HLE_Ready_Date` → `hleReadyDate`, `KL.PIICategories` →
  `piiCategories`, `KL.3RdCountryAccess` → `3rdCountryAccess`;
- опечатки и слитное написание шаблона сохраняются: `KL.PIIDataUSers` → `piiDataUSers`,
  `KL.Reasontodefer` → `reasontodefer`;
- если полученный код совпал бы с уже занятым, к нему возвращается пространство имён.
  Таких полей три: `KL.CreatedBy` → `klCreatedBy` (занято `System.CreatedBy`),
  `KL.ProductManager` → `klProductManager` (занято `KIS.ProductManager`),
  `KL.SRS_Link` → `klSRSLink` (занято `KL.SRSLink`). Причина указана в комментарии строки.

Прочерков в колонке больше нет: код есть у всех 706 полей реестра — у 428 из маппинга
«Сферы», у 278 сформированный.

**«Справочник»** — берёт ли TFS значение поля из закреплённого списка. Колонка отвечает
**по объявлению в 21 разобранном шаблоне**, а не по названию поля и не по виду (`kind`),
поэтому с колонкой `kind` совпадает не везде — расхождения перечислены ниже. `Да` стоит
у **206** полей, ровно в двух случаях:

- поле объявляет `ALLOWEDVALUES` — закрытый список, вне которого значение не сохранить:
  **201** поле. Из них 192 перечисляют значения через `LISTITEM`, 5 ссылаются на
  `GLOBALLIST` (глобальный список коллекции — справочник в собственном смысле),
  4 сочетают то и другое. Объявление внутри условия (`WHEN`/`WHENNOT`, `for`/`not`)
  считается наравне с безусловным: значение всё равно берётся из списка, просто список
  зависит от состояния карточки или от прав пользователя. Десять глобальных списков,
  на которые ссылаются `ALLOWEDVALUES` шаблонов (всего шаблоны ссылаются на шестнадцать —
  остальные шесть встречаются в `SUGGESTEDVALUES` и `PROHIBITEDVALUES`), определены среди
  349 списков `global.xml` / `global_for_sfera.xml`, и неразрешённых ссылок нет;
- поле — системный справочник, список которого лежит вне блока `FIELDS` шаблона: **5** полей —
  `System.State` и `System.Reason` (рабочий процесс типа, раздел `WORKFLOW`),
  `System.WorkItemType` (типы рабочих элементов коллекции), `System.AreaPath`
  и `System.IterationPath` (деревья областей и итераций).

`Нет` — у остальных **500**, и в их числе четыре группы, похожие на справочник, но им не являющиеся:

- **`SUGGESTEDVALUES`** — 28 полей (`KL.PII*`, `Microsoft.VSTS.Common.Activity`,
  `Microsoft.VSTS.Build.IntegrationBuild`, …). TFS показывает список, но принимает и любое
  другое значение, так что обратимость `enumMap` (D44) на нём не строится: значение вне
  списка придёт с первой же карточкой, которую завели руками. Четыре из этих полей
  (`KL.Application_Code`, `KL.CustomerCountry`, `KL.Department`, `KL.LinkedSizingCalculator`)
  подсказывают значения **из глобального списка** — справочник в коллекции есть, но поле
  его не навязывает, и здесь это по-прежнему `Нет`;
- **`PROHIBITEDVALUES`** — список **запрещённых** значений справочником поля не делает.
  Такое поле одно: `KL.SDL_Auditor` запрещает значения из глобального списка `Delete user`
  (уволенные), а сами значения берёт из каталога пользователей;
- **поля-удостоверения** — 43 поля с `VALIDUSER`. Значение берётся из каталога пользователей
  TFS, а не из списка значений, и переносится через `$resolveUser` (реестр удостоверений,
  `user-mapping`), а не через таблицу соответствий;
- **`enum ⚠`** — все 11 полей. Вид присвоен по названию, списка значений в шаблоне нет
  (у десяти — никакого, у `KL.Service_Category` — только `SUGGESTEDVALUES`); сверка
  с `allowedValues` живой схемы TFS не выполнена, и до неё колонка отвечает `Нет`.

Обратного расхождения — `Справочник: Да` при `kind`, отличном от `enum`, — нет ни у одного
поля. Прямое есть у **16**: `kind` — `enum`, «Справочник» — `Нет`. Это не противоречие,
а разные вопросы: `kind` говорит, как поле переносить, «Справочник» — откуда TFS берёт
его значения. Десять из шестнадцати — строковые флаги Yes/No без объявленного списка
(`KL.BC.AssignedFromParent`, `KL.BC.SyncerLock`, `KL.DoR`, `KL.IncludedToPF`, `KL.IsHVA`,
`KL.IsIT`, `KL.IsKesBug`, `KL.IsTransport`, `KL.MultiplePlatform`, `KL.SRFIDEmpty`): вид им
дало правило 4 «Как определён `kind`» — решение маппинга, а не объявление TFS. Ещё
четыре — те самые `SUGGESTEDVALUES` с глобальным списком, пятнадцатое — `KL.SDL_Auditor`
с запрещёнными значениями, шестнадцатое — `System.Tags`, у которого закреплённого списка
значений нет вовсе (см. раздел про `MST`).

⚠ У `KL.SDL_Auditor` вид `enum` присвоен по `GLOBALLIST` в `PROHIBITEDVALUES` — правило 4
не различает, в каком именно ограничении встретился глобальный список. Поле объявляет
`VALIDUSER` и хранит одного человека, то есть по правилу 3, которое старше, ему следует
вид `user`. Строка оставлена как есть: исправление меняет сводки по `kind` и относится
к тому столбцу, а не к этому.

**«Системное в Sfera»** — является ли атрибут, названный в колонке «Код «Сферы.Задач»»,
**системным** атрибутом «Сферы.Задач». Источник — реестр системных атрибутов живой
«Сферы» (`GET /api/v1/system-fields`, 45 атрибутов, снято 2026-09-01); ответ постраничный
(`size=20`, 3 страницы), в реестр вошли все три страницы. Правило одно: код строки ищется
среди этих 45 **точным совпадением**; строка, которой сопоставлено несколько кодов,
получает `Да`, если системный хотя бы один из них. Таких строк две — 692
(`updatedBy`, `workItemChangedBy`) и 693 (`updateDate`, `workItemChangedDate`): первый код
в каждой паре системный, второй нет.

`Да` стоит у **26** полей. Все 26 несут код из сводной таблицы маппинга — ни один
из 278 сформированных кодов системным не оказался, чего и следует ожидать: такой код
образован из `refname` TFS и совпасть с системным атрибутом может только случайно.
Этим 26 полям соответствует **21** системный атрибут, а не 26: `dueDate` собирает четыре
поля TFS (`KL.RND.ExpectedResolveDate`, `Microsoft.VSTS.Scheduling.DueDate` / `FinishDate`
/ `TargetDate`), `component` и `release` — по два. Остальные **24** системных атрибута
в реестре не встречаются ни разу, и заметная их часть — по причинам, уже записанным
в шапке: `history` (поле `System.History` исключено, решение 14), `closedSprints`
(`System.IterationPath` синхронизируется как `actualSprint`), `attachments` как канал —
отдельная тема (`links-attachments`), а `cloneEntityAction`,
`createChildEntityAction`, `createRelatedEntityAction`, `exportEntityAction`
и `isAllChecklistsCompleted` — атрибуты интерфейса «Сферы», которым в карточке TFS
соответствовать нечему.

**`comments` среди этих 24 нет, и это надо читать как находку, а не как канал.**
Строка 631 дала код `comments` полю `Microsoft.VSTS.CMMI.Comments`, и код совпал
с системным атрибутом, в котором «Сфера» хранит комментарии записи. Комментарии —
канал (`comment-transfer`, секция потока `comments`), а не поле маппинга; запись
же в этот атрибут полем «Сфера» читает как добавление комментария (измерено),
и при сохранении документа такую запись ничто не отвергает (`CMT-4`). Поток
`KAVKIS`, несущий эту строку, записал это своим дефектом
([CLAUDE.md потока](../config/flows/sfera-tfs-kavkis/CLAUDE.md)).

Колонка отвечает про **атрибут «Сферы»**, а не про поле TFS, и с колонкой «Справочник»
не связана: та говорит, откуда TFS берёт значения поля. Совпадения с ней случайны —
например, `System.Tags` → `label`: `Справочник: Нет`, `Системное в Sfera: Да`.

**«Тип поля в Sfera»** — каким типом кастомного поля «Сферы.Задач» это поле заводится
в приёмнике. Колонка заполнена **только** у полей с `Системное в Sfera: Нет`: системный
атрибут уже существует со своим типом, заводить его не нужно, и у всех 26 таких строк
стоит `—`. «Сфера» поддерживает восемь типов кастомного поля: `string`, `text`, `date`,
`dateTime`, `boolean`, `number`, `user`, `dictionary`.

Правила применены в этом порядке, первое совпадение выигрывает:

1. **`—`** — `Системное в Sfera: Да`.
2. **`dictionary`** — `Справочник: Да` (201 поле). Это и есть определение колонки
   «Справочник»: значение TFS берёт из закреплённого списка, и в «Сфере» ему нужен
   справочник, на составе которого стоит обратимость `enumMap` (D44).
3. **`user`** — `kind: user` (43 поля). Переносится через `$resolveUser`, реестр
   удостоверений (`user-mapping`).
4. **`dictionary`** — десять строковых флагов Yes/No без объявленного в шаблоне списка
   (`KL.BC.AssignedFromParent`, `KL.BC.SyncerLock`, `KL.DoR`, `KL.IncludedToPF`, `KL.IsHVA`,
   `KL.IsIT`, `KL.IsKesBug`, `KL.IsTransport`, `KL.MultiplePlatform`, `KL.SRFIDEmpty`).
   Значений два, состав задаётся при заведении справочника вручную: в TFS его нет,
   `Справочник` у них поэтому `Нет`, а вид `enum` дало решение маппинга (правило 4
   «Как определён `kind`»).
5. **`dictionary`** — все 11 полей `enum ⚠`. Список значений в шаблоне отсутствует
   и сверка с `allowedValues` живой схемы TFS не выполнена; поле заводится справочником
   в расчёте на то, что она его подтвердит. ⚠ До сверки состав справочника неизвестен —
   это единственная группа, где тип назначен авансом, и она подлежит пересмотру вместе
   с колонкой `kind`.
6. **`string`** — пять полей, у которых список TFS есть, но не обязателен:
   `KL.Application_Code`, `KL.CustomerCountry`, `KL.Department`,
   `KL.LinkedSizingCalculator` (`SUGGESTEDVALUES`, в том числе из глобального списка —
   TFS подсказывает, но принимает любое значение, так что справочник в «Сфере» отверг бы
   первую же заведённую руками карточку) и `KL.SDL_Auditor` (`PROHIBITEDVALUES` —
   список **запрещённых** значений справочником не является).
7. **`dateTime`** — тип TFS `DateTime` (93 поля), включая плановые и бизнес-даты.
   Разделения на `date` и `dateTime` по смыслу поля нет: TFS хранит время у всех,
   и `dateTime` переносит его без потерь, тогда как `date` отбросил бы его у отметок
   времени вроде `KL.FirstComplainTime` или `Microsoft.VSTS.Common.StateChangeDate`.
8. **`number`** — типы TFS `Integer` (35) и `Double` (29). Отдельного целочисленного типа
   у «Сферы» нет, оба ложатся в один.
9. **`boolean`** — тип TFS `Boolean` (5 полей).
10. **`text`** — типы TFS `PlainText` (73) и `HTML` (62). Оба многострочные: `string`
    «Сферы» однострочный и обрезал бы описания, запросы и списки файлов. Разметку HTML
    «Сфера» хранит внутри `text`.
11. **`string`** — всё остальное: тип TFS `String` при `kind: scalar` (113 полей).

⚠ `System.AreaPath` (строка 688) получает `dictionary` по правилу 2, и это тип
**кастомного** поля. В снятом каталоге кастомных полей живой «Сферы» уже есть поле `area`
(«Пространство») типа `projection` — среди 45 системных атрибутов оно не значится, поэтому
колонка «Системное в Sfera» отвечает `Нет`, но заводить второе поле с тем же кодом нельзя.
Разрешается при настройке потока, а не этим реестром.

| Тип поля в Sfera | полей |
| --- | ---: |
| `dictionary` | 222 |
| `text` | 135 |
| `string` | 118 |
| `dateTime` | 93 |
| `number` | 64 |
| `user` | 43 |
| `boolean` | 5 |
| `—` (системное) | 26 |
| **всего** | **706** |

Тип `date` не назначен ни одному полю (см. правило 7).

| № | Код «Сферы.Задач» | Поле TFS (`refname`) | Название | Тип TFS | `kind` | Типы задач | Расх. | Комментарий | Справочник | Системное в Sfera | Тип поля в Sfera |
| ---: | --- | --- | --- | --- | --- | --- | :---: | --- | :---: | :---: | :---: |
| 1 | `productManager` | `KIS.ProductManager` | Product Manager | `String` | `user` | `MAJ`, `PRL`, `REQ`, `APP`, `SRV` |  | — | Нет | Нет | `user` |
| 2 | `responsibleManager` | `KIS.ResponsibleManager` | Responsible Manager | `String` | `user` | `REQ` |  | — | Нет | Нет | `user` |
| 3 | `systemAnalyst` | `KIS.SystemAnalyst` | System Analyst | `String` | `user` | `PRD`, `PRL`, `REQ`, `SRV` |  | — | Нет | Нет | `user` |
| 4 | `3rdCountryAccess` | `KL.3RdCountryAccess` | 3RdCountryAccess | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 5 | `thirdParty` | `KL.3rd_party` | 3rd party | `PlainText` | `scalar` | `PRL`, `SRV` |  | — | Нет | Нет | `text` |
| 6 | `abNotificationsState` | `KL.ABNotificationsState` | Notifications state | `String` | `enum ⚠` | `REQ` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 7 | `amrRobotTag` | `KL.AMRRobotTag` | AMRRobotTag | `String` | `scalar` | `CHR` |  | Техническая метка автоматизаций, не штатные теги TFS. | Нет | Нет | `string` |
| 8 | `acceptanceTestPlan` | `KL.AcceptanceTestPlan` | Acceptance Test Plan | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 9 | `activeBugsQuery` | `KL.ActiveBugsQuery` | Active Bugs Query | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 10 | `activeCertificatesTill` | `KL.ActiveCertificatesTill` | Active Certificates till | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 11 | `activeVulnerabilityQuery` | `KL.ActiveVulnerabilityQuery` | Active Vulnerability Query | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 12 | `addLocsTestPlans` | `KL.Add_locs_test_plans` | Add locs test plans | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 13 | `additionalFiles` | `KL.Additional_files` | Additional files | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 14 | `affectedUser` | `KL.AffectedUser` | Affected User | `String` | `user` | `PRL`, `ALM_ISS` |  | — | Нет | Нет | `user` |
| 15 | `affectedUsers` | `KL.AffectedUsers` | Affected Users | `String` | `scalar` | `SUP` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 16 | `alibabaReqsExpectedDate` | `KL.Alibaba_Reqs_Expected_Date` | Alibaba Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 17 | `analysisDone` | `KL.AnalysisDone` | Analysis Done | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 18 | `analysisDoneDate` | `KL.AnalysisDoneDate` | Analysis Done Date | `DateTime` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `dateTime` |
| 19 | `analysisExpectedDate` | `KL.AnalysisExpectedDate` | Analysis Expected Date | `DateTime` | `scalar` | `REQ`, `KAV_TSK`, `CHR`, `KAV_BUG`, `KAV_ISS` |  | — | Нет | Нет | `dateTime` |
| 20 | `analysisFinishDate` | `KL.AnalysisFinishDate` | Analysis Finish Date | `DateTime` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `dateTime` |
| 21 | `analysisReadyDate` | `KL.AnalysisReadyDate` | Analysis Ready Date | `DateTime` | `scalar` | `REQ`, `KAV_TSK`, `CHR`, `KAV_BUG`, `KAV_ISS` |  | — | Нет | Нет | `dateTime` |
| 22 | `analysisStartDate` | `KL.AnalysisStartDate` | Analysis Start Date | `DateTime` | `scalar` | `KAV_BUG`, `KAV_ISS` |  | — | Нет | Нет | `dateTime` |
| 23 | `analysisHLE` | `KL.Analysis_HLE` | Analysis HLE | `Double` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 24 | `analyst` | `KL.Analyst` | Analyst | `String` | `user` | `MAJ`, `PRL`, `APP`, `SRV` |  | — | Нет | Нет | `user` |
| 25 | `anyProjectRisks` | `KL.AnyProjectRisks` | Any project risks | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 26 | `app` | `KL.App` | App | `String` | `scalar` | `MST` |  | — | Нет | Нет | `string` |
| 27 | `applicability` | `KL.Applicability` | Applicability | `String` | `enum` | `REQ`, `SRV` |  | — | Да | Нет | `dictionary` |
| 28 | `applicabilityRequirement` | `KL.Applicability_requirement` | Applicability requirement | `String` | `scalar` | `REQ`, `KAV_BUG`, `MONO_BUG` |  | — | Нет | Нет | `string` |
| 29 | `applicationBacklog` | `KL.ApplicationBacklog` | Application Backlog | `String` | `scalar` | `APP` |  | — | Нет | Нет | `string` |
| 30 | `applicationLifecycle` | `KL.ApplicationLifecycle` | Application lifecycle | `String` | `enum` | `APP` |  | — | Да | Нет | `dictionary` |
| 31 | `applicationCode` | `KL.Application_Code` | Application Code | `String` | `enum` | `PRD`, `APP` |  | — | Нет | Нет | `string` |
| 32 | `applicationPlatform` | `KL.Application_platform` | Application platform | `String` | `scalar` | `APP` |  | — | Нет | Нет | `string` |
| 33 | `approvalInitiator` | `KL.Approval_initiator` | Approval initiator | `String` | `user` | `KAV_BUG` |  | — | Нет | Нет | `user` |
| 34 | `appsFlyerProjects` | `KL.AppsFlyerProjects` | AppsFlyer projects | `String` | `scalar` | `APP` |  | — | Нет | Нет | `string` |
| 35 | `architect` | `KL.Architect` | Architect | `String` | `user` | `PRD`, `PRL`, `REQ`, `APP` |  | — | Нет | Нет | `user` |
| 36 | `areaPathForISYRisks` | `KL.AreaPathForISYRisks` | Area Path for ISY Risks | `String` | `scalar` | `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 37 | `assignedToForISYRisks` | `KL.AssignedToForISYRisks` | Assigned To for ISY Risks | `String` | `user` | `SRV` |  | — | Нет | Нет | `user` |
| 38 | `assignedToPDK` | `KL.AssignedToPDK` | Assigned To PDK | `String` | `enum` | `KAV_BUG`, `MONO_BUG` |  | Несмотря на название — флаг ALLOWEDVALUES True/False. | Да | Нет | `dictionary` |
| 39 | `autoTestsScripts` | `KL.Auto_tests_scripts` | Auto_tests scripts | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 40 | `autoTestFailAnalysis` | `KL.Autotest_Fail_Analysis` | Autotest Fail Analysis | `String` | `enum` | `KAV_BUG`, `MONO_BUG` |  | ИСПРАВЛЕНО: код был `autoTestFail Analysis` — с пробелом, и это описка транскрипции: правило образования кода из ссылочного имени пробелов не даёт. Код уезжает в «Сферу» именем атрибута, а «Сфера» отвечает `400` на атрибут, которого не знает, и такой отказ роняет создание записи целиком, а не одно поле. | Да | Нет | `dictionary` |
| 41 | `b2bCommonWorkItemType` | `KL.B2BCommonBRQType` | B2BCommon Work Item Type | `String` | `enum` | `APP` |  | — | Да | Нет | `dictionary` |
| 42 | `b2bCommonComment` | `KL.B2BCommonComment` | B2BCommon comment | `PlainText` | `scalar` | `APP` |  | — | Нет | Нет | `text` |
| 43 | `b2bCommonReqs` | `KL.B2BCommonReqs` | B2BCommon reqs | `String` | `enum` | `APP` |  | — | Да | Нет | `dictionary` |
| 44 | `assignToChild` | `KL.BC.AssignToChild` | Assign To Child | `String` | `enum` | `KAV_BUG`, `MONO_BUG` |  | — | Да | Нет | `dictionary` |
| 45 | `assignedFromParent` | `KL.BC.AssignedFromParent` | Assigned from Parent | `String` | `enum` | `KAV_BUG`, `MONO_BUG` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 46 | `assignedToChildPDK` | `KL.BC.AssignedToChildPDK` | Assigned To Child PDK | `String` | `enum` | `MONO_BUG` |  | Несмотря на название — флаг ALLOWEDVALUES True/False. | Да | Нет | `dictionary` |
| 47 | `childBugState` | `KL.BC.ChildBugState` | Child Bug State | `String` | `enum ⚠` | `KAV_BUG`, `MONO_BUG` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 48 | `childPDK` | `KL.BC.ChildPDK` | Child PDK | `String` | `enum` | `MONO_BUG` |  | — | Да | Нет | `dictionary` |
| 49 | `childPDKBugState` | `KL.BC.ChildPDKBugState` | Child PDK Bug State | `String` | `enum ⚠` | `MONO_BUG` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 50 | `childProject` | `KL.BC.ChildProject` | Child Project | `String` | `enum` | `KAV_BUG`, `MONO_BUG` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_bug — 35 знач.; mono_bug — 26 знач.. | Да | Нет | `dictionary` |
| 51 | `parentFoundIn` | `KL.BC.ParentFoundIn` | Parent Found In | `String` | `scalar` | `KAV_BUG`, `MONO_BUG` |  | — | Нет | Нет | `string` |
| 52 | `parentInfoProvider` | `KL.BC.ParentInfoProvider` | Parent Info Provider | `String` | `user` | `KAV_BUG`, `MONO_BUG` |  | — | Нет | Нет | `user` |
| 53 | `parentProject` | `KL.BC.ParentProject` | Parent Project | `String` | `scalar` | `KAV_BUG`, `MONO_BUG` |  | — | Нет | Нет | `string` |
| 54 | `parentWorkItemId` | `KL.BC.ParentWorkItemId` | ParentWorkItemId | `Integer` | `scalar` | `KAV_BUG` |  | Ссылка на рабочий элемент вне области синхронизации — переносится значением. | Нет | Нет | `number` |
| 55 | `syncerLock` | `KL.BC.SyncerLock` | Syncer Lock | `String` | `enum` | `KAV_BUG`, `MONO_BUG` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 56 | `workItemKind` | `KL.BC.WorkItemKind` | Work Item Kind | `String` | `enum ⚠` | `KAV_BUG`, `MONO_BUG` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 57 | `brqAutoCreationMode` | `KL.BRQAutoCreationMode` | BRQ Auto Creation Mode | `String` | `enum` | `APP` |  | — | Да | Нет | `dictionary` |
| 58 | `brqScopeQuery` | `KL.BRQScopeQuery` | BRQ Scope Query | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 59 | `brqSentToPatentReview` | `KL.BRQSenttoPatentReview` | BRQ Sent to Patent Review | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 60 | `brqAssingedTo` | `KL.BRQ_AssingedTo` | BRQ Assinged To | `String` | `user` | `SRV` |  | — | Нет | Нет | `user` |
| 61 | `brqPriorityField` | `KL.BRQ_PriorityField` | BRQ Priority Field | `String` | `enum` | `APP` |  | — | Да | Нет | `dictionary` |
| 62 | `brqWorkItemType` | `KL.BRQ_WorkItemType` | BRQ Work Item Type | `String` | `enum` | `APP`, `SRV` | ⚠ | ⚠ Списки значений различаются по шаблонам: appl — «Feature», «Requirement», «User Story»; serv — «Change Request», «Feature», «Requirement», «Risk», «Task», «User Story». | Да | Нет | `dictionary` |
| 63 | `backlogAreaPath` | `KL.BacklogAreaPath` | Backlog Area Path | `String` | `scalar` | `APP` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 64 | `backlogIteration` | `KL.BacklogIteration` | Backlog Iteration | `String` | `scalar` | `APP` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 65 | `backlogQuery` | `KL.BacklogQuery` | Backlog query | `String` | `scalar` | `APP` |  | — | Нет | Нет | `string` |
| 66 | `basicPlannedDate` | `KL.BasicPlannedDate` | Basic Planned Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 67 | `basicReadyDate` | `KL.BasicReadyDate` | Basic Ready Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 68 | `basicSecurityComplianceStatus` | `KL.BasicSecurityComplianceStatus` | Basic Security Compliance Status | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 69 | `basicSecurityComplianceStatusDate` | `KL.BasicSecurityComplianceStatusDate` | Basic Security Compliance Status Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 70 | `basicReqsExpectedDate` | `KL.Basic_Reqs_Expected_Date` | Basic Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 71 | `betaWasReleased` | `KL.BetaWasReleased` | Beta Was Released | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 72 | `bugsIteration` | `KL.Bugs_Iteration` | Bugs Iteration | `String` | `scalar` | `APP` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 73 | `buildEnvironments` | `KL.BuildEnvironments` | Build environments | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 74 | `buildInstalledURS` | `KL.Build_installed_URS` | Build installed URS | `String` | `enum` | `PRL`, `APP` |  | — | Да | Нет | `dictionary` |
| 75 | `buildNumberInstalledToURS` | `KL.Build_number_installed_to_URS` | Build number installed to URS | `String` | `scalar` | `PRL` |  | — | Нет | Нет | `string` |
| 76 | `buildScripts` | `KL.Build_scripts` | Build scripts | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 77 | `buildsNumber` | `KL.BuildsNumber` | Builds Number | `String` | `scalar` | `MST` |  | — | Нет | Нет | `string` |
| 78 | `crDate` | `KL.CRDate` | CR Date | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 79 | `calculatedReadyDate` | `KL.CalculatedReadyDate` | Calculated Ready Date | `DateTime` | `scalar` | `MONO_FTR` |  | — | Нет | Нет | `dateTime` |
| 80 | `category` | `KL.Category` | Category | `String` | `enum ⚠` | `REQ` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 81 | `ccDate` | `KL.CcDate` | CC Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 82 | `certificateStartDate` | `KL.CertificateStartDate` | Certificate Start Date | `DateTime` | `scalar` | `CRT` |  | — | Нет | Нет | `dateTime` |
| 83 | `certificates` | `KL.Certificates` | Certificates | `String` | `scalar` | `PRL` |  | — | Нет | Нет | `string` |
| 84 | `certificationManager` | `KL.CertificationManager` | Certification Manager | `String` | `user` | `PRL` |  | — | Нет | Нет | `user` |
| 85 | `certificationRequirementsStatus` | `KL.Certification_Requirements_Status` | Certification Requirements Status | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 86 | `certificationSupportTill` | `KL.Certification_Support_till` | Certification Support till | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 87 | `certificationRegulators` | `KL.Certification_regulators` | Certification regulators | `PlainText` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `text` |
| 88 | `certifiedApplication` | `KL.CertifiedApplication` | Certified Application | `String` | `enum` | `APP` |  | — | Да | Нет | `dictionary` |
| 89 | `certifiedRelease` | `KL.CertifiedRelease` | Certified Release | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 90 | `changesetNumbers` | `KL.Changesetnumbers` | Changeset numbers | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 91 | `chinaDate` | `KL.ChinaDate` | China Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 92 | `cloud` | `KL.Cloud` | Cloud | `String` | `enum` | `PRD`, `SRV` |  | — | Да | Нет | `dictionary` |
| 93 | `cloudDeploy` | `KL.CloudDeploy` | CloudDeploy | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 94 | `cloudReqsExpectedDate` | `KL.Cloud_Reqs_Expected_Date` | Cloud Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 95 | `codeSignRegsExpectedDate` | `KL.CodeSign_Regs_Expected_Date` | CodeSign Regs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 96 | `codeSigningCertificates` | `KL.Code_Signing_Certificates` | Code Signing Certificates | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 97 | `codebaseReleaseName` | `KL.CodebaseReleaseName` | Codebase release name | `String` | `scalar` | `PRL` |  | — | Нет | Нет | `string` |
| 98 | `comment` | `KL.Comment` | Comment | `HTML` | `scalar` | `SRV` |  | — | Нет | Нет | `text` |
| 99 | `commentForPatents` | `KL.CommentForPatents` | Comment For Patents | `PlainText` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 100 | `commentForRollback` | `KL.CommentforRollback` | Comment for Rollback | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 101 | `commentForRequest` | `KL.Commentforrequest` | Comment for request | `PlainText` | `scalar` | `PRL`, `REQ`, `APP` |  | — | Нет | Нет | `text` |
| 102 | `commentsMarking` | `KL.CommentsMarking` | Comments Marking | `PlainText` | `scalar` | `SUP` |  | — | Нет | Нет | `text` |
| 103 | `commentsForApprovers` | `KL.CommentsforApprovers` | Comments for Approvers | `HTML` | `scalar` | `PRL`, `CRT` |  | — | Нет | Нет | `text` |
| 104 | `commentsForCustomSupportChannel` | `KL.CommentsforCustomSupportChannel` | Comments for Custom Support Channel | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 105 | `compBugLink` | `KL.CompBugLink` | CompBugLink | `String` | `scalar` | `KAV_BUG` |  | Ссылка на рабочий элемент вне области синхронизации — переносится значением. | Нет | Нет | `string` |
| 106 | `compliedWithInfoSecReqs` | `KL.CompliedWithInfoSecReqs` | Complied with InfoSec reqs | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 107 | `component` | `KL.ComponentIds` | Component_Ids | `PlainText` | `scalar` | `PRL`, `APP` |  | — | Нет | Да | — |
| 108 | `configurationTestResults` | `KL.Configuration_Test_Results` | Configuration Test Results | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 109 | `contactForURS` | `KL.ContactForURS` | Contact for URS | `String` | `user` | `MAJ`, `PRL`, `APP`, `SRV` |  | — | Нет | Нет | `user` |
| 110 | `containerDeploy` | `KL.ContainerDeploy` | ContainerDeploy | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 111 | `containerOrchestration` | `KL.ContainerOrchestration` | Container Orchestration | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 112 | `containerReqsExpectedDate` | `KL.Container_Reqs_Expected_Date` | Container Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 113 | `containers` | `KL.Containers` | Containers | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 114 | `containsExperimentalFeatures` | `KL.ContainsExperimentalFeatures` | Contains experimental features | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 115 | `containsTheFeaturesForMarketing` | `KL.Contains_the_features_for_marketing` | Contains the features for marketing | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 116 | `contractTemplate` | `KL.ContractTemplate` | Contract Template | `String` | `enum` | `KAV_BUG`, `KAV_ISS`, `MONO_ISS` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_bug — без списка; kav_issue, mono_issue — «MSA Business», «MSA Enterprise», «MSA Start», «Standard». | Да | Нет | `dictionary` |
| 117 | `conversationId` | `KL.ConversationID` | Conversation ID | `String` | `scalar` | `ALM_ISS`, `SUP` |  | — | Нет | Нет | `string` |
| 118 | `coordinator` | `KL.Coordinator` | Coordinator | `String` | `user` | `KAV_BUG` |  | — | Нет | Нет | `user` |
| 119 | `copyDatesToBRQitems` | `KL.Copy_DatesToBRQitems` | Copy Dates to BRQ items | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 120 | `cosmeticsAndLinguisticsTestResults` | `KL.Cosmetics_and_linguistics_test_results` | Cosmetics and linguistics test results | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 121 | `countOfFixedBug` | `KL.CountOfFixedBug` | Count of fixed bug | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 122 | `countActiveBugs` | `KL.Count_active_bugs` | Count active bugs | `String` | `scalar` | `PRL` |  | — | Нет | Нет | `string` |
| 123 | `countOfDeferredBugs` | `KL.Count_of_deferred_bugs` | Count of deferred bugs | `String` | `scalar` | `PRL` |  | — | Нет | Нет | `string` |
| 124 | `coveredWithTests` | `KL.CoveredWithTests` | Covered With Tests | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 125 | `createISYRisksInTFS` | `KL.CreateISYRisksInTFS` | Create ISY Risks in TFS | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 126 | `createItemsForUpdates` | `KL.CreateItemsForUpdates` | Create items for updates | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 127 | `createWIIfUseAPI` | `KL.Create_WI_if_use_API` | Create WI if use API | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 128 | `klCreatedBy` | `KL.CreatedBy` | CreatedBy | `String` | `user` | `CHR` |  | Собственное поле KL, не `System.CreatedBy`: код с пространством имён, иначе совпал бы с `createdBy`. | Нет | Нет | `user` |
| 129 | `creationContext` | `KL.CreationContext` | Creation Context | `PlainText` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `text` |
| 130 | `criticalForBusinessInIntellectualProperty` | `KL.CriticalForBusinessInIntellectualProperty` | Critical for business in intellectual property | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 131 | `criticalForConsumerBusiness` | `KL.CriticalForConsumerBusiness` | Critical for Consumer business | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 132 | `criticalForCorporateBusiness` | `KL.CriticalForCorporateBusiness` | Critical for Corporate business | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 133 | `criticalFunctionalAreasOfBusiness` | `KL.CriticalFunctionalAreasOfBusiness` | Critical Functional Areas of Business | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 134 | `criticalityRating` | `KL.Criticality_rating` | Criticality rating | `Double` | `scalar` | `SRV` |  | — | Нет | Нет | `number` |
| 135 | `currentEffort` | `KL.CurrentEffort` | Current Effort | `Double` | `scalar` | `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `KAV_ISS`, `USR`, `MONO_FTR`, `CRT`, `SRV` |  | — | Нет | Нет | `number` |
| 136 | `currentUser` | `KL.CurrentUser` | Current User | `String` | `user` | `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `KAV_ISS`, `USR`, `MONO_FTR`, `CRT`, `SRV` |  | — | Нет | Нет | `user` |
| 137 | `customer` | `KL.Customer` | Customer | `String` | `scalar` | `MAJ`, `PRL`, `SRV` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 138 | `customerCountry` | `KL.CustomerCountry` | Customer Country | `String` | `enum` | `KAV_ISS`, `MONO_ISS` |  | — | Нет | Нет | `string` |
| 139 | `customerName` | `KL.CustomerName` | Customer Name | `String` | `scalar` | `KAV_ISS`, `MONO_ISS` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 140 | `dlAssignedTo` | `KL.DLAssignedTo` | DL Assigned To | `String` | `user` | `REQ` |  | — | Нет | Нет | `user` |
| 141 | `dlDetails` | `KL.DLDetails` | DL Details | `PlainText` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 142 | `dlEstimation` | `KL.DLEstimation` | DL Estimation | `Double` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 143 | `dlStatus` | `KL.DLStatus` | DL Status | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 144 | `databaseUpdateOnlyTill` | `KL.DatabaseUpdateOnlyTill` | Database Update only till | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 145 | `dateDeviation` | `KL.DateDeviation` | Date Deviation | `Integer` | `scalar` | `MST` |  | — | Нет | Нет | `number` |
| 146 | `dateState` | `KL.DateState` | Date State | `String` | `enum` | `MST` |  | — | Да | Нет | `dictionary` |
| 147 | `daysForReleaseDecision` | `KL.DaysForReleaseDecision` | Days for release decision | `Integer` | `enum` | `PRD` |  | — | Да | Нет | `dictionary` |
| 148 | `daysForReleaseNotification` | `KL.DaysForReleaseNotification` | Days for release notification | `Integer` | `enum` | `PRD` |  | — | Да | Нет | `dictionary` |
| 149 | `daysForTestsProgramRelease` | `KL.DaysForTestsProgramRelease` | Days for tests program release | `Integer` | `enum` | `PRD` |  | — | Да | Нет | `dictionary` |
| 150 | `debugSymbolFiles` | `KL.Debug_Symbol_files` | Debug Symbol files | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 151 | `decompositionDone` | `KL.DecompositionDone` | Decomposition Done | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 152 | `decompositionExpectedDate` | `KL.DecompositionExpectedDate` | Decomposition Expected Date | `DateTime` | `scalar` | `REQ` |  | — | Нет | Нет | `dateTime` |
| 153 | `decompositionReadyDate` | `KL.DecompositionReadyDate` | Decomposition Ready Date | `DateTime` | `scalar` | `REQ` |  | — | Нет | Нет | `dateTime` |
| 154 | `deferBugGroup` | `KL.DeferBugGroup` | Defer Bug Group | `String` | `scalar` | `PRD` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 155 | `deferTo` | `KL.DeferTo` | Defer to | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 156 | `deferUntilRelease` | `KL.DeferUntilRelease` | Defer until Release | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 157 | `deferredUntilDate` | `KL.DeferredUntilDate` | Deferred until date | `DateTime` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `dateTime` |
| 158 | `deferredBugs` | `KL.Deferred_Bugs` | Deferred Bugs | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 159 | `deferredBugsWithJustification` | `KL.Deferred_Bugs_with_justification` | Deferred Bugs with justification | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 160 | `delayCategory` | `KL.DelayCategory` | Delay category | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 161 | `deliveryType` | `KL.DeliveryType` | Delivery Type | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 162 | `demoScript` | `KL.Demo_script` | Demo script | `HTML` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 163 | `department` | `KL.Department` | Department | `String` | `enum` | `SRV` |  | — | Нет | Нет | `string` |
| 164 | `deploySharedResources` | `KL.DeploySharedResources` | DeploySharedResources | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 165 | `design` | `KL.Design` | Design | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 166 | `devMajorVersion` | `KL.DevMajorVersion` | Dev Major Version | `String` | `scalar` | `MAJ` |  | — | Нет | Нет | `string` |
| 167 | `devHLE` | `KL.Dev_HLE` | Dev HLE | `Double` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 168 | `directCommunicationClientsUsers` | `KL.DirectCommunicationClientsUsers` | Direct communication with clients and users | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 169 | `doR` | `KL.DoR` | DoR | `String` | `enum` | `MONO_FTR` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 170 | `docLocManager` | `KL.DocLocManager` | DocLoc Manager | `String` | `user` | `MAJ`, `PRL`, `APP`, `SRV` |  | — | Нет | Нет | `user` |
| 171 | `documentations` | `KL.Documentations` | Documentations | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 172 | `eaAlias` | `KL.EA_Alias` | EA_Alias | `String` | `scalar` | `REQ` |  | — | Нет | Нет | `string` |
| 173 | `eaDescriptionHTML` | `KL.EA_DescriptionHtml` | EA_DescriptionHtml | `HTML` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 174 | `eaGUID` | `KL.EA_GUID` | EA_GUID | `String` | `scalar` | `REQ` |  | — | Нет | Нет | `string` |
| 175 | `eaTaggedValues` | `KL.EA_TaggedValues` | EA_TaggedValues | `String` | `scalar` | `REQ` |  | Техническая метка автоматизаций, не штатные теги TFS. | Нет | Нет | `string` |
| 176 | `effortDate` | `KL.EffortDate` | Effort Date | `DateTime` | `scalar` | `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `KAV_ISS`, `USR`, `MONO_FTR`, `SRV` |  | — | Нет | Нет | `dateTime` |
| 177 | `endOfSupportDate` | `KL.EndOfSupportDate` | End of support date | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 178 | `endOfSupportReason` | `KL.EndOfSupportReason` | End Of Support Reason | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 179 | `endOfSupportApprovalState` | `KL.End_Of_Support_Approval_State` | End Of Support Approval State | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 180 | `escalationLevel` | `KL.EscalationLevel` | Escalation Level | `String` | `enum` | `KAV_ISS`, `MONO_ISS` |  | — | Да | Нет | `dictionary` |
| 181 | `estimationExpectedDate` | `KL.EstimationExpectedDate` | Estimation Expected Date | `DateTime` | `scalar` | `REQ`, `CHR` |  | — | Нет | Нет | `dateTime` |
| 182 | `estimationReadyDate` | `KL.EstimationReadyDate` | Estimation Ready Date | `DateTime` | `scalar` | `REQ`, `CHR` |  | — | Нет | Нет | `dateTime` |
| 183 | `eula` | `KL.Eula` | Eula | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 184 | `extendedSupportTill` | `KL.Extended_Support_till` | Extended Support till | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 185 | `extendedSupportTillDate` | `KL.Extended_Support_till_date` | Extended Support till date | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 186 | `externalRequestID` | `KL.ExternalRequestID` | External Request ID | `String` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `string` |
| 187 | `externalTextId` | `KL.ExternalTextId` | ExternalTextId | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 188 | `externalTrackerURL` | `KL.ExternalTrackerURL` | External Tracker URL | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 189 | `externalAutomation` | `KL.External_Automation` | External Automation | `HTML` | `scalar` | `PRL`, `MONO_FTR` |  | — | Нет | Нет | `text` |
| 190 | `externalQAStatus` | `KL.External_QA_Status` | External QA Status | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 191 | `externalTestResults` | `KL.External_Test_Results` | External Test Results | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 192 | `fteProfit` | `KL.FTE_profit` | FTE profit | `Double` | `scalar` | `MONO_FTR` |  | — | Нет | Нет | `number` |
| 193 | `failureTag` | `KL.FailureTag` | Failure Tag | `PlainText` | `scalar` | `KAV_BUG` |  | Техническая метка автоматизаций, не штатные теги TFS. | Нет | Нет | `text` |
| 194 | `familyName` | `KL.FamilyName` | Family Name | `String` | `scalar` | `APP` |  | — | Нет | Нет | `string` |
| 195 | `finalBuildTestDuration` | `KL.FinalBuildTestDuration` | Final Build Test Duration | `Integer` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 196 | `finalTestReport` | `KL.Final_test_report` | Final test report | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 197 | `finallyTriaged` | `KL.FinallyTriaged` | Finally Triaged | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 198 | `firebaseProjects` | `KL.FirebaseProjects` | Firebase projects | `String` | `scalar` | `APP` |  | — | Нет | Нет | `string` |
| 199 | `fixPublished` | `KL.FixPublished` | Fix published | `String` | `enum` | `REQ`, `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 200 | `fixedBugsQuery` | `KL.FixedBugsQuery` | Fixed Bugs Query | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 201 | `folderWithBuilds` | `KL.FolderWithBuilds` | Folder With Builds | `PlainText` | `scalar` | `MST` |  | — | Нет | Нет | `text` |
| 202 | `forProductNameAndVersionNumber` | `KL.ForProductNameAndVersionNumber` | For Product Name and Version Number | `String` | `scalar` | `PRL` |  | — | Нет | Нет | `string` |
| 203 | `forbiddentContentProfile` | `KL.ForbiddentContentProfile` | Forbiddent Content Profile | `PlainText` | `scalar` | `APP` |  | — | Нет | Нет | `text` |
| 204 | `fsbDate` | `KL.FsbDate` | FSB Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 205 | `fstecDate` | `KL.FstecDate` | FSTEC Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 206 | `fullSupportTill` | `KL.Full_Support_till` | Full Support till | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 207 | `functionalTestPlan` | `KL.FunctionalTestPlan` | Functional Test Plan | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 208 | `fuzzingTesting` | `KL.FuzzingTesting` | Fuzzing Testing | `PlainText` | `scalar` | `SRV` |  | — | Нет | Нет | `text` |
| 209 | `gdprReqsExpectedDate` | `KL.GDPR_Reqs_Expected_Date` | GDPR Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 210 | `gitLinesAdd` | `KL.GIT_Lines_Add` | GIT_Lines_Add | `Integer` | `scalar` | `MONO_TSK`, `MONO_BUG`, `MONO_ISS`, `USR`, `MONO_FTR` |  | — | Нет | Нет | `number` |
| 211 | `gitLinesRemove` | `KL.GIT_Lines_Remove` | GIT_Lines_Remove | `Integer` | `scalar` | `MONO_TSK`, `MONO_BUG`, `MONO_ISS`, `USR`, `MONO_FTR` |  | — | Нет | Нет | `number` |
| 212 | `globalPrio` | `KL.GlobalPrio` | GlobalPrio | `Double` | `scalar` | `REQ`, `CHR`, `USR`, `EPC`, `MONO_FTR` |  | — | Нет | Нет | `number` |
| 213 | `goldReqsExpectedDate` | `KL.Gold_Reqs_Expected_Date` | Gold Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 214 | `hlaLink` | `KL.HLALink` | HLALink | `HTML` | `scalar` | `SRV` |  | — | Нет | Нет | `text` |
| 215 | `hleExpectedDate` | `KL.HLE_Expected_Date` | HLE Expected Date | `DateTime` | `scalar` | `REQ` |  | — | Нет | Нет | `dateTime` |
| 216 | `hleReadyDate` | `KL.HLE_Ready_Date` | HLE Ready Date | `DateTime` | `scalar` | `REQ` |  | — | Нет | Нет | `dateTime` |
| 217 | `hleState` | `KL.HLE_State` | HLE State | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 218 | `hleDays` | `KL.HLE_days` | HLE days | `Integer` | `scalar` | `MONO_FTR` |  | — | Нет | Нет | `number` |
| 219 | `hvaNote` | `KL.HVANote` | HVA Note | `HTML` | `scalar` | `SRV` |  | — | Нет | Нет | `text` |
| 220 | `highPAreaPath` | `KL.HighPAreaPath` | High priority Area Path | `String` | `scalar` | `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 221 | `highPIterationPath` | `KL.HighPIterationPath` | High priority Iteration Path | `String` | `scalar` | `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 222 | `highPAssingedTo` | `KL.HighP_AssingedTo` | High priority Assinged To | `String` | `user` | `SRV` |  | — | Нет | Нет | `user` |
| 223 | `highPWorkItemType` | `KL.HighP_WorkItemType` | High priority Workitem type | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 224 | `highLevelEstimationStatus` | `KL.High_Level_Estimation_Status` | High_Level_Estimation_Status | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 225 | `ipmsLegalId` | `KL.IPMSLegalID` | IPMS Legal ID | `Integer` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 226 | `ipmsPatentId` | `KL.IPMSPatentID` | IPMS Patent ID | `Integer` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 227 | `ipmsLegalBRSSRS` | `KL.IPMS_Legal_BRS_SRS` | IPMS Legal BRS_SRS | `PlainText` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 228 | `ipmsPatentClearance` | `KL.IPMS_Patent_Clearance` | IPMS Patent Clearance | `PlainText` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 229 | `iroDone` | `KL.IRODone` | IRO Done | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 230 | `compliance` | `KL.IS.Compliance` | Compliance | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 231 | `complianceDate` | `KL.IS.Compliance_Date` | Compliance Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 232 | `currentCompliance` | `KL.IS.Current_Compliance` | Current Compliance | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 233 | `inReview` | `KL.IS.InReview` | In Review | `Boolean` | `scalar` | `SRV` |  | TFS-тип Boolean — переносится значением, обратимая таблица не нужна. | Нет | Нет | `boolean` |
| 234 | `inReviewDate` | `KL.IS.In_Review_Date` | In Review Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 235 | `waitingReviewDate` | `KL.IS.Waiting_Review_Date` | Waiting Review Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 236 | `isReqsLink` | `KL.ISReqsLink` | ISReqsLink | `HTML` | `scalar` | `SRV` |  | — | Нет | Нет | `text` |
| 237 | `ignoreExpDateConfig` | `KL.Ignore_Exp_Date_Config` | Ignore configuration rules for Expected Date | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 238 | `impactOnAMDR` | `KL.ImpactOnAMDR` | Impact on AntiMalware DR | `String` | `enum` | `KAV_TSK` |  | — | Да | Нет | `dictionary` |
| 239 | `impactOnCFDR` | `KL.ImpactOnCFDR` | Impact on Content Filtering DR | `String` | `enum` | `KAV_TSK` |  | — | Да | Нет | `dictionary` |
| 240 | `impactOnLegal` | `KL.ImpactOnLegal` | Impact on Legal | `String` | `enum` | `PRL`, `REQ`, `KAV_TSK` |  | — | Да | Нет | `dictionary` |
| 241 | `impactOnPerformance` | `KL.ImpactOnPerformance` | Impact on Performance | `String` | `enum` | `KAV_TSK` |  | — | Да | Нет | `dictionary` |
| 242 | `implementation` | `KL.Implementation` | Implementation | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 243 | `inScopeOf` | `KL.InScopeOf` | In scope of | `String` | `enum` | `REQ`, `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 244 | `incident` | `KL.Incident` | Incident | `String` | `enum` | `REQ`, `KAV_BUG`, `KAV_ISS` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_brq — «No», «Potenial», «Yes»; kav_bug, kav_issue — «No», «Potential», «Yes». | Да | Нет | `dictionary` |
| 245 | `incidentCategory` | `KL.IncidentCategory` | Incident Category | `String` | `enum` | `ALM_ISS`, `KAV_ISS`, `MONO_ISS` | ⚠ | ⚠ Списки значений различаются по шаблонам: alm-support_issue — 44 знач.; kav_issue, mono_issue — 9 знач.. | Да | Нет | `dictionary` |
| 246 | `incidentDuration` | `KL.IncidentDuration` | Incident Duration | `Double` | `scalar` | `ALM_ISS`, `KAV_ISS` |  | — | Нет | Нет | `number` |
| 247 | `incidentSource` | `KL.IncidentSource` | Incident Source | `String` | `enum` | `ALM_ISS` |  | — | Да | Нет | `dictionary` |
| 248 | `includedToPF` | `KL.IncludedToPF` | Included to private fix | `String` | `enum` | `KAV_ISS` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 249 | `infoSecRequirementsQuery` | `KL.InfoSec_Requirements_Query` | InfoSec Requirements Query | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 250 | `informationOnProgress` | `KL.InformationOnProgress` | Information On Progress | `HTML` | `scalar` | `MST` |  | — | Нет | Нет | `text` |
| 251 | `infosecurityReqs` | `KL.Infosecurity_Reqs` | Infosecurity_Reqs | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 252 | `infoSecurityAcceptance` | `KL.Infosecurity_acceptance` | Infosecurity acceptance | `String` | `enum` | `REQ`, `CHR`, `USR`, `MONO_FTR` |  | — | Да | Нет | `dictionary` |
| 253 | `infrastructure` | `KL.Infrastructure` | Infrastructure | `String` | `enum` | `PRL`, `REQ` |  | — | Да | Нет | `dictionary` |
| 254 | `integratedInBranch` | `KL.IntegratedInBranch` | Integrated In Branch | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 255 | `integratedInDriverRequired` | `KL.Integrated_In_Driver_Required` | Integrated In Driver Required | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 256 | `integration` | `KL.Integration` | Integration | `String` | `enum` | `REQ`, `CHR`, `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 257 | `integrationBuildPDK` | `KL.IntegrationBuildPDK` | Integration Build PDK | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 258 | `integrationTestResults` | `KL.Integration_Test_Results` | Integration Test Results | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 259 | `internetAccess` | `KL.InternetAccess` | InternetAccess | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 260 | `internetAdminAccess` | `KL.InternetAdminAccess` | InternetAdminAccess | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 261 | `intranetReleaseId` | `KL.IntranetReleaseId` | Intranet Release ID | `Integer` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 262 | `isABTestRequired` | `KL.IsABTestRequired` | Is A/B Test Required | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 263 | `isApprovalStarted` | `KL.IsApprovalStarted` | Is Approval Started | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 264 | `isComponentWf` | `KL.IsComponentWf` | IsComponentWf | `String` | `enum` | `KAV_BUG`, `MONO_BUG`, `KAV_ISS` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_bug, mono_bug — без списка; kav_issue — «No», «Yes». Код **не** `component`: сводная таблица (решение 6) объявила сопоставление `component` → `KL.IsComponentWf` ошибкой документа, а `component` закреплён за `KL.ComponentIds` (строка 107). Атрибута `isComponentWf` в «Сфере» нет — поле уходит в перечень заводимых атрибутов потока. | Да | Нет | — |
| 265 | `isDeferred` | `KL.IsDeferred` | Is Deferred | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 266 | `isHVA` | `KL.IsHVA` | Is HVA | `String` | `enum` | `SRV` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 267 | `isHvaFilled` | `KL.IsHvaFilled` | Is Hva Filled | `Boolean` | `scalar` | `SRV` |  | TFS-тип Boolean — переносится значением, обратимая таблица не нужна. | Нет | Нет | `boolean` |
| 268 | `isIT` | `KL.IsIT` | Is IT | `String` | `enum` | `SRV` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 269 | `isKesBug` | `KL.IsKesBug` | IsKesBug | `String` | `enum` | `KAV_BUG` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 270 | `isSensitiveCriticalPII` | `KL.IsSensitiveCriticalPII` | Is sensitive critical PII | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 271 | `isSupported` | `KL.IsSupported` | Is Supported | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 272 | `isTRDateAutoConfirmed` | `KL.IsTRDateAutoConfirmed` | IsTRDateAutoConfirmed | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 273 | `isTransport` | `KL.IsTransport` | Is transport | `String` | `enum` | `SRV` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 274 | `urgentReleaseLimitedScope` | `KL.IsUrgentRelease` | Urgent release limited scope | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 275 | `isDemoRequired` | `KL.Is_Demo_Required` | Is Demo Required | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 276 | `isKBR` | `KL.Is_KBR` | Is KBR | `String` | `enum` | `REQ`, `CHR` |  | — | Да | Нет | `dictionary` |
| 277 | `issueType` | `KL.IssueType` | Issue Type | `String` | `enum` | `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `SUP` | ⚠ | ⚠ Списки значений различаются по шаблонам: alm-support_issue — «Bug», «Incident», «RFC», «SR», «Service Request»; kav_issue, mono_issue — без списка + GLOBALLIST Issue Type; mono_sdr — «Issue», «KB», «Question». | Да | Нет | `dictionary` |
| 278 | `iterationPathForISYRisks` | `KL.IterationPathForISYRisks` | Iteration Path for ISY Risks | `String` | `scalar` | `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 279 | `itsIncident` | `KL.ItsIncident` | Is Incident | `Boolean` | `scalar` | `ALM_ISS` |  | TFS-тип Boolean — переносится значением, обратимая таблица не нужна. | Нет | Нет | `boolean` |
| 280 | `itsRFC` | `KL.ItsRFC` | Is RFC | `Boolean` | `scalar` | `ALM_ISS` |  | TFS-тип Boolean — переносится значением, обратимая таблица не нужна. | Нет | Нет | `boolean` |
| 281 | `jiraId` | `KL.JiraID` | JiraID | `String` | `scalar` | `MAJ`, `PRL`, `KAV_TSK`, `CHR`, `KAV_BUG`, `MST`, `APP` |  | — | Нет | Нет | `string` |
| 282 | `k8sReqsExpectedDate` | `KL.K8s_Reqs_Expected_Date` | K8s Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 283 | `robotTagLong` | `KL.KAVKIS.RobotTag_Long` | RobotTag_Long | `PlainText` | `scalar` | `REQ`, `KAV_TSK`, `CHR`, `KAV_BUG` |  | Техническая метка автоматизаций, не штатные теги TFS. | Нет | Нет | `text` |
| 284 | `kbrKPICheckDate` | `KL.KBR_KPI_check_date` | KBR KPI check date | `DateTime` | `scalar` | `REQ` |  | — | Нет | Нет | `dateTime` |
| 285 | `klsAccess` | `KL.KLSAccess` | KLSAccess | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 286 | `klResolution` | `KL.KL_Resolution` | KL_Resolution | `String` | `enum` | `KAV_ISS`, `MONO_ISS` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_issue — 7 знач.; mono_issue — 10 знач.. | Да | Нет | `dictionary` |
| 287 | `kpcReady` | `KL.KPCReady` | KPC Ready | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 288 | `ksnUsage` | `KL.KSN_Usage` | KSN Usage | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 289 | `kgzDate` | `KL.KgzDate` | Kyrgyzstan Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 290 | `knowledgeBaseNeed` | `KL.KnowledgeBaseNeed` | Knowledge Base Need | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 291 | `kzDate` | `KL.KzDate` | KZ Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 292 | `lastDeferDate` | `KL.LastDeferDate` | Last defer date | `DateTime` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `dateTime` |
| 293 | `lastSupportReminder` | `KL.LastSupportReminder` | Last Support Reminder | `DateTime` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `dateTime` |
| 294 | `lastDeferIteration` | `KL.Last_defer_iteration` | Last defer iteration | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 295 | `launchManager` | `KL.LaunchManager` | Launch Manager | `String` | `user` | `PRL`, `APP` |  | — | Нет | Нет | `user` |
| 296 | `legalExpertiseDone` | `KL.LegalExpertiseDone` | Legal Expertise Done | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 297 | `legalQuestionnaireComplete` | `KL.LegalQuestionnaireComplete` | Legal Questionnaire Complete | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 298 | `legalStatus` | `KL.LegalStatus` | Legal Status | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 299 | `lifecycleSupportPassport` | `KL.LifecycleSupportPassport` | Lifecycle Support Passport | `String` | `scalar` | `PRL` |  | — | Нет | Нет | `string` |
| 300 | `limitedSupportTill` | `KL.Limited_Support_till` | Limited Support till | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 301 | `linkToIPMSProject` | `KL.LinkToIPMSProject` | Link to IPMS Project | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 302 | `linkToInstructionForInstalling` | `KL.LinkToInstructionForInstalling` | Link to instruction for installing | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 303 | `linkToTheForum` | `KL.LinkToTheForum` | Link To The Forum | `HTML` | `scalar` | `MST` |  | — | Нет | Нет | `text` |
| 304 | `linkedSizingCalculator` | `KL.LinkedSizingCalculator` | Linked Sizing Calculator | `String` | `enum` | `PRL` |  | — | Нет | Нет | `string` |
| 305 | `linkToIPMSTopLevelProject` | `KL.LinktoIPMSTopLevelproject` | Link to IPMS Top-level project | `String` | `scalar` | `PRD`, `MAJ` |  | — | Нет | Нет | `string` |
| 306 | `localizationNameAndRegion` | `KL.LocalizationnameandRegion` | Localization name and Region | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 307 | `longComment` | `KL.LongComment` | Long Comment | `String` | `scalar` | `REQ` |  | — | Нет | Нет | `string` |
| 308 | `lowPAreaPath` | `KL.LowPAreaPath` | Low priority Area Path | `String` | `scalar` | `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 309 | `lowPIterationPath` | `KL.LowPIterationPath` | Low priority Iteration Path | `String` | `scalar` | `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 310 | `lowPAssingedTo` | `KL.LowP_AssingedTo` | Low priority Assinged To | `String` | `user` | `SRV` |  | — | Нет | Нет | `user` |
| 311 | `lowPWorkItemType` | `KL.LowP_WorkItemType` | Low priority Workitem type | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 312 | `marketingDescription` | `KL.MarketingDescription` | Marketing Description | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 313 | `marketingFeature` | `KL.MarketingFeature` | Marketing feature | `String` | `enum` | `PRL`, `REQ` |  | — | Да | Нет | `dictionary` |
| 314 | `marketingRequirementPriority` | `KL.MarketingRequirementPriority` | Marketing Requirement Priority | `Integer` | `scalar` | `REQ`, `CHR` |  | — | Нет | Нет | `number` |
| 315 | `marketingVersion` | `KL.MarketingVersion` | Marketing Version | `String` | `scalar` | `PRL` |  | — | Нет | Нет | `string` |
| 316 | `marketingTitle` | `KL.Marketing_Title` | Marketing Title | `String` | `scalar` | `REQ`, `CHR` |  | — | Нет | Нет | `string` |
| 317 | `marketingTitleEng` | `KL.Marketing_Title_ENG` | Marketing Title(ENG) | `String` | `scalar` | `REQ`, `CHR` |  | — | Нет | Нет | `string` |
| 318 | `metaIteration` | `KL.MetaIteration` | MetaIteration | `String` | `scalar` | `KAV_ISS` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 319 | `milestonesDate` | `KL.MilestonesDate` | Date | `DateTime` | `scalar` | `MST` |  | Обязательное поле типа. В [docs/tfs-sfera-field-mapping.md](tfs-sfera-field-mapping.md) это поле названо `Custom.MilestoneDate` — ошибка написания, код проставлен по совпадению названия и типа. | Нет | Нет | `dateTime` |
| 320 | `milestonesType` | `KL.MilestonesType` | Type | `String` | `enum` | `MST` |  | Обязательное поле типа; список значений зависит от области — см. «Статусная модель и обязательность полей». | Да | Нет | `dictionary` |
| 321 | `moDate` | `KL.MoDate` | MO Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 322 | `mockups` | `KL.Mockups` | Mockups | `String` | `enum` | `PRL`, `REQ` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_brq — 8 знач.; pr — «No», «Yes». | Да | Нет | `dictionary` |
| 323 | `mockupsLinks` | `KL.MockupsLinks` | Mockups Links | `HTML` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 324 | `mockupsHLE` | `KL.Mockups_HLE` | Mockups HLE | `Double` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 325 | `multiplePlatform` | `KL.MultiplePlatform` | Multiple Platform | `String` | `enum` | `PRL` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 326 | `ncirccDate` | `KL.NcirccDate` | NCIRCC Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 327 | `needFixInBranch` | `KL.NeedFixInBranch` | Need Fix In Branch | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 328 | `netDataBase` | `KL.NetDataBase` | NetDataBase | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 329 | `networkInterConnection` | `KL.NetworkInterConnection` | NetworkInterConnection | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 330 | `networkIsolated` | `KL.NetworkIsolated` | NetworkIsolated | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 331 | `networkTest` | `KL.NetworkTest` | NetworkTest | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 332 | `noDDOSReqsExpectedDate` | `KL.NoDDOS_Reqs_Expected_Date` | No_DDoS Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 333 | `nonDocumentedFeatures` | `KL.Non_documented_features` | Non-documented features | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 334 | `numberOfHostsAffected` | `KL.Number_of_Hosts_Affected` | Number of Hosts Affected | `Integer` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `number` |
| 335 | `olaCompliant` | `KL.OLA_Compliant` | OLA Compliant | `String` | `enum` | `KAV_ISS` |  | — | Да | Нет | `dictionary` |
| 336 | `onMaintenance` | `KL.OnMaintenance` | On maintenance | `String` | `enum` | `APP` |  | — | Да | Нет | `dictionary` |
| 337 | `onSupportFrom` | `KL.OnSupportFrom` | On Support From | `DateTime` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `dateTime` |
| 338 | `productUsesOnlineHelp` | `KL.OnlineHelp` | Product uses online help | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 339 | `orchestrationReqsExpectedDate` | `KL.Orchestration_Reqs_Expected_Date` | Orchestration Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 340 | `originalProductReleaseVerdict` | `KL.OriginalProductReleaseVerdict` | Original product release verdict | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 341 | `originalProduct` | `KL.Original_product` | Original product | `String` | `enum` | `KAV_BUG`, `MONO_BUG` |  | — | Да | Нет | `dictionary` |
| 342 | `originator` | `KL.Originator` | Originator | `String` | `user` | `REQ`, `ALM_ISS`, `SUP`, `MONO_FTR` |  | — | Нет | Нет | `user` |
| 343 | `originatorForIT` | `KL.OriginatorForIT` | Originator for IT | `String` | `user` | `MONO_BUG` |  | — | Нет | Нет | `user` |
| 344 | `owner` | `KL.Owner` | Owner | `String` | `user` | `KAV_TSK`, `MONO_TSK`, `SRV` |  | — | Нет | Да | — |
| 345 | `pdk` | `KL.PDK` | PDK | `String` | `enum` | `PRL`, `REQ`, `KAV_BUG`, `MONO_BUG` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_brq, pr — «No», «Yes»; kav_bug — «(None)», «PDK: AF» + GLOBALLIST PDK; mono_bug — 27 знач. + GLOBALLIST PDK. | Да | Нет | `dictionary` |
| 346 | `pdk1` | `KL.PDK1` | PDK1 | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 347 | `pdkBugState` | `KL.PDKBugState` | PDK Bug State | `String` | `enum ⚠` | `KAV_BUG` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 348 | `pdAreaPath` | `KL.PD_AreaPath` | PD Service Area Path | `String` | `scalar` | `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 349 | `pdAssingedTo` | `KL.PD_AssingedTo` | PD Assinged To | `String` | `user` | `SRV` |  | — | Нет | Нет | `user` |
| 350 | `pdInstanceId` | `KL.PD_InstanceId` | PD Instance id | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 351 | `pdIterationPath` | `KL.PD_IterationPath` | PD Service Iteration Path | `String` | `scalar` | `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 352 | `pdName` | `KL.PD_Name` | PD Name | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 353 | `pdWorkItemType` | `KL.PD_WorkItemType` | PD Work Item Type | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 354 | `pii` | `KL.PII` | PII | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 355 | `piiCategories` | `KL.PIICategories` | PIICategories | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 356 | `piiDataExport` | `KL.PIIDataExport` | PIIDataExport | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 357 | `piiDataRemoval` | `KL.PIIDataRemoval` | PIIDataRemoval | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 358 | `piiDataUSers` | `KL.PIIDataUSers` | PIIDataUSers | `String` | `scalar` | `SRV` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 359 | `piiDataUsersNumber` | `KL.PIIDataUsersNumber` | PIIDataUsersNumber | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 360 | `piiExtCompanies` | `KL.PIIExtCompanies` | PIIExtCompanies | `PlainText` | `scalar` | `SRV` |  | — | Нет | Нет | `text` |
| 361 | `piiNumber` | `KL.PIINumber` | PIINumber | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 362 | `piiProcGoals` | `KL.PIIProcGoals` | PIIProcGoals | `PlainText` | `scalar` | `SRV` |  | — | Нет | Нет | `text` |
| 363 | `piiRetentionPeriod` | `KL.PIIRetentionPeriod` | PIIRetentionPeriod | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 364 | `piiSendingCountries` | `KL.PIISendingCountries` | PIISendingCountries | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 365 | `piiSources` | `KL.PIISources` | PIISources | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 366 | `piiStorageCountries` | `KL.PIIStorageCountries` | PIIStorageCountries | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 367 | `piiSubjects` | `KL.PIISubjects` | PIISubjects | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 368 | `pmoLine` | `KL.PMOLine` | PMO Line | `String` | `enum` | `PRD`, `APP` | ⚠ | ⚠ Списки значений различаются по шаблонам: appl — 7 знач.; pr_or_prog — без списка. | Да | Нет | `dictionary` |
| 369 | `prodExpectedDate` | `KL.PRODExpectedDate` | PROD Expected Date | `DateTime` | `scalar` | `REQ`, `CHR`, `ALM_ISS`, `KAV_ISS`, `USR`, `MONO_FTR` |  | — | Нет | Нет | `dateTime` |
| 370 | `prodReadyDate` | `KL.PRODReadyDate` | PROD Ready Date | `DateTime` | `scalar` | `REQ`, `CHR`, `KAV_ISS`, `USR`, `MONO_FTR` |  | — | Нет | Нет | `dateTime` |
| 371 | `excludeFromPublicSecurityIssue` | `KL.PSI.Exclude` | Exclude from public security issue | `String` | `enum` | `APP`, `SRV` |  | — | Да | Нет | `dictionary` |
| 372 | `excludeReason` | `KL.PSI.ExcludeReason` | Exclude from public security issue reason | `String` | `enum ⚠` | `APP`, `SRV` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 373 | `projectAreaPath` | `KL.PSI.ProjectAreaPath` | Project Area Path | `String` | `scalar` | `APP`, `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 374 | `projectAssignedTo` | `KL.PSI.ProjectAssignedTo` | Project Assigned To | `String` | `user` | `APP`, `SRV` |  | — | Нет | Нет | `user` |
| 375 | `projectIterationPath` | `KL.PSI.ProjectIterationPath` | Project Iteration Path | `String` | `scalar` | `APP`, `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 376 | `projectWIType` | `KL.PSI.ProjectWIType` | Project WI Type | `String` | `enum` | `APP`, `SRV` |  | — | Да | Нет | `dictionary` |
| 377 | `parentBugChain` | `KL.ParentBugChain` | Parent BugChain | `String` | `scalar` | `MONO_BUG` |  | Ссылка на рабочий элемент вне области синхронизации — переносится значением. | Нет | Нет | `string` |
| 378 | `linkToTheParentProductRelease` | `KL.ParentProductRelease` | Link to the parent Product Release | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 379 | `partner` | `KL.Partner` | Partner | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 380 | `patentsCheckStatus` | `KL.PatentsCheckStatus` | Patents Check Status | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 381 | `pathTo3PCFile` | `KL.Path_to_3PC_file` | Path to 3PC file | `String` | `scalar` | `APP` |  | — | Нет | Нет | `string` |
| 382 | `pdRequestsAccount` | `KL.PdRequestsAccount` | Pd Request Account | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 383 | `penTestingResults` | `KL.PenTestingResults` | Pen Testing Results | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 384 | `perfIndex` | `KL.PerfIndex` | PerfIndex | `Double` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 385 | `performanceTestResult` | `KL.PerformanceTestResult` | Performance Test Result | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 386 | `plannedIn` | `KL.PlannedIn` | Planned In | `String` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `string` |
| 387 | `platform` | `KL.Platform` | Platform | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 388 | `platinumReqsExpectedDate` | `KL.Platinum_Reqs_Expected_Date` | Platinum Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 389 | `pluginsIncludedInTheBuild` | `KL.Pluginsincludedinthebuild` | Plugins included in the build | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 390 | `postponedReason` | `KL.PostponedReason` | Postponed Reason | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 391 | `prefixForISYRisks` | `KL.PrefixForISYRisks` | Prefix for ISY Risks | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 392 | `prioIndex` | `KL.PrioIndexDouble` | PrioIndex | `Double` | `scalar` | `PRL`, `REQ`, `CHR`, `MONO_FTR` |  | — | Нет | Нет | `number` |
| 393 | `privacyReqsExpectedDate` | `KL.Privacy_Reqs_Expected_Date` | Privacy Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 394 | `processingOfficer` | `KL.ProcessingOfficer` | ProcessingOfficer | `String` | `user` | `SRV` |  | — | Нет | Нет | `user` |
| 395 | `product` | `KL.Product` | Product | `String` | `enum` | `PRL`, `MONO_TSK`, `CHR`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `USR`, `EPC`, `SUP`, `MONO_FTR` | ⚠ | ⚠ Списки значений различаются по шаблонам: alm-support_issue, pr — без списка; kav_issue — 28 знач.; kav_request — без списка + GLOBALLIST InitialCustomer_for_PDK/Products; mono_bug, mono_epic, mono_feature, mono_task, mono_us — без списка + GLOBALLIST Products; mono_sdr — без списка + GLOBALLIST Initial Customer. | Да | Нет | `dictionary` |
| 396 | `productArea` | `KL.ProductArea` | Product Area | `String` | `enum` | `KAV_ISS` |  | — | Да | Нет | `dictionary` |
| 397 | `productCheck` | `KL.ProductCheck` | Product Check | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 398 | `productFather` | `KL.ProductFather` | Product Father | `String` | `scalar` | `MAJ`, `PRL`, `APP`, `SRV` |  | — | Нет | Нет | `string` |
| 399 | `productFoundIn` | `KL.ProductFoundIn` | Product Found In | `String` | `scalar` | `KAV_BUG`, `MONO_BUG` |  | — | Нет | Нет | `string` |
| 400 | `productGUId` | `KL.ProductGUID` | Product GUID | `String` | `scalar` | `KAV_BUG`, `MONO_BUG` |  | — | Нет | Нет | `string` |
| 401 | `productInformationProvider` | `KL.ProductInformationProvider` | Product Information Provider | `String` | `user` | `MONO_BUG` |  | — | Нет | Нет | `user` |
| 402 | `productLine` | `KL.ProductLine` | Product Line | `String` | `enum` | `MONO_TSK`, `MONO_BUG`, `MONO_ISS`, `APP`, `USR`, `EPC`, `SUP`, `MONO_FTR` | ⚠ | ⚠ Списки значений различаются по шаблонам: appl — «b2b», «b2c»; mono_bug, mono_epic, mono_feature, mono_issue, mono_sdr, mono_task, mono_us — без списка. | Да | Нет | `dictionary` |
| 403 | `productLines` | `KL.ProductLines` | Product Lines | `String` | `enum` | `MST` |  | — | Да | Нет | `dictionary` |
| 404 | `klProductManager` | `KL.ProductManager` | Product Manager (PM) | `String` | `user` | `PRD` |  | Собственное поле KL, не `KIS.ProductManager`: код с пространством имён, иначе совпал бы с `productManager`. | Нет | Нет | `user` |
| 405 | `productMarketing` | `KL.ProductMarketing` | ProductMarketing | `String` | `scalar` | `APP` |  | — | Нет | Нет | `string` |
| 406 | `productPriority` | `KL.ProductPriority` | Product Priority | `Integer` | `scalar` | `KAV_TSK`, `CHR` |  | — | Нет | Нет | `number` |
| 407 | `productRelated` | `KL.ProductRelated` | Product Related | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 408 | `release` | `KL.ProductRelease` | Product Release | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Да | — |
| 409 | `productType` | `KL.ProductType` | Product Type | `String` | `enum` | `PRD`, `PRL` | ⚠ | ⚠ Списки значений различаются по шаблонам: pr — 9 знач.; pr_or_prog — «Product», «Program». | Да | Нет | `dictionary` |
| 410 | `productWorkItemId` | `KL.ProductWorkItemId` | ProductWorkItemId | `Integer` | `scalar` | `MONO_BUG`, `KAV_ISS` |  | Ссылка на рабочий элемент вне области синхронизации — переносится значением. | Нет | Нет | `number` |
| 411 | `education` | `KL.Products.1_Education` | 1 – Education | `Double` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 412 | `requirements` | `KL.Products.2_Requirements` | 2 – Requirements | `Double` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 413 | `designDevelopment` | `KL.Products.3_DesignDevelopment` | 3 - Design/Development | `Double` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 414 | `testing` | `KL.Products.4_Testing` | 4 – Testing | `Double` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 415 | `release` | `KL.Products.5_Release` | 5 – Release | `Double` | `scalar` | `PRL` |  | — | Нет | Да | — |
| 416 | `supportAndMaintenance` | `KL.Products.6_SupportAndMaintenance` | 6 - Support and Maintenance | `Double` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 417 | `projectDashboard` | `KL.ProjectDashboard` | Project Dashboard | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 418 | `projectManager` | `KL.ProjectManager` | Project Manager | `String` | `user` | `PRD`, `MAJ`, `PRL`, `APP`, `SRV` |  | — | Нет | Нет | `user` |
| 419 | `proposedDeferDate` | `KL.Proposed_defer_date` | Proposed defer date | `DateTime` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `dateTime` |
| 420 | `proposedDeferRelease` | `KL.Proposed_defer_release` | Proposed defer release | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 421 | `qaraAcceptanceTestPlan` | `KL.QARAAcceptanceTestPlan` | QARA Acceptance Test Plan | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 422 | `qaraAcceptanceDecisionApprovalState` | `KL.QARA_Acceptance_decision_Approval_State` | QARA Acceptance decision Approval State | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 423 | `qaraReleaseAcceptanceApprovalState` | `KL.QARA_Release_Acceptance_Approval_State` | QARA Release Acceptance Approval State | `String` | `enum` | `PRL` |  | ИСПРАВЛЕНО: код был `qaraReleaseAcceptance ApprovalState` — с пробелом, и это описка транскрипции: правило образования кода из ссылочного имени пробелов не даёт. Код уезжает в «Сферу» именем атрибута, а «Сфера» отвечает `400` на атрибут, которого не знает, и такой отказ роняет создание записи целиком, а не одно поле. | Да | Нет | `dictionary` |
| 424 | `qaExecutiveSummary` | `KL.QA_Executive_Summary` | QA Executive Summary | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 425 | `qualityProfile` | `KL.QualityProfile` | Quality Profile | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 426 | `qualityProfileLink` | `KL.QualityProfileLink` | Quality Profile Link | `String` | `scalar` | `MAJ` |  | — | Нет | Нет | `string` |
| 427 | `qualityProfileTemplate` | `KL.QualityProfileTemplate` | Quality Profile Template | `String` | `scalar` | `APP` |  | — | Нет | Нет | `string` |
| 428 | `rdkS` | `KL.RDK_S` | RDK_S | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 429 | `expectedDevResolveDate` | `KL.RND.ExpectedDevResolveDate` | Expected Dev Resolve Date | `DateTime` | `scalar` | `KAV_TSK`, `KAV_BUG`, `MONO_BUG` |  | — | Нет | Нет | `dateTime` |
| 430 | `dueDate` | `KL.RND.ExpectedResolveDate` | Expected Resolve Date | `DateTime` | `scalar` | `KAV_TSK`, `KAV_BUG`, `MONO_BUG` |  | — | Нет | Да | — |
| 431 | `iterationPathValidation` | `KL.RND.IterationPathValidation` | Iteration Path Validation | `String` | `scalar` | `REQ` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 432 | `localizationLanguage` | `KL.RND.LocalizationLanguage` | Localization language | `String` | `enum` | `KAV_BUG`, `ALM_ISS` | ⚠ | ⚠ Списки значений различаются по шаблонам: alm-support_issue — без списка; kav_bug — 7 знач. + GLOBALLIST Localization Languages. | Да | Нет | `dictionary` |
| 433 | `osVersion` | `KL.RND.OSVersion` | OS version | `String` | `enum` | `KAV_BUG`, `MONO_BUG` |  | — | Да | Нет | `dictionary` |
| 434 | `receiveDate` | `KL.RND.ReceiveDate` | Receive Date | `DateTime` | `scalar` | `PRL`, `REQ` |  | — | Нет | Нет | `dateTime` |
| 435 | `releaseType` | `KL.RND.ReleaseType` | Release Type | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 436 | `transferDate` | `KL.RND.TransferDate` | Transfer Date | `DateTime` | `scalar` | `PRL`, `REQ` |  | — | Нет | Нет | `dateTime` |
| 437 | `verifiedIn` | `KL.RND.VerifiedIn` | Verified In | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 438 | `rbDate` | `KL.RbDate` | RB Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 439 | `reBasicPlannedDate` | `KL.Re_BasicPlannedDate` | Re_Basic Planned Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 440 | `reBasicReadyDate` | `KL.Re_BasicReadyDate` | Re_Basic Ready Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 441 | `reBasicSecurityComplianceStatus` | `KL.Re_BasicSecurityComplianceStatus` | Re_Basic Security Compliance Status | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 442 | `reBasicSecurityComplianceStatusDate` | `KL.Re_BasicSecurityComplianceStatusDate` | Re_Basic Security Compliance Status Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 443 | `reSilverPlannedDate` | `KL.Re_SilverPlannedDate` | Re_Silver Planned Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 444 | `reSilverReadyDate` | `KL.Re_SilverReadyDate` | Re_Silver Ready Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 445 | `reSilverSecurityComplianceStatus` | `KL.Re_SilverSecurityComplianceStatus` | Re_Silver Security Compliance Status | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 446 | `reSilverSecurityComplianceStatusDate` | `KL.Re_SilverSecurityComplianceStatusDate` | Re_Silver Security Compliance Status Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 447 | `reasonValidation` | `KL.ReasonValidation` | Reason Validation | `String` | `enum ⚠` | `KAV_BUG` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 448 | `reasonOfDelay` | `KL.Reason_Of_Delay` | Reason_of_Delay | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 449 | `reasontodefer` | `KL.Reasontodefer` | Reason to defer | `HTML` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `text` |
| 450 | `reassignCount` | `KL.ReassignCount` | Reassign Count | `Integer` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `number` |
| 451 | `recoveryPointObjective` | `KL.Recovery_Point_Objective` | Recovery Point Objective | `Double` | `scalar` | `SRV` |  | — | Нет | Нет | `number` |
| 452 | `recoveryTimeObjective` | `KL.Recovery_Time_Objective` | Recovery Time Objective | `Double` | `scalar` | `SRV` |  | — | Нет | Нет | `number` |
| 453 | `regressionTestPlan` | `KL.RegressionTestPlan` | Regression Test Plan | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 454 | `relatedRiskId` | `KL.RelatedRiskId` | Related Risk Id | `String` | `scalar` | `REQ`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `USR`, `KAV_FTR`, `MONO_FTR` |  | Ссылка на рабочий элемент вне области синхронизации — переносится значением. | Нет | Нет | `string` |
| 455 | `releaseContainsKBRRequirements` | `KL.ReleaseContainsKBRRequirements` | Release contains KBR Requirements | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 456 | `releaseContainsTechInnovation` | `KL.ReleaseContainsTechInnovation` | Release contains Tech Innovation | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 457 | `releaseEngineer` | `KL.ReleaseEngineer` | Release Engineer | `String` | `user` | `MAJ`, `PRL`, `SRV` |  | — | Нет | Нет | `user` |
| 458 | `releaseIteration` | `KL.ReleaseIteration` | Release Iteration | `String` | `scalar` | `PRL` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 459 | `releaseManager` | `KL.ReleaseManager` | Release Manager | `String` | `user` | `MAJ`, `PRL`, `SRV` |  | — | Нет | Нет | `user` |
| 460 | `releaseState` | `KL.ReleaseState` | Release State | `String` | `enum` | `PRL`, `MST` | ⚠ | ⚠ Списки значений различаются по шаблонам: mil — «Approval in progress», «Cancelled», «Project Planned», «Tech Release Signed off»; pr — 14 знач. Для `MST` список закрыт и перечислен в разделе «Статусная модель и обязательность полей». | Да | Нет | `dictionary` |
| 461 | `releaseCompletenessState` | `KL.Release_Completeness_State` | Release Completeness State | `String` | `enum` | `PRL`, `MST` | ⚠ | ⚠ Списки значений различаются по шаблонам: mil — «Approved», «Not Started», «Returned for improvement», «Waiting for approval»; pr — «Approved», «Approved with comments», «Not Started», «Returned for improvement», «Waiting for approval». Для `MST` список закрыт и перечислен в разделе «Статусная модель и обязательность полей». | Да | Нет | `dictionary` |
| 462 | `releaseCompletenessStateComments` | `KL.Release_Completeness_State_Comments` | Release Completeness State Comments | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 463 | `releaseNotes` | `KL.Release_Notes` | Release Notes | `PlainText` | `scalar` | `PRL`, `MST` |  | — | Нет | Нет | `text` |
| 464 | `releasesJSON` | `KL.Releases_JSON` | Releases JSON | `HTML` | `scalar` | `CRT` |  | — | Нет | Нет | `text` |
| 465 | `reportedInPreviousVersions` | `KL.ReportedInPreviousVersions` | Reported in previous versions | `String` | `enum` | `KAV_ISS` |  | — | Да | Нет | `dictionary` |
| 466 | `reqSetRequestComment` | `KL.ReqSetRequestComment` | ReqSet request comment | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 467 | `requestToFixInPatch` | `KL.RequestToFixInPatch` | Request to fix in patch | `String` | `enum` | `REQ`, `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 468 | `requestType`, `requirementType` | `KL.RequestType` | Request Type | `String` | `enum` | `REQ`, `USR`, `MONO_FTR` |  | — | Да | Нет | `dictionary` |
| 469 | `requestedCertificationComment` | `KL.RequestedCertificationComment` | Requested Certification Comment | `PlainText` | `scalar` | `APP` |  | — | Нет | Нет | `text` |
| 470 | `requestedProducts` | `KL.RequestedProducts` | Requested Products | `String` | `scalar` | `CRT` |  | — | Нет | Нет | `string` |
| 471 | `requestedCertifications` | `KL.Requested_Certifications` | Requested Certifications | `PlainText` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `text` |
| 472 | `research` | `KL.Research` | Research | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 473 | `resolutionDaysRemaining` | `KL.ResolutionDaysRemaining` | Resolution Days Remaining | `Integer` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `number` |
| 474 | `resolutionHoursRemaining` | `KL.ResolutionHoursRemaining` | Resolution Hours Remaining | `Integer` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `number` |
| 475 | `resolveCount` | `KL.ResolveCount` | Resolve Count | `Integer` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `number` |
| 476 | `responseDaysRemaining` | `KL.ResponseDaysRemaining` | Response Days Remaining | `Integer` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `number` |
| 477 | `responseHoursRemaining` | `KL.ResponseHoursRemaining` | Response Hours Remaining | `Integer` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `number` |
| 478 | `responseOLACompliant` | `KL.ResponseOLACompliant` | Response OLA Compliant | `String` | `enum` | `KAV_ISS` |  | — | Да | Нет | `dictionary` |
| 479 | `restInternetAccess` | `KL.RestInternetAccess` | RestInternetAccess | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 480 | `returntoproduct` | `KL.Returntoproduct` | Return to product | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 481 | `riskComments` | `KL.RiskComments` | RiskComments | `HTML` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 482 | `riskAnalyst` | `KL.Risk_Analyst` | Risk Analyst | `String` | `user` | `PRL` |  | — | Нет | Нет | `user` |
| 483 | `rndManagement` | `KL.RnDManagement` | RnDManagement | `String` | `scalar` | `APP` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 484 | `roadMapBundle` | `KL.RoadMapBundle` | RoadMap Bundle | `String` | `enum` | `PRD`, `APP` |  | — | Да | Нет | `dictionary` |
| 485 | `roadMappptxorderENG` | `KL.RoadMappptxorderENG` | RoadMap pptx order ENG | `Integer` | `scalar` | `PRD`, `APP` |  | — | Нет | Нет | `number` |
| 486 | `roadMappptxorderRU` | `KL.RoadMappptxorderRU` | RoadMap pptx order RU | `Integer` | `scalar` | `PRD`, `APP` |  | — | Нет | Нет | `number` |
| 487 | `sdlCertificationLevel` | `KL.SDLCertificationLevel` | SDL Certification Level | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 488 | `sdlArtefacts` | `KL.SDL_Artefacts` | SDL Artefacts | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 489 | `sdlAuditStatus` | `KL.SDL_Audit_Status` | SDL Audit Status | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 490 | `sdlAuditor` | `KL.SDL_Auditor` | SDL Auditor | `String` | `enum` | `PRL` |  | — | Нет | Нет | `string` |
| 491 | `sdlMaturity` | `KL.SDL_Maturity` | SDL Maturity | `Double` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 492 | `srfId` | `KL.SRFID` | SRF ID | `PlainText` | `scalar` | `REQ`, `KAV_BUG`, `KAV_ISS`, `MONO_ISS` |  | — | Нет | Нет | `text` |
| 493 | `srfidEmpty` | `KL.SRFIDEmpty` | SRF ID Emtpy | `String` | `enum` | `KAV_BUG`, `KAV_ISS` |  | Флаг Yes/No (True/False), реализованный строкой → enum (правило 2). | Нет | Нет | `dictionary` |
| 494 | `srfIDFilledDate` | `KL.SRF_IDFilledDate` | SRF_ID Filled Date | `DateTime` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `dateTime` |
| 495 | `srsLink` | `KL.SRSLink` | SRS Link | `PlainText` | `scalar` | `PRL`, `REQ` |  | — | Нет | Нет | `text` |
| 496 | `srsLinks` | `KL.SRSLinks` | SRS Links | `HTML` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 497 | `srsStatus` | `KL.SRSStatus` | SRS Status | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 498 | `klSRSLink` | `KL.SRS_Link` | SRSLink | `HTML` | `scalar` | `REQ` |  | Отдельное от `KL.SRSLink` поле: код с пространством имён, иначе совпал бы с `srsLink`. | Нет | Нет | `text` |
| 499 | `saasIntegration` | `KL.SaasIntegration` | SaasIntegration | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 500 | `sandMStakeholders` | `KL.SandMStakeholders` | SandM Stakeholders | `HTML` | `scalar` | `MAJ`, `PRL`, `SRV` |  | — | Нет | Нет | `text` |
| 501 | `scaReqsExpectedDate` | `KL.Sca_Reqs_Expected_Date` | SCA Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 502 | `scopeApproved` | `KL.ScopeApproved` | Scope Approved | `String` | `enum` | `REQ`, `CHR` |  | — | Да | Нет | `dictionary` |
| 503 | `scrilPilotReqsExpectedDate` | `KL.ScrilPilot_Reqs_Expected_Date` | ScrilPilot Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 504 | `securityChampion` | `KL.SecurityChampion` | Security Champion | `String` | `user` | `APP`, `SRV` |  | — | Нет | Нет | `user` |
| 505 | `securityTestCases` | `KL.SecurityTestCases` | Security Test Cases | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 506 | `resultsOfSecurityTestsRuns` | `KL.SecurityTestRunResults` | Results of security tests runs | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 507 | `securityAnalysisStatus` | `KL.Security_Analysis_Status` | Security analysis status | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 508 | `securityTestResults` | `KL.Security_Test_Results` | Security Test Results | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 509 | `sendRequestDate` | `KL.SendRequestDate` | Send Request Date | `DateTime` | `scalar` | `APP` |  | — | Нет | Нет | `dateTime` |
| 510 | `serviceAreaPath` | `KL.ServiceAreaPath` | Service Area Path | `String` | `scalar` | `SRV` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 511 | `serviceInSSP` | `KL.ServiceInSSP` | Service name in SSP | `String` | `scalar` | `ALM_ISS` |  | — | Нет | Нет | `string` |
| 512 | `serviceTFSproject` | `KL.ServiceTFSproject` | Service TFS project | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 513 | `serviceTechTeam` | `KL.ServiceTech_Team` | ServiceTech Team | `String` | `scalar` | `SRV` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 514 | `serviceTechTeam2` | `KL.ServiceTech_Team2` | ServiceTech Team2 | `PlainText` | `scalar` | `SRV` |  | — | Нет | Нет | `text` |
| 515 | `serviceType` | `KL.ServiceType` | Service Type | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 516 | `serviceCategory` | `KL.Service_Category` | Service Category | `String` | `enum ⚠` | `SRV` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 517 | `serviceSeverityLevel` | `KL.Service_severity_level` | Service severity level | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 518 | `sharedReqsDeliveryType` | `KL.SharedReqsDeliveryType` | Shared Reqs delivery type | `String` | `enum` | `APP` |  | — | Да | Нет | `dictionary` |
| 519 | `sharedReqsDueDate` | `KL.SharedReqsDueDate` | Shared Reqs Due Date | `DateTime` | `scalar` | `PRL`, `APP`, `SRV` |  | — | Нет | Нет | `dateTime` |
| 520 | `sharedReqsStatus` | `KL.SharedReqsStatus` | Shared Reqs Status | `String` | `enum` | `PRL`, `SRV` | ⚠ | ⚠ Списки значений различаются по шаблонам: pr — «Approved», «Initial», «Not required», «Provided», «Send Request»; serv — «Approved», «Initial», «Not required», «Provided», «Requested», «Send Request». | Да | Нет | `dictionary` |
| 521 | `shortComment` | `KL.ShortComment` | Short Comment | `String` | `scalar` | `REQ` |  | — | Нет | Нет | `string` |
| 522 | `shortName` | `KL.ShortName` | Short Name | `String` | `scalar` | `PRD`, `MAJ`, `APP`, `SRV` |  | — | Нет | Нет | `string` |
| 523 | `silverPlannedDate` | `KL.SilverPlannedDate` | Silver Planned Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 524 | `silverReadyDate` | `KL.SilverReadyDate` | Silver Ready Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 525 | `silverSecurityComplianceStatus` | `KL.SilverSecurityComplianceStatus` | Silver Security Compliance Status | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 526 | `silverSecurityComplianceStatusDate` | `KL.SilverSecurityComplianceStatusDate` | Silver Security Compliance Status Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 527 | `silverReqsExpectedDate` | `KL.Silver_Reqs_Expected_Date` | Silver Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 528 | `sourceWorkItem` | `KL.SourceWorkItem` | Source Work Item | `Integer` | `scalar` | `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `KAV_ISS`, `USR`, `MONO_FTR` |  | Ссылка на рабочий элемент вне области синхронизации — переносится значением. | Нет | Нет | `number` |
| 529 | `sourceCode` | `KL.Source_code` | Source code | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 530 | `specialSupportSkills` | `KL.SpecialSupportSkills` | Special Support Skills | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 531 | `stabilityTestResults` | `KL.Stability_Test_Results` | Stability Test Results | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 532 | `stage` | `KL.Stage` | Stage | `String` | `enum` | `REQ`, `CHR` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_brq — 18 знач.; kav_request — 12 знач.. | Да | Нет | `dictionary` |
| 533 | `stageNumber` | `KL.Stage_Number` | Stage Number | `Integer` | `scalar` | `REQ`, `CHR` |  | — | Нет | Нет | `number` |
| 534 | `stakeholders` | `KL.Stakeholders` | Stakeholders | `String` | `scalar` | `MONO_FTR` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 535 | `staticAnalysis` | `KL.StaticAnalysis` | Static Analysis | `PlainText` | `scalar` | `SRV` |  | — | Нет | Нет | `text` |
| 536 | `stressTestResults` | `KL.Stress_Test_Results` | Stress Test Results | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 537 | `subCategory` | `KL.SubCategory` | SubCategory | `String` | `enum` | `ALM_ISS` |  | — | Да | Нет | `dictionary` |
| 538 | `subReason` | `KL.SubReason` | SubReason | `String` | `enum` | `KAV_ISS`, `MONO_ISS` |  | — | Да | Нет | `dictionary` |
| 539 | `subState` | `KL.SubState` | SubState | `String` | `enum` | `KAV_ISS`, `MONO_ISS` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_issue — «Analysis», «Blocked», «Development», «Done»; mono_issue — «Analysis», «Development», «Done». | Да | Нет | `dictionary` |
| 540 | `supportAfter2031Allowed` | `KL.SupportAfter2031Allowed` | Support After 2031 Allowed | `Boolean` | `scalar` | `APP` |  | TFS-тип Boolean — переносится значением, обратимая таблица не нужна. | Нет | Нет | `boolean` |
| 541 | `supportChannelType` | `KL.SupportChannelType` | Support Channel Type | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 542 | `supportWorkingDays` | `KL.SupportWorkingDays` | Support Working Days | `Integer` | `scalar` | `KAV_BUG`, `MONO_BUG` |  | — | Нет | Нет | `number` |
| 543 | `supportDatesApprovalState` | `KL.Support_Dates_Approval_State` | Support Dates Approval State | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 544 | `supportedOSVersions` | `KL.Supported_OSVersions` | Supported OS Versions | `PlainText` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `text` |
| 545 | `supporter` | `KL.Supporter` | Supporter | `String` | `user` | `KAV_ISS`, `MONO_ISS` |  | — | Нет | Нет | `user` |
| 546 | `syncedWorkItem` | `KL.SyncedWorkItem` | Synced WorkItem | `Integer` | `scalar` | `MST` |  | Ссылка на рабочий элемент вне области синхронизации — переносится значением. | Нет | Нет | `number` |
| 547 | `tfsIterationPath` | `KL.TFSIterationPath` | TFS Iteration Path | `String` | `scalar` | `PRL` |  | Строка с путём Area/Iteration — настроечный параметр процесса, не значение пространства/спринта задачи. | Нет | Нет | `string` |
| 548 | `tfsProjectForISYRisks` | `KL.TFSProjectForISYRisks` | TFS Project for ISY Risks | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 549 | `tfsProject` | `KL.TFS_Project` | TFS Project | `String` | `scalar` | `PRD` |  | — | Нет | Нет | `string` |
| 550 | `tlsLegacyReqsExpectedDate` | `KL.TLSLegacy_Reqs_Expected_Date` | TLSLegacy Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 551 | `trDate` | `KL.TRDate` | TR Date | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 552 | `trDateDeviation` | `KL.TRDateDeviation` | TR Date Deviation | `Integer` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 553 | `trDateIsConfirmedByProductManager` | `KL.TRDateIsConfirmedByProductManager` | TR Date is confirmed by Product Manager | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 554 | `trDateIsConfirmedByProjectManager` | `KL.TRDateIsConfirmedByProjectManager` | TR Date is confirmed by Project Manager | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 555 | `trDateState` | `KL.TRDateState` | TR Date State | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 556 | `tag` | `KL.Tag` | Tag | `String` | `scalar` | `REQ`, `CHR`, `KAV_BUG`, `ALM_ISS` |  | Техническая метка автоматизаций, не штатные теги TFS. | Нет | Нет | `string` |
| 557 | `target` | `KL.Target` | Target | `HTML` | `scalar` | `MST` |  | — | Нет | Нет | `text` |
| 558 | `team` | `KL.Team` | Team | `String` | `scalar` | `MONO_FTR` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 559 | `techInnovation` | `KL.TechInnovation` | Tech innovation | `String` | `enum` | `REQ`, `CHR` |  | — | Да | Нет | `dictionary` |
| 560 | `techInnovationDescription` | `KL.TechInnovationDescription` | TechInnovation description | `HTML` | `scalar` | `REQ`, `CHR` |  | — | Нет | Нет | `text` |
| 561 | `techSupportNeed` | `KL.TechSupportNeed` | Tech Support Need | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 562 | `techSupportType` | `KL.TechSupportType` | Tech Support Type | `String` | `enum ⚠` | `PRL` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |
| 563 | `technicalPartners` | `KL.TechnicalPartners` | Technical Partners | `String` | `scalar` | `CRT` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 564 | `technologicalCriticality` | `KL.TechnologicalCriticality` | Technological criticality | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 565 | `tempChangedBy` | `KL.TempChangedBy` | Temp changed by | `String` | `user` | `KAV_BUG`, `ALM_ISS`, `KAV_ISS` |  | В шаблоне COPY from field=System.AssignedTo — хранит человека. | Нет | Нет | `user` |
| 566 | `testCases` | `KL.TestCases` | Test Cases | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 567 | `testCompletionDate` | `KL.TestCompletionDate` | Test completion date | `DateTime` | `scalar` | `MST` |  | — | Нет | Нет | `dateTime` |
| 568 | `testDuration` | `KL.TestDuration` | Test Duration | `Integer` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 569 | `testEnvironments` | `KL.TestEnvironments` | Test environments | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 570 | `testManager` | `KL.TestManager` | Test Manager | `String` | `user` | `PRD`, `MAJ`, `PRL`, `APP`, `SRV` |  | — | Нет | Нет | `user` |
| 571 | `testPlanToRun` | `KL.TestPlantoRun` | Test Plan to Run | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 572 | `testRunResults` | `KL.TestRunResults` | Test Run Results | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 573 | `testStrategy` | `KL.TestStrategy` | Test Strategy | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 574 | `testHLE` | `KL.Test_HLE` | Test HLE | `Double` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 575 | `testCoverage` | `KL.Test_coverage` | Test coverage | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 576 | `testPlans` | `KL.Test_plans` | Test plans | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 577 | `tester` | `KL.Tester` | Tester | `String` | `user` | `PRL`, `REQ` |  | — | Нет | Нет | `user` |
| 578 | `testingUtils` | `KL.TestingUtils` | Testing utils | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 579 | `testingData` | `KL.Testingdata` | Testing data | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 580 | `threatModel` | `KL.ThreatModel` | Threat Model | `PlainText` | `scalar` | `PRL`, `SRV` |  | — | Нет | Нет | `text` |
| 581 | `topDepartments` | `KL.TopDepartments` | Top Departments | `String` | `scalar` | `SRV` |  | Группа/оргединица/список людей — $resolveUser неприменим. | Нет | Нет | `string` |
| 582 | `totalCompletedWork` | `KL.TotalCompletedWork` | Total Completed Work | `Double` | `scalar` | `USR`, `MONO_FTR` |  | — | Нет | Нет | `number` |
| 583 | `totalRemainingWork` | `KL.TotalRemainingWork` | Total Remaining Work | `Double` | `scalar` | `USR`, `MONO_FTR` |  | — | Нет | Нет | `number` |
| 584 | `totalHLE` | `KL.Total_HLE` | Total HLE | `Double` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 585 | `checklists` | `KL.TrChecklistItemsCollection` | TR Checklist Items Collection | `PlainText` | `scalar` | `PRL` |  | — | Нет | Да | — |
| 586 | `typeOfPreliminaryBuild` | `KL.Typeofpreliminary_build` | Typeofpreliminary build | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 587 | `uatDateConfirmation` | `KL.UATDateConfirmation` | UAT Date Confirmation | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 588 | `uatExpectedDate` | `KL.UATExpectedDate` | UAT Expected Date | `DateTime` | `scalar` | `REQ`, `CHR`, `KAV_ISS`, `MONO_FTR` |  | — | Нет | Нет | `dateTime` |
| 589 | `uatReadyDate` | `KL.UATReadyDate` | UAT Ready Date | `DateTime` | `scalar` | `REQ`, `CHR`, `KAV_ISS`, `MONO_FTR` |  | — | Нет | Нет | `dateTime` |
| 590 | `uatPlanningDate` | `KL.UAT_Planning_Date` | UAT Planning Date | `DateTime` | `scalar` | `PRL` |  | — | Нет | Нет | `dateTime` |
| 591 | `ux` | `KL.UX` | UX | `String` | `scalar` | `PRL`, `REQ` |  | По решению — обычная строка, не человек. | Нет | Нет | `string` |
| 592 | `undocumentedFeaturesReport` | `KL.UndocumentedFeaturesReport` | Undocumented Features Report | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 593 | `uniRepoPilotReqsExpectedDate` | `KL.UniRepoPilot_Reqs_Expected_Date` | UniRepoPilot Reqs Expected Date | `DateTime` | `scalar` | `SRV` |  | — | Нет | Нет | `dateTime` |
| 594 | `unlinkedForWorkingDays` | `KL.Unlinked_for_working_days` | Unlinked for(working days) | `Integer` | `scalar` | `PRL` |  | — | Нет | Нет | `number` |
| 595 | `upgradeConsistencyTestResults` | `KL.Upgrade_Consistency_Test_Results` | Upgrade Consistency Test Results | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 596 | `useDataForTFSItemsFrom` | `KL.UseDataForTFSItemsFrom` | Use Data for TFS items from | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 597 | `usePDK` | `KL.UsePDK` | Use PDK | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 598 | `usedRnDandITServices` | `KL.Used_RnD_and_IT_Services` | Used RnD and IT Services | `PlainText` | `scalar` | `APP` |  | — | Нет | Нет | `text` |
| 599 | `userBase` | `KL.UserBase` | User base | `String` | `enum` | `APP` |  | — | Да | Нет | `dictionary` |
| 600 | `userSecretStorage` | `KL.UserSecretStorage` | UserSecretStorage | `String` | `scalar` | `SRV` |  | — | Нет | Нет | `string` |
| 601 | `userVoiceFeatureDescription` | `KL.UserVoiceFeatureDescription` | UserVoice Description | `HTML` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 602 | `userVoiceFeatureId` | `KL.UserVoiceFeatureId` | User Voice Id | `Integer` | `scalar` | `REQ` |  | — | Нет | Нет | `number` |
| 603 | `userVoiceFeatureTitle` | `KL.UserVoiceFeatureTitle` | UserVoice Title | `String` | `scalar` | `REQ` |  | — | Нет | Нет | `string` |
| 604 | `usersCount` | `KL.UsersCount` | Users count | `Integer` | `scalar` | `REQ`, `KAV_BUG` |  | — | Нет | Нет | `number` |
| 605 | `uzDate` | `KL.UzDate` | Uzbekistan Date | `DateTime` | `scalar` | `PRL`, `APP` |  | — | Нет | Нет | `dateTime` |
| 606 | `version` | `KL.Version` | Version | `String` | `scalar` | `MAJ` |  | — | Нет | Нет | `string` |
| 607 | `versionNumber` | `KL.VersionNumber` | Version Number | `String` | `scalar` | `PRL` |  | — | Нет | Нет | `string` |
| 608 | `versionOfTheProductToWhichThePatch` | `KL.Versionoftheproducttowhichthepatch` | Version of the product to which the patch | `HTML` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 609 | `visibilityOnTheRoadmap` | `KL.Visibility_on_the_roadmap` | Visibility on the roadmap | `String` | `enum` | `REQ`, `CHR` |  | — | Да | Нет | `dictionary` |
| 610 | `vulnDeferredBugsQuery` | `KL.VulnDeferredBugsQuery` | VULN Deferred Bugs Query | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 611 | `vulnerabilityToBeFixed` | `KL.VulnerabilityQuery` | Vulnerability to be fixed | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 612 | `watcherItemsCollection` | `KL.WatcherItemsCollection` | Watcher Items Collection | `PlainText` | `scalar` | `PRL` |  | — | Нет | Нет | `text` |
| 613 | `wayForControlTheExecutionOfAcceptanceTests` | `KL.WayControlExecutionAcceptanceTests` | Way for control the execution of acceptance tests | `HTML` | `scalar` | `PRD` |  | — | Нет | Нет | `text` |
| 614 | `webInternalAccess` | `KL.WebInternalAccess` | WebInternalAccess | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 615 | `webInternetAccess` | `KL.WebInternetAccess` | WebInternetAccess | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 616 | `whatIsNotApplicable` | `KL.What_is_NOT_applicable` | What is NOT applicable | `PlainText` | `scalar` | `REQ`, `SRV` |  | — | Нет | Нет | `text` |
| 617 | `whatWasNotImplemented` | `KL.What_was_NOT_implemented` | What was NOT implemented | `PlainText` | `scalar` | `REQ` |  | — | Нет | Нет | `text` |
| 618 | `workItemMetaData` | `KL.WorkItemMetadata` | WorkItem Metadata | `String` | `scalar` | `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `KAV_ISS`, `MONO_ISS`, `USR`, `KAV_FTR`, `MONO_FTR` |  | — | Нет | Нет | `string` |
| 619 | `workItemTypeForISYRisks` | `KL.WorkItemTypeForISYRisks` | WorkItem type for ISY Risks | `String` | `enum` | `SRV` |  | — | Да | Нет | `dictionary` |
| 620 | `workaroundPresent` | `KL.WorkaroundPresent` | Workaround Present | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 621 | `workingDays` | `KL.WorkingDays` | Working Days | `Integer` | `scalar` | `MONO_BUG` |  | — | Нет | Нет | `number` |
| 622 | `workingDaysPrio` | `KL.WorkingDaysPrio` | Working Days Prio | `Integer` | `scalar` | `MONO_BUG` |  | — | Нет | Нет | `number` |
| 623 | `firstComplainTime` | `KL.ZUF.FirstComplainTime` | First Complain Time | `DateTime` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `dateTime` |
| 624 | `incidentCloseTime` | `KL.ZUF.IncidentCloseTime` | Incident Close Time | `DateTime` | `scalar` | `KAV_ISS` |  | — | Нет | Нет | `dateTime` |
| 625 | `itsKART` | `KL.itsKART` | Its KART | `String` | `enum` | `PRL` |  | — | Да | Нет | `dictionary` |
| 626 | `prewarningtime` | `KL.prewarningtime` | Pre-warning time | `Integer` | `scalar` | `SRV` |  | — | Нет | Нет | `number` |
| 627 | `foundIn` | `Microsoft.VSTS.Build.FoundIn` | Found In | `String` | `scalar` | `KAV_BUG`, `MONO_BUG`, `KAV_ISS`, `MONO_ISS` |  | — | Нет | Нет | `string` |
| 628 | `integrationBuild` | `Microsoft.VSTS.Build.IntegrationBuild` | Integration Build | `String` | `scalar` | `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `SRV` |  | — | Нет | Нет | `string` |
| 629 | `analysis` | `Microsoft.VSTS.CMMI.Analysis` | Analysis | `HTML` | `scalar` | `ALM_ISS`, `KAV_ISS` |  | — | Нет | Нет | `text` |
| 630 | `blocked` | `Microsoft.VSTS.CMMI.Blocked` | Blocked | `String` | `enum` | `REQ`, `KAV_TSK`, `CHR`, `KAV_BUG`, `CRT` |  | — | Да | Нет | `dictionary` |
| 631 | `comments` | `Microsoft.VSTS.CMMI.Comments` | Comments | `HTML` | `scalar` | `REQ` |  | — | Нет | Да | — |
| 632 | `committed` | `Microsoft.VSTS.CMMI.Committed` | Committed | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 633 | `correctiveActionActualResolution` | `Microsoft.VSTS.CMMI.CorrectiveActionActualResolution` | Corrective Action Actual Resolution | `HTML` | `scalar` | `ALM_ISS`, `KAV_ISS` |  | — | Нет | Нет | `text` |
| 634 | `correctiveActionPlan` | `Microsoft.VSTS.CMMI.CorrectiveActionPlan` | Corrective Action Plan | `HTML` | `scalar` | `ALM_ISS`, `KAV_ISS` |  | — | Нет | Нет | `text` |
| 635 | `escalate` | `Microsoft.VSTS.CMMI.Escalate` | Escalate | `String` | `enum` | `KAV_ISS` |  | — | Да | Нет | `dictionary` |
| 636 | `foundInEnvironment` | `Microsoft.VSTS.CMMI.FoundInEnvironment` | Found In Environment | `String` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `string` |
| 637 | `howFound` | `Microsoft.VSTS.CMMI.HowFound` | How Found | `String` | `enum` | `KAV_BUG`, `MONO_BUG` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_bug — без списка + GLOBALLIST How Found/How Found_KIS; mono_bug — без списка. | Да | Нет | `dictionary` |
| 638 | `impactAssessmentHTML` | `Microsoft.VSTS.CMMI.ImpactAssessmentHtml` | Impact Assessment HTML | `HTML` | `scalar` | `REQ`, `KAV_TSK` |  | — | Нет | Нет | `text` |
| 639 | `impactOnArchitecture` | `Microsoft.VSTS.CMMI.ImpactOnArchitecture` | Impact on Architecture | `HTML` | `scalar` | `REQ`, `CHR` |  | — | Нет | Нет | `text` |
| 640 | `impactOnDevelopment` | `Microsoft.VSTS.CMMI.ImpactOnDevelopment` | Impact on Development | `HTML` | `scalar` | `CHR` |  | — | Нет | Нет | `text` |
| 641 | `impactOnTechnicalPublications` | `Microsoft.VSTS.CMMI.ImpactOnTechnicalPublications` | Impact on Technical Publications | `HTML` | `scalar` | `CHR` |  | — | Нет | Нет | `text` |
| 642 | `impactOnTest` | `Microsoft.VSTS.CMMI.ImpactOnTest` | Impact on Test | `HTML` | `scalar` | `CHR` |  | — | Нет | Нет | `text` |
| 643 | `impactOnUserExperience` | `Microsoft.VSTS.CMMI.ImpactOnUserExperience` | Impact on User Experience | `HTML` | `scalar` | `CHR` |  | — | Нет | Нет | `text` |
| 644 | `justification` | `Microsoft.VSTS.CMMI.Justification` | Justification | `HTML` | `scalar` | `REQ`, `CHR` |  | — | Нет | Нет | `text` |
| 645 | `proposedFix` | `Microsoft.VSTS.CMMI.ProposedFix` | Proposed Fix | `HTML` | `scalar` | `KAV_BUG`, `KAV_ISS` |  | — | Нет | Нет | `text` |
| 646 | `requirementType` | `Microsoft.VSTS.CMMI.RequirementType` | Requirement Type | `String` | `enum` | `REQ`, `USR` |  | — | Да | Нет | `dictionary` |
| 647 | `requiresReview` | `Microsoft.VSTS.CMMI.RequiresReview` | Requires Review | `String` | `enum` | `KAV_TSK` |  | — | Да | Нет | `dictionary` |
| 648 | `requiresTest` | `Microsoft.VSTS.CMMI.RequiresTest` | Requires Test | `String` | `enum` | `KAV_TSK` |  | — | Да | Нет | `dictionary` |
| 649 | `rootCause` | `Microsoft.VSTS.CMMI.RootCause` | Root Cause | `String` | `enum` | `KAV_BUG` |  | — | Да | Нет | `dictionary` |
| 650 | `subjectMatterExpert1` | `Microsoft.VSTS.CMMI.SubjectMatterExpert1` | Subject Matter Expert 1 | `String` | `user` | `REQ` |  | — | Нет | Нет | `user` |
| 651 | `subjectMatterExpert2` | `Microsoft.VSTS.CMMI.SubjectMatterExpert2` | Subject Matter Expert 2 | `String` | `user` | `REQ` |  | — | Нет | Нет | `user` |
| 652 | `subjectMatterExpert3` | `Microsoft.VSTS.CMMI.SubjectMatterExpert3` | Subject Matter Expert 3 | `String` | `user` | `REQ` |  | — | Нет | Нет | `user` |
| 653 | `symptom` | `Microsoft.VSTS.CMMI.Symptom` | Symptom | `HTML` | `scalar` | `KAV_BUG` |  | — | Нет | Нет | `text` |
| 654 | `targetResolveDate` | `Microsoft.VSTS.CMMI.TargetResolveDate` | Target Resolve Date | `DateTime` | `scalar` | `ALM_ISS`, `KAV_ISS` |  | — | Нет | Нет | `dateTime` |
| 655 | `taskType` | `Microsoft.VSTS.CMMI.TaskType` | Task Type | `String` | `enum` | `KAV_TSK` |  | — | Да | Нет | `dictionary` |
| 656 | `userAcceptanceTest` | `Microsoft.VSTS.CMMI.UserAcceptanceTest` | User Acceptance Test | `String` | `enum` | `REQ` |  | — | Да | Нет | `dictionary` |
| 657 | `acceptanceCriteria` | `Microsoft.VSTS.Common.AcceptanceCriteria` | Acceptance Criteria | `HTML` | `scalar` | `USR` |  | — | Нет | Нет | `text` |
| 658 | `activatedBy` | `Microsoft.VSTS.Common.ActivatedBy` | Activated By | `String` | `user` | `PRD`, `MAJ`, `PRL`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `APP`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `CRT`, `SRV` |  | — | Нет | Нет | `user` |
| 659 | `activatedDate` | `Microsoft.VSTS.Common.ActivatedDate` | Activated Date | `DateTime` | `scalar` | `PRD`, `MAJ`, `PRL`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `APP`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `CRT`, `SRV` |  | — | Нет | Нет | `dateTime` |
| 660 | `activity` | `Microsoft.VSTS.Common.Activity` | Activity | `String` | `scalar` | `MONO_TSK`, `MONO_BUG`, `ALM_ISS`, `MONO_ISS`, `USR`, `SUP`, `MONO_FTR`, `SRV` |  | — | Нет | Нет | `string` |
| 661 | `backlogPriority` | `Microsoft.VSTS.Common.BacklogPriority` | Backlog Priority | `Double` | `scalar` | `MONO_FTR` |  | — | Нет | Нет | `number` |
| 662 | `businessValue` | `Microsoft.VSTS.Common.BusinessValue` | Business Value | `Integer` | `scalar` | `PRD`, `MAJ`, `APP`, `EPC`, `KAV_FTR`, `MONO_FTR`, `SRV` |  | — | Нет | Нет | `number` |
| 663 | `closedBy` | `Microsoft.VSTS.Common.ClosedBy` | Closed By | `String` | `user` | `PRD`, `MAJ`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `APP`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `CRT`, `SRV` |  | — | Нет | Нет | `user` |
| 664 | `closedDate` | `Microsoft.VSTS.Common.ClosedDate` | Closed Date | `DateTime` | `scalar` | `PRD`, `MAJ`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `APP`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `CRT`, `SRV` |  | — | Нет | Нет | `dateTime` |
| 665 | `discipline` | `Microsoft.VSTS.Common.Discipline` | Discipline | `String` | `enum` | `KAV_TSK`, `MONO_TSK`, `MONO_BUG`, `KAV_ISS`, `USR`, `SUP`, `CRT` | ⚠ | ⚠ Списки значений различаются по шаблонам: cert, kav_issue, mono_bug, mono_sdr, mono_task, mono_us — «Analysis», «Development», «Test», «User Education», «User Experience»; kav_task — без списка. | Да | Нет | `dictionary` |
| 666 | `priority` | `Microsoft.VSTS.Common.Priority` | Priority | `Integer` | `enum` | `MAJ`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `CRT`, `SRV` |  | — | Да | Да | — |
| 667 | `resolvedBy` | `Microsoft.VSTS.Common.ResolvedBy` | Resolved By | `String` | `user` | `PRD`, `MAJ`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `APP`, `USR`, `EPC`, `KAV_FTR`, `MONO_FTR`, `CRT` |  | — | Нет | Нет | `user` |
| 668 | `resolvedDate` | `Microsoft.VSTS.Common.ResolvedDate` | Resolved Date | `DateTime` | `scalar` | `PRD`, `MAJ`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `APP`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `CRT` |  | — | Нет | Нет | `dateTime` |
| 669 | `resolvedReason` | `Microsoft.VSTS.Common.ResolvedReason` | Resolved Reason | `String` | `enum` | `PRD`, `MAJ`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `APP`, `USR`, `EPC`, `KAV_FTR`, `MONO_FTR`, `CRT` | ⚠ | ⚠ Списки значений различаются по шаблонам: alm-support_issue, appl, cert, kav_brq, kav_feature, kav_issue, kav_request, kav_task, mj, mono_epic, mono_feature, mono_task, mono_us, pr_or_prog — без списка; kav_bug — «As Designed», «Cannot Reproduce», «Deferred», «Duplicate», «Fixed», «Obsolete»; mono_bug — 8 знач.. | Да | Нет | `dictionary` |
| 670 | `risk` | `Microsoft.VSTS.Common.Risk` | Risk | `String` | `enum` | `MAJ`, `USR`, `EPC`, `MONO_FTR` |  | — | Да | Нет | `dictionary` |
| 671 | `severity` | `Microsoft.VSTS.Common.Severity` | Severity | `String` | `enum` | `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS` | ⚠ | ⚠ Списки значений различаются по шаблонам: alm-support_issue — без списка; kav_bug, kav_issue, mono_bug — «1 - Critical», «2 - High», «3 - Medium», «4 - Low». | Да | Нет | `dictionary` |
| 672 | `rank` | `Microsoft.VSTS.Common.StackRank` | Stack Rank | `Double` | `scalar` | `PRD`, `MAJ`, `PRL`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `APP`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `CRT`, `SRV` |  | — | Нет | Да | — |
| 673 | `stateChangeDate` | `Microsoft.VSTS.Common.StateChangeDate` | State Change Date | `DateTime` | `scalar` | `PRD`, `MAJ`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `APP`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `CRT`, `SRV` |  | — | Нет | Нет | `dateTime` |
| 674 | `timeCriticality` | `Microsoft.VSTS.Common.TimeCriticality` | Time Criticality | `Double` | `scalar` | `EPC`, `MONO_FTR` |  | — | Нет | Нет | `number` |
| 675 | `triage` | `Microsoft.VSTS.Common.Triage` | Triage | `String` | `enum` | `REQ`, `KAV_TSK`, `CHR`, `KAV_BUG`, `KAV_ISS`, `KAV_FTR` | ⚠ | ⚠ Списки значений различаются по шаблонам: kav_brq, kav_bug, kav_feature, kav_request, kav_task — «Info Received», «More Info», «Pending», «Triaged»; kav_issue — «Info Received», «More Info», «More Info from Customer», «Pending», «Triaged». | Да | Нет | `dictionary` |
| 676 | `valueArea` | `Microsoft.VSTS.Common.ValueArea` | Value Area | `String` | `enum` | `PRD`, `MONO_TSK`, `MONO_BUG`, `MONO_ISS`, `APP`, `USR`, `EPC`, `MONO_FTR`, `SRV` | ⚠ | ⚠ Списки значений различаются по шаблонам: appl, pr_or_prog, serv — «Architectural», «Business»; mono_bug, mono_epic, mono_feature, mono_issue, mono_task, mono_us — без списка. | Да | Нет | `dictionary` |
| 677 | `dueDate` | `Microsoft.VSTS.Scheduling.DueDate` | Due Date | `DateTime` | `scalar` | `KAV_ISS`, `MONO_ISS`, `SUP` |  | — | Нет | Да | — |
| 678 | `estimation` | `Microsoft.VSTS.Scheduling.Effort` | Effort | `Double` | `scalar` | `PRD`, `APP`, `EPC`, `MONO_FTR`, `SRV` |  | — | Нет | Нет | `number` |
| 679 | `dueDate` | `Microsoft.VSTS.Scheduling.FinishDate` | Finish Date | `DateTime` | `scalar` | `PRL`, `REQ`, `KAV_TSK`, `MONO_TSK`, `USR`, `CRT`, `SRV` |  | — | Нет | Да | — |
| 680 | `estimation`, `originalEstimate` | `Microsoft.VSTS.Scheduling.OriginalEstimate` | Original Estimate | `Double` | `scalar` | `PRL`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `USR`, `SUP`, `MONO_FTR`, `CRT`, `SRV` |  | — | Нет | Нет | `number` |
| 681 | `workLogRemain` | `Microsoft.VSTS.Scheduling.RemainingWork` | Remaining Work | `Double` | `scalar` | `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `ALM_ISS`, `KAV_ISS`, `MONO_ISS`, `USR`, `SUP`, `MONO_FTR`, `CRT` |  | — | Нет | Да | — |
| 682 | `estimation`, `size` | `Microsoft.VSTS.Scheduling.Size` | Size | `Double` | `scalar` | `REQ`, `USR` |  | — | Нет | Нет | `number` |
| 683 | `startDate` | `Microsoft.VSTS.Scheduling.StartDate` | Start Date | `DateTime` | `scalar` | `REQ`, `KAV_TSK`, `MONO_TSK`, `USR`, `CRT`, `SRV` |  | — | Нет | Нет | `dateTime` |
| 684 | `estimation`, `storyPoints` | `Microsoft.VSTS.Scheduling.StoryPoints` | Story Points | `Double` | `scalar` | `MONO_TSK`, `MONO_BUG`, `ALM_ISS`, `USR` |  | — | Нет | Нет | `number` |
| 685 | `dueDate` | `Microsoft.VSTS.Scheduling.TargetDate` | Target Date | `DateTime` | `scalar` | `MAJ`, `EPC`, `KAV_FTR`, `MONO_FTR` |  | — | Нет | Да | — |
| 686 | `reproSteps` | `Microsoft.VSTS.TCM.ReproSteps` | Repro Steps | `HTML` | `scalar` | `KAV_BUG`, `MONO_BUG`, `KAV_ISS` |  | — | Нет | Нет | `text` |
| 687 | `systemInfo` | `Microsoft.VSTS.TCM.SystemInfo` | System Info | `HTML` | `scalar` | `KAV_BUG`, `MONO_BUG` |  | — | Нет | Нет | `text` |
| 688 | `area` | `System.AreaPath` | Area Path | `TreePath` | `enum+` | все 21 |  | TreePath → enumMap «Area Path → id пространства «Сферы»» (D44). | Да | Нет | `dictionary` |
| 689 | `assignee` | `System.AssignedTo` | Assigned To | `String` | `user` | все 21 |  | — | Нет | Да | — |
| 690 | `authorizedAs` | `System.AuthorizedAs` | Authorized As | `String` | `user` | все 21 |  | Учётная запись, от имени которой выполнена правка → $resolveUser. | Нет | Нет | `user` |
| 691 | `authorizedDate` | `System.AuthorizedDate` | Authorized Date | `DateTime` | `scalar` | все 21 |  | Служебная отметка TFS, но значение — обычная дата. | Нет | Нет | `dateTime` |
| 692 | `updatedBy`, `workItemChangedBy` | `System.ChangedBy` | Changed By | `String` | `user` | все 21 |  | — | Нет | Да | — |
| 693 | `updateDate`, `workItemChangedDate` | `System.ChangedDate` | Changed Date | `DateTime` | `scalar` | все 21 |  | — | Нет | Да | — |
| 694 | `createdBy` | `System.CreatedBy` | Created By | `String` | `user` | все 21 |  | — | Нет | Да | — |
| 695 | `createDate` | `System.CreatedDate` | Created Date | `DateTime` | `scalar` | все 21 |  | — | Нет | Да | — |
| 696 | `description` | `System.Description` | Description | `HTML` | `scalar` | все 21 |  | — | Нет | Да | — |
| 697 | `workItemId` | `System.Id` | ID | `Integer` | `scalar` | все 21 |  | Идентификатор рабочего элемента; переносится только на чтение (externalId пары). | Нет | Нет | `number` |
| 698 | `actualSprint` | `System.IterationPath` | Iteration Path | `TreePath` | `enum+` | все 21 |  | TreePath → enumMap «Iteration Path → id спринта «Сферы»» (D44). | Да | Да | — |
| 699 | `parent` | `System.Parent` | Parent | `Integer` | `link` | `PRD`, `MAJ`, `PRL`, `REQ`, `KAV_TSK`, `MONO_TSK`, `CHR`, `KAV_BUG`, `MONO_BUG`, `KAV_ISS`, `MONO_ISS`, `MST`, `APP`, `USR`, `EPC`, `SUP`, `KAV_FTR`, `MONO_FTR`, `CRT` |  | Единственная связь, обе стороны которой синхронизируются (D121: kind=link без targetEntityType). | Нет | Да | — |
| 700 | `reason` | `System.Reason` | Reason | `String` | `enum` | все 21 |  | — | Да | Нет | `dictionary` |
| 701 | `status` | `System.State` | State | `String` | `enum` | все 21 |  | ИСПРАВЛЕНО: код был `state`. Приёмник — рабочий статус `status` (строка 62 сводной таблицы), а не `state`: `state` — это `Draft`/`Normal`/`Archived`/`Deleted`, канал удаления коннектора «Сферы» (строка 594, `не синхронизируется`), и кода эта строка по правилу «учитываются только строки, которые поле синхронизируют» не даёт. Ключ таблицы — составной, «тип/статус» (TSP-4). | Да | Да | — |
| 702 | `label` | `System.Tags` | Tags | `PlainText` | `enum+` | все 21 |  | enum по решению docs/tfs-sfera-field-mapping.md (правило 2). | Нет | Да | — |
| 703 | `teamProject` | `System.TeamProject` | Team Project | `String` | `scalar` | все 21 |  | Имя TFS-проекта карточки. | Нет | Нет | `string` |
| 704 | `name` | `System.Title` | Title | `String` | `scalar` | все 21 |  | — | Нет | Да | — |
| 705 | `type` | `System.WorkItemType` | Work Item Type | `String` | `enum` | все 21 |  | — | Да | Да | — |
| 706 | `fastTrackState` | `UrbanTurtle.FastTrackState` | FastTrackState | `String` | `enum ⚠` | `REQ`, `KAV_TSK`, `CHR`, `KAV_BUG`, `KAV_ISS` |  | kind определён по названию: списка значений в шаблоне нет, сверить с allowedValues схемы TFS. | Нет | Нет | `dictionary` |

### Типы командного проекта `KAVKIS`

Замерено 2026-09-08 по шести карточкам проекта (изменение `tfs-sfera-kavkis-flow`,
задачи 1.1 и 1.2). **В конфигурацию потока эти значения не переносятся** (`TSK-3`):
документ несёт механизм перевода, а соответствия лежат в справочнике пары. Записаны
они потому, что каталог карточек в репозиторий не входит, и потому, что наполнять
справочник придётся именно этими левыми половинами.

**Статусы у пяти типов совпадают** — `Proposed`, `Active`, `Resolved`, `Closed`, —
а **причины перехода различаются по типам**, поэтому одинаковая статусная модель не
означает одинакового перечня значений `System.Reason`.

**У `KAV_BUG` секции `WORKFLOW` нет вовсе: ноль объявленных статусов, а не
«не разобрано».** Это единственная карточка каталога, устроенная так. Статусы этого
типа наблюдаются только против живой коллекции, и до тех пор наполнить ими справочник
нечем; на состав документа это не влияет.

#### `REQ` — «Требование» (`kav_brq.xml`)

**Статусы:** `Proposed`, `Active`, `Resolved`, `Closed`.

| Переход | Причины (`System.Reason`) |
| --- | --- |
| создание → `Proposed` | `New` |
| `Active` → `Closed` | `Abandoned`, `Out-of-scope`, `Split` |
| `Active` → `Proposed` | `Investigation Complete`, `Postponed` |
| `Active` → `Resolved` | `Code Complete and System Test Passed` |
| `Closed` → `Active` | `Closed in error`, `Reintroduced in Scope` |
| `Proposed` → `Active` | `Accepted`, `Investigate` |
| `Proposed` → `Closed` | `Rejected` |
| `Resolved` → `Active` | `Validation Test Failed` |
| `Resolved` → `Closed` | `Validation Test Passed` |

#### `CHR` — «Запрос на изменение» (`kav_request.xml`)

**Статусы:** `Proposed`, `Active`, `Resolved`, `Closed`.

| Переход | Причины (`System.Reason`) |
| --- | --- |
| создание → `Proposed` | `New` |
| `Active` → `Closed` | `Abandoned`, `Out-of-scope` |
| `Active` → `Proposed` | `Investigation Complete` |
| `Active` → `Resolved` | `Code Complete and System Tested` |
| `Closed` → `Active` | `Closed in error` |
| `Proposed` → `Active` | `Accepted`, `Investigate` |
| `Proposed` → `Closed` | `Rejected` |
| `Resolved` → `Active` | `Validation Test Failed` |
| `Resolved` → `Closed` | `Validation Test Passed` |

#### `KAV_TSK` — «Задача» (`kav_task.xml`)

**Статусы:** `Proposed`, `Active`, `Resolved`, `Closed`.

| Переход | Причины (`System.Reason`) |
| --- | --- |
| создание → `Proposed` | `New` |
| `Active` → `Closed` | `Cancelled`, `Complete and Does Not Require Review/Test`, `Cut`, `Deferred`, `Overtaken by events` |
| `Active` → `Proposed` | `Investigation Complete` |
| `Active` → `Resolved` | `Complete and Requires Review/Test` |
| `Closed` → `Active` | `Closed in error`, `Reactivated` |
| `Proposed` → `Active` | `Accepted`, `Investigate` |
| `Proposed` → `Closed` | `Rejected` |
| `Resolved` → `Active` | `Review/Test Failed` |
| `Resolved` → `Closed` | `Review/Test Passed` |

#### `KAV_ISS` — «Проблема» (`kav_issue.xml`)

**Статусы:** `Proposed`, `Active`, `Resolved`, `Closed`.

| Переход | Причины (`System.Reason`) |
| --- | --- |
| создание → `Proposed` | `New` |
| `Active` → `Closed` | `Overtaken by events` |
| `Active` → `Proposed` | `Investigation Complete` |
| `Active` → `Resolved` | `Resolved` |
| `Closed` → `Active` | `Closed in error`, `Re-occurred`, `Re-opened` |
| `Proposed` → `Active` | `Accepted`, `Investigate` |
| `Proposed` → `Closed` | `Rejected (not an issue)` |
| `Resolved` → `Active` | `Rework` |
| `Resolved` → `Closed` | `Resolution Verified and Accepted` |

#### `KAV_FTR` — «Функция» (`kav_feature.xml`)

**Статусы:** `Proposed`, `Active`, `Resolved`, `Closed`.

| Переход | Причины (`System.Reason`) |
| --- | --- |
| создание → `Proposed` | `New` |
| `Active` → `Closed` | `Abandoned`, `Out-of-scope`, `Split` |
| `Active` → `Proposed` | `Investigation Complete`, `Postponed` |
| `Active` → `Resolved` | `Requirements complete` |
| `Closed` → `Active` | `Closed in error`, `Reintroduced in Scope` |
| `Proposed` → `Active` | `Accepted`, `Investigate` |
| `Proposed` → `Closed` | `Rejected` |
| `Resolved` → `Active` | `Acceptance tests fail` |
| `Resolved` → `Closed` | `Acceptance tests pass` |

#### `KAV_BUG` — «Дефект» (`kav_bug.xml`)

Секции `WORKFLOW` нет: статусов не объявлено ни одного, переходов — тоже.

### Тип командного проекта `ALM-Support`

Замерено 2026-09-09 по единственной карточке проекта (изменение `tfs-sfera-alm-flow`,
задачи 1.1 и 1.4). **В конфигурацию потока эти значения не переносятся** — ровно как
у трёх соседних проектов: документ несёт механизм перевода, а соответствия лежат
в справочнике пары (D136). Записаны они потому, что каталог карточек в репозиторий
не входит, и потому, что наполнять справочник придётся именно этими левыми половинами.

#### `ALM_ISS` — «Проблема» (`alm-support_issue.xml`)

**Статусы — четыре:** `Proposed`, `Active`, `Resolved`, `Closed`. Создание —
`"" → Proposed` с единственной причиной `New`.

**Снятого статуса у типа нет.** Это замер, а не умолчание, и из него следует, что правила
пропуска на снятую запись у потока этого проекта не будет вовсе: написанное на статус,
которого карточка не объявляет, оно не сработало бы никогда, выглядя работающим.

| Переход | Причина по умолчанию | Прочие причины |
| --- | --- | --- |
| создание → `Proposed` | `New` | — |
| `Proposed` → `Active` | `Accepted` | `Investigate`, `Approved`, `Deployment completed`, `Download pages posted` |
| `Proposed` → `Closed` | `Overtaken by events` | `Rejected (not an issue)` |
| `Active` → `Proposed` | `Investigation Complete` | — |
| `Active` → `Resolved` | `Resolved` | `Publication completed` |
| `Active` → `Closed` | `Overtaken by events` | `Rejected` |
| `Resolved` → `Active` | `Rework` | — |
| `Resolved` → `Closed` | `Resolution Verified and Accepted` | `Publication finished` |
| `Closed` → `Active` | `Closed in error` | `Re-occurred`, `Re-opened` |

**Причины — восемнадцать**, объединением по переходам: `Accepted`, `Approved`,
`Closed in error`, `Deployment completed`, `Download pages posted`, `Investigate`,
`Investigation Complete`, `New`, `Overtaken by events`, `Publication completed`,
`Publication finished`, `Re-occurred`, `Re-opened`, `Rejected`, `Rejected (not an issue)`,
`Resolution Verified and Accepted`, `Resolved`, `Rework`. Четыре из них — `Approved`,
`Deployment completed`, `Download pages posted`, `Publication completed` — не объявляет
ни одна карточка соседних проектов: перечень причин принадлежит типу, а не имени типа.

**Обязательные поля:** `System.Title`, `KL.Originator` и `Microsoft.VSTS.Common.Priority`
всегда; в `Active` — `System.AssignedTo`, `ActivatedDate`, `ActivatedBy`;
в `Resolved` — `ResolvedDate`, `ResolvedBy`. В `Proposed` и `Closed` карточка правил
на поля не объявляет вовсе.

**`Microsoft.VSTS.Common.Priority` — четыре значения** `1`…`4` с умолчанием `3`, которое
семь правил `WHEN` переопределяют по категории обращения (`2` для срочных, `4` для
консультаций). ⚠ Одно из этих правил написано на категорию `Reset password`, которой
в списке значений `KL.IncidentCategory` нет: либо выгрузка неполна, либо правило пережило
правку списка. Для наполнения справочника это значит, что перечень категорий брать
из правил нельзя — только из списков значений.

**`Microsoft.VSTS.Scheduling.StoryPoints` заполняется карточкой из `Severity`** —
четыре правила `COPY` переводят `1 - Critical`…`4 - Low` в `1`…`4`. Поле не пустует
и не вводится человеком; на состав документа это не влияет.

**Перечни значений карточки:** `KL.IssueType` — `Bug`, `Incident`, `RFC`, `SR`,
`Service Request`; `KL.IncidentSource` — четырнадцать значений; `KL.IncidentCategory` —
**44 значения**, объединение пятнадцати условных списков по значению `KL.IncidentSource`;
`KL.SubCategory` — десять, объединение двух таких же списков; `Microsoft.VSTS.Common.Activity`
— шесть (`SUGGESTEDVALUES`, то есть список не закрыт); `KL.OwnerGroup` — пять, и это поле
**в реестр не входит** (группа, а не пользователь, решение 8).

⚠ **Условные списки `KL.IncidentCategory` расходятся со списком значений
`KL.IncidentSource` в обе стороны:** список объявлен для источника `CodeCollaborator`,
которого среди четырнадцати значений источника нет, и не объявлен для `EA`, который там
есть. Подлежит проверке против живой коллекции вместе с остальными `ЖП`.

**Четыре кода вида `enum` карточка списком значений не снабжает вовсе** — `KL.Product`,
`Microsoft.VSTS.Common.Severity`, `Microsoft.VSTS.Common.ResolvedReason`
и `KL.RND.LocalizationLanguage`. Сказать по карточке о них нечего: их значения видны
только против живой установки.

**Списки этого типа и списки соседних карточек имени `Issue` не пересекаются.**
`ALM_ISS`, `KAV_ISS` и `MONO_ISS` — три карточки одного нативного имени типа `Issue`,
поэтому составной ключ «тип/значение» их не разделяет и строка справочника у них общая
(TSA-4). Из шести кодов, по которым раздел «Расхождения между карточками» отмечает
расхождение состава, списки объявлены с обеих сторон у двух — и оба пересечения **пусты**:

| код | `ALM-Support` | `KAVKIS` / `Monorepo` | пересечение |
| --- | ---: | ---: | --- |
| `incidentCategory` (`KL.IncidentCategory`) | 44 значения | 9 значений | пусто |
| `issueType` (`KL.IssueType`) | 5 значений | 9 значений глобального списка `Issue Type` | пусто |

У остальных четырёх — `product`, `severity`, `localizationLanguage`, `resolvedReason` —
карточка `ALM-Support` списка не объявляет, и сравнивать нечего.

**Замерена при этом только одна из трёх уникальностей справочника.** `V23` держит в пределах
адреса три уникальных индекса: по нативной половине каждой из сторон и по каноническому
значению. Пустые пересечения выше — про нативные половины TFS; про третий индекс они
не говорят. Под адресом (`msTfs`+`sferaTasks`, `incidentCategory`) лежат до 53 нативных
значений трёх карточек имени `Issue` — 44 этой и 9 соседних, — и каждому нужна **своя**
каноническая половина: два значения, означающие для «Сферы» одну категорию, в справочник
не лягут вовсе, `enum_dictionary_by_canon_value` откажет второй строке. Это не молчаливое
расхождение, а отказ на наполнении, и обнаружится он тогда, когда справочник начнут
заполнять.

**Это замер сегодняшних карточек, а не гарантия.** Значение, заведённое в `ALM-Support`
завтра и совпавшее написанием с чужим, попадёт в чужую строку молча. Признаком командного
проекта в ключе это не чинится: форма ключа принадлежит паре коннекторов и меняется
во всех её потоках сразу и до наполнения справочника (TSMR-6.3, TSK-7.2, D138).

## Поля только на чтение (readOnly)

Эти поля в [docs/tfs-sfera-field-mapping.md](tfs-sfera-field-mapping.md) помечены `readOnly`:
значение входит в канон, но обратно не пишется (D105/D118) — его проставляет система-приёмник.
Из основной таблицы они вынесены сюда и в сводках выше не учитываются. `kind` указан
по маппингу (`scalar`); в основном реестре у них ранее стояло `—`. Колонка
«Код «Сферы.Задач»» заполняется по тем же правилам, что и в основной таблице,
колонка «Системное в Sfera» — тоже: ни один из трёх кодов доски среди 45 системных
атрибутов «Сферы» не встречается. Раз все три несистемные, у всех трёх заполнена
и колонка «Тип поля в Sfera» — по тем же правилам: `Boolean` → `boolean`,
`String` при `kind: scalar` → `string`. Заводить их в «Сфере» всё же нужно, несмотря
на `readOnly`: значение входит в канон и его пишет система-приёмник, а не поток.

| Код «Сферы.Задач» | Поле TFS (`refname`) | Название | Тип TFS | `kind` | Типы задач | Комментарий | Системное в Sfera | Тип поля в Sfera |
| --- | --- | --- | --- | --- | --- | --- | :---: | :---: |
| `boardColumn` | `System.BoardColumn` | Board Column | `String` | `scalar` | все 21 | Проставляется системой-приёмником: в канон входит, обратно не пишется. | Нет | `string` |
| `boardColumnDone` | `System.BoardColumnDone` | Board Column Done | `Boolean` | `scalar` | все 21 | Проставляется системой-приёмником: в канон входит, обратно не пишется. TFS-тип Boolean — переносится значением, обратимая таблица не нужна. | Нет | `boolean` |
| `boardLane` | `System.BoardLane` | Board Lane | `String` | `scalar` | все 21 | Проставляется системой-приёмником: в канон входит, обратно не пишется. | Нет | `string` |

Остальные 15 полей, помеченных в маппинге `readOnly` (`System.CreatedBy`/`CreatedDate`,
`System.ChangedBy`/`ChangedDate`, `System.AuthorizedAs`/`AuthorizedDate`, `System.Id`,
`System.TeamProject`, `Microsoft.VSTS.Common.ActivatedBy`/`ActivatedDate`, `ClosedBy`/`ClosedDate`,
`ResolvedBy`/`ResolvedDate`, `StateChangeDate`), остаются в основном реестре: их `kind`
там и так соответствует маппингу.
