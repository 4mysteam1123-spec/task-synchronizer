# Атрибуты «Сферы.Задач», которых нет: что предстоит завести

Поток `flow-example` — образец, а не боевой поток: он описывает **один гипотетический тип**
рабочего элемента TFS, который несёт все нужные примеру вариации полей. Системные поля обеих
систем в нём настоящие и полные; пользовательские — по одному на каждый тип поля «Сферы» из
[реестра полей](../../../docs/tfs-workitem-field-registry.md) и по одному на каждую конструкцию
отображения, и названы так, чтобы из кода было видно, что именно покрыто.

**Зачем перечень.** «Сфера» отвечает `400` на атрибут, которого не знает; отказ не транзиентен
и роняет **создание записи целиком**, а не одно поле, и повторяется на каждом такте. Проверить
состав атрибутов заранее платформа не может — схем внешних систем она не читает (D9 и D10
сняты).

Состав стенда снят с `http://localhost:8000` 2026-09-11 (`/api/v1/system-fields`,
`/api/v1/custom-fields`): 45 системных полей и 18 пользовательских. Строки ниже — коды
документа, которым на этом стенде не соответствует ни системное поле, ни заведённый
пользовательский атрибут.

**Строк — 16.** Колонка «Тип поля в Sfera» — из реестра полей; «Множ.» — нужен ли атрибуту
признак множественности.

| Код атрибута | Поле TFS (`refname`) | Тип поля в Sfera | Множ. | `kind` |
| --- | --- | :---: | :---: | :---: |
| `conditionalField` | `Example.ConditionalPrimary`, `Example.ConditionalFallback` | `string` | нет | `scalar` |
| `constantField` | `System.Id` | `string` | нет | `scalar` |
| `multipleDateTimeField` | `Example.MultipleDateTime` | `dateTime` | да | `scalar` |
| `multipleDictionaryField` | `Example.MultipleDictionary` | `dictionary` | да | `scalar` |
| `multipleNumberField` | `Example.MultipleNumber` | `number` | да | `scalar` |
| `multipleStringField` | `Example.MultipleString` | `string` | да | `scalar` |
| `multipleUserField` | `Example.MultipleUser` | `user` | да | `scalar` |
| `readOnlyField` | `Example.ReadOnly` | `string` | нет | `scalar` |
| `reason` | `System.WorkItemType`, `System.Reason` | `dictionary` | нет | `scalar` |
| `simpleBooleanField` | `Example.SimpleBoolean` | `boolean` | нет | `scalar` |
| `simpleDateTimeField` | `Example.SimpleDateTime` | `dateTime` | нет | `scalar` |
| `simpleDictionaryField` | `Example.SimpleDictionary` | `dictionary` | нет | `scalar` |
| `simpleNumberField` | `Example.SimpleNumber` | `number` | нет | `scalar` |
| `simpleStringField` | `Example.SimpleString` | `string` | нет | `scalar` |
| `simpleTextField` | `Example.SimpleText` | `text` | нет | `scalar` |
| `simpleUserField` | `Example.SimpleUser` | `user` | нет | `user` |

## Что заводить не нужно

**Три пользовательских атрибута стенда уже есть** — `area`, `status`, `workItemId`. Документ
читает и пишет их под теми же кодами. Они названы не «говорящим» именем намеренно: каждый несёт
значение **системного** поля TFS (`System.AreaPath`, `System.State`, `System.Id`), и имя должно
говорить об этом, а не о том, какой тип поля он иллюстрирует.

**`multipleLinkField` — не пользовательский атрибут.** `System.LinkTypes.Related` в «Сфере» —
системное поле `relations`, в котором связь несёт свой тип; заводить под него атрибут нечего.

**Все 45 системных полей «Сферы»** адресуются напрямую — из них 38 объявлены, семь не объявлены
вовсе (пять — affordance интерфейса, `accessTeams` и `accessUsers` стенд не принимает, см. [README](README.md)).

**26 канонических полей объявлены только на стороне TFS** и в «Сфере» дома не имеют: ни одна
принимающая сторона не объявляет для них `write`, поэтому в трёхстороннее сравнение они не
входят (APL-1.5). Тринадцать из них — ровно те, что реестр исключает решениями 14 и 15.
