## 1. Названный отказ создания в контракте

- [x] 1.1 Добавить `CreateRefusedException extends ConnectorException` в `core/.../connector/` с javadoc, говорящим, что это утверждение «запрос не принят, ничего не записано», делает его только коннектор, и что неназванный отказ из `create` читается как «могло быть создано» (`CONN-26`, D149); проверка — компиляция и javadoc рядом с `TargetMissingException`
- [x] 1.2 Проверка набора `ConnectorContractTestSuite` на `CONN-26.1`: `create` по невалидному черновику поднимает названный отказ создания, а не транзиентный и не общий; оформлена проверкой, а не точкой объявления (`CONN-20`); проверка — набор проходит на `InMemoryConnector` после правки фикстуры и падает на фикстуре, бросающей обычный `ConnectorException`
- [x] 1.3 Фикстура `InMemoryConnector` в `core` отвечает на создание, которое ей велено отвергнуть, названным отказом; проверка — тесты `core` зелёные

## 2. Коннекторы

- [x] 2.1 `SferaTasksConnector.create`: `400` на `POST /api/v1/entities` → `CreateRefusedException`; ответ `2xx` без номера остаётся обычным `ConnectorException` (`SFERA-23`); текст ответа только в сообщении исключения. Проверка — тесты на записанных `recorded/write/create-without-area-400.json`, `create-without-priority-400.json`, `create-without-type-400.json`, `create-name-and-type-only-400.json`, `create-unknown-field-400.json` (все пять дают названный отказ) и на ответе без номера (обычный отказ)
- [x] 2.2 `MsTfsConnector.create`: отсутствующий тип или проект в черновике и пустой документ → `CreateRefusedException` без отправки запроса; отказ TFS по правилам типа (`TFS-8.3`) → `CreateRefusedException`, называющий поля (`TFS-24`). Проверка — юнит-тесты на три отказа до отправки (запросов на проводе ноль) и на фикстуре отказа `400`
- [x] 2.3 README `ms-tfs`: классификация отказа создания — в столбце «списано с документации», запись реального отказа — в долгах модуля; README `sfera-tasks`: отказ создания измерен, указаны файлы записей. Проверка — разделы README
- [x] 2.4 Оба модуля проходят новую проверку набора (1.2); проверка — `./gradlew :connectors:sfera-tasks:test :connectors:ms-tfs:test`

## 3. Схема и жизненный цикл пары

- [x] 3.1 Миграция следующей свободной версии на момент реализации: `entity_pair.create_refused_at timestamptz null` и пересоздание `sync_incident_classifier_is_known` полным литеральным списком с `CREATE_REFUSED`; перегенерировать jOOQ (`./gradlew :core:generateJooq`). Проверка — `FlywayBaselineMigrationTest` и компиляция `core`
- [x] 3.2 `IncidentClassifier.CREATE_REFUSED` с допустимыми полями детали: сторона, тип отказа, сообщение (`OPS-25`); свойство `retryable()`, `false` у `CREATE_UNCONFIRMED` (`OPS-26`). Проверка — тест словаря сверяет перечисление с литеральным списком миграции
- [x] 3.3 `PairLifecycle.refuseCreation(dsl, pairId, now)`: `PENDING → ERROR` и отметка одним `update`; `forgetRefusal` для `PAIR-25.4`; `EntityPairRepository.recordCounterpart` очищает отметку в том же `update` (`PAIR-25.3`); `retry` отметку сохраняет (`PAIR-25.2`). Проверка — тесты на четыре сценария `PAIR-25`
- [x] 3.4 `EntityPairRepository.refusedAwaitingCreation(flowId, selection, limit)`: `PENDING ∧ create_refused_at is not null ∧ двойник null`, по возрастанию отметки. Проверка — тест репозитория на Testcontainers, пара без отметки не выбирается (`IL-21.4`)
- [x] 3.5 Проверка по дереву исходников: колонку `CREATE_REFUSED_AT` пишет только `EntityPairRepository`, а метод, который её ставит, вызывает только `PairLifecycle` (по образцу `FlowStateHasOneWriterTest`); проверка — тест зелёный и краснеет на пробной записи из другого класса

## 4. Граница пути создания

- [x] 4.1 `LoadMatcher.createCounterpart`: ловить `CreateRefused`/`FieldRefused`/`PermissionDenied` и в одной транзакции делать `refuseCreation` и поднимать инцидент на паре (`CREATE_REFUSED` с `errorType`, `FIELD_MISSING` с `nativeField`, `PERMISSION_DENIED`), без текста внешнего отказа в детали; пакет продолжается (`IL-8.5`). Текст отказа — в журнал уровня `WARN` без тела ответа. Проверка — тест: курсор уходит дальше, пара в `ERROR` с отметкой, одна строка инцидента, `CREATE_UNCONFIRMED` не поднят
- [x] 4.2 `CredentialRefusedException` на `create`: освободить резервирование и бросить дальше (`IL-8.6`). Проверка — тест: пары нет, инцидент уровня потока подан декоратором
- [x] 4.3 Неназванный отказ на `create` ведёт себя как сегодня (`IL-8.2`). Проверка — существующие тесты `CounterpartCreationTest`/`LoadMatcherTest` зелёные, плюс тест на ответ «принято без номера»
- [x] 4.4 Такт опроса: отказ создания записи без пары не останавливает единицу опроса (`IL-8.7`). Проверка — тест в `PollCycleCreatesThroughInitialLoadTest`: следующая запись той же единицы обработана, вотермарка сдвинута
- [x] 4.5 Детали инцидентов проходят проверку отпечатка: сорок отказов одного типа с разными текстами — одна строка причины на сорок пар (`OPS-25.2`). Проверка — тест: отпечатки сорока деталей совпадают (порог и `v_incidents_by_cause` группируют по отпечатку)

