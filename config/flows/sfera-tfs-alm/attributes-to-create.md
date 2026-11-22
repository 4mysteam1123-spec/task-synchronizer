# Атрибуты «Сферы.Задач», которых нет: что предстоит завести

Поток `sfera-tfs-alm` объявляет **все** поля единственного типа проекта `ALM-Support`,
включая те, чьего атрибута в «Сфере.Задачах» не существует вовсе (TSP-20, D-P10, наследуется
через TSA-1). Их код [реестр полей](../../../docs/tfs-workitem-field-registry.md)
**сформировал** из ссылочного имени TFS механическим правилом, а не взял из
[сводной таблицы](../../../docs/tfs-sfera-field-mapping.md), — и это ровно тот признак,
по которому строка попала в перечень ниже.

**Зачем перечень.** «Сфера» отвечает `400` на атрибут, которого не знает; отказ не транзиентен
и роняет **создание записи целиком**, а не одно поле, и повторяется на каждом такте. Проверить
состав атрибутов заранее платформа не может — схем внешних систем она не читает (D9 и D10
сняты). Поэтому первый прогон против настоящей «Сферы» — **проход обнаружения**, а не включение
потока: его исход — этот перечень, сокращённый до пустого.

**Как перечень получен, чтобы его можно было пересобрать.** Взяты строки реестра, применимые
к карточке `ALM_ISS`; из них оставлены те, чьего кода нет в колонке
«Код атрибута «Сферы.Задач»» сводной таблицы. Сводная таблица источником **состава** не
является (TSP-2) и здесь им не служит: она отвечает на другой вопрос — какие атрибуты
«Сферы» существуют.

**Перечень короткий не потому, что поток маленький.** Из 60 его кодов сводная таблица
называет 48: этот командный проект описан в ней полнее прочих. Числа `12` и `60` связаны
только через сводную таблицу, и повторять первое из второго нельзя.

**Строк — 12.**

**«Тип поля в Sfera»** — тип, которым атрибут предстоит завести; `—` означает, что реестр
относит код к системным атрибутам «Сферы», то есть заводить его не нужно.

| Код атрибута | Поле TFS (`refname`) | Название | `kind` | Тип поля в Sfera |
| --- | --- | --- | --- | :---: |
| `analysis` | `Microsoft.VSTS.CMMI.Analysis` | Analysis | `scalar` | `text` |
| `correctiveActionActualResolution` | `Microsoft.VSTS.CMMI.CorrectiveActionActualResolution` | Corrective Action Actual Resolution | `scalar` | `text` |
| `correctiveActionPlan` | `Microsoft.VSTS.CMMI.CorrectiveActionPlan` | Corrective Action Plan | `scalar` | `text` |
| `incidentDuration` | `KL.IncidentDuration` | Incident Duration | `scalar` | `number` |
| `incidentSource` | `KL.IncidentSource` | Incident Source | `enum` | `dictionary` |
| `itsIncident` | `KL.ItsIncident` | Is Incident | `scalar` | `boolean` |
| `itsRFC` | `KL.ItsRFC` | Is RFC | `scalar` | `boolean` |
| `localizationLanguage` | `KL.RND.LocalizationLanguage` | Localization language | `enum` | `dictionary` |
| `serviceInSSP` | `KL.ServiceInSSP` | Service name in SSP | `scalar` | `string` |
| `subCategory` | `KL.SubCategory` | SubCategory | `enum` | `dictionary` |
| `targetResolveDate` | `Microsoft.VSTS.CMMI.TargetResolveDate` | Target Resolve Date | `scalar` | `dateTime` |
| `tempChangedBy` | `KL.TempChangedBy` | Temp changed by | `user` | `user` |