## 5. Проход повторного создания

- [x] 5.1 `LoadMatcher.retryRefused(...)`: адресный `get` источника; пусто — `releaseReservation` (`IL-21.3`, `PAIR-23.3`); `TargetMissingException` — пара остаётся, `WARN`; найдено — правила пропуска, затем `createCounterpart` + `finish` с существующей парой; неназванный исход — `forgetRefusal` и `CREATE_UNCONFIRMED` (`IL-21`, `PAIR-25.4`). Проверка — тесты на `IL-21.1`–`IL-21.4`
- [x] 5.2 `InitialLoadBatchHandler` вызывает проход рядом с проходом возобновления, в бюджете сущностей и до дедлайна (`IL-6.4`); закрытие инцидентов открывается после применения решений (OPS-9.4). Проверка — тест: `CREATE_REFUSED` закрыт тем пакетом, что создал двойника (`IL-21.1`); бюджет исчерпан — остаток берётся следующим пакетом
- [x] 5.3 Связи на отказанную запись: после создания двойника проходом неистёкшие ожидания завершаются (`IL-21`). Проверка — тест с дочерней записью, отложенной на отказанного родителя
- [x] 5.4 Замечания ревью PR #101: названные отказы ловятся только пока двойник не записан — отказ реплея после `create` идёт дальше как был (D86); `CREATE_UNCONFIRMED` не поднимается по помеченной паре; нечитаемая пара не засчитывается в бюджет и уходит в конец выборки (`V39`, `IL-21.5`). Проверка — тесты в `CreateRefusalBoundaryTest` и `RefusedCreationRetryTest`

## 6. Решения оператора

- [x] 6.1 `ConsoleService.decide`: `RETRY_CAUSE` по классификатору с `retryable() == false` → `RetryNotApplicableException`, `ApiErrors` отдаёт `409` с `reason`; строка `resolution` не пишется (`OPS-26.1`). Проверка — тест API
- [x] 6.2 `SyncIncidentRepository.openRaisedUnderAnotherVersion` исключает неповторяемые классификаторы в самом запросе (`OPS-26.2`). Проверка — тест: `CREATE_UNCONFIRMED` под прежней версией не предложен и не помечен
- [x] 6.3 Чтение инцидента для экрана несёт `retryable`; оболочка показывает действие повтора по нему, а не по своему списку. Проверка — тест API и тест в `BrowserlessShell` (кнопки нет у `CREATE_UNCONFIRMED`, есть у `CREATE_REFUSED`)
- [x] 6.4 `RETRY_CAUSE` по `CREATE_REFUSED` возвращает пару в `PENDING` с отметкой (`OPS-26.3`). Проверка — тест `StoredIncidentReview`

## 7. Сквозная проверка

- [x] 7.1 Сквозной тест в `app/src/test` по сценарию issue #85: справочник пуст → `create` отвергнут (`400` из WireMock) → `CREATE_REFUSED` на паре → справочник заполнен → `RETRY_CAUSE` через HTTP → пара в `SYNCED`, инцидент закрыт. Проверка — тест зелёный
- [x] 7.2 `./gradlew build` зелёный целиком

## 8. Документы и обязательства

- [x] 8.1 `docs/sync-platform-requirements-v2.0.md`: строка `D149`, поправки D8 и D70, запись в журнале изменений документа. Проверка — таблица решений и журнал
- [x] 8.2 `docs/deployment.md`: заметка в *Upgrading* о `CREATE_REFUSED` и `valueOf` (форма заметок `V25`/`V26`) и строка в runbook «отказ создания → поправить причину → `RETRY_CAUSE`; правка документа повторяет сама; `CREATE_UNCONFIRMED` повтором не снимается». Проверка — разделы документа
- [x] 8.3 `AGENTS.md`: снять долг «the creation path has no such boundary» из записи за `connector-contract`, оставив в ней неклассифицированный отказ как решение; дописать к долгу `seed-entity-pairs` застрявшие до изменения пары и форму решения для `CREATE_UNCONFIRMED`; при архивации дописать в строки таблицы `initial-load` и `connector-contract` третий исход `create` и проход повторного создания (своей способности изменение не заводит). Проверка — `git diff AGENTS.md`
- [x] 8.4 `openspec validate create-refusal --strict` проходит
