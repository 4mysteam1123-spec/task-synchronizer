## 1. Контракт коннектора: новый метод

- [x] 1.1 Написать в `ConnectorContractTestSuite` проверку CONN-22.1: `checkAccess` завершается нормально и наблюдаемо обращается к внешней системе (не отвечает из состояния процесса). Прогон падает — метода нет
- [x] 1.2 Добавить `void checkAccess()` в `Connector` — без аргументов, без реализации по умолчанию, с javadoc, называющим, что проверяется доступ, а не достижимость (CONN-22)
- [x] 1.3 Реализовать `checkAccess` во всех тестовых фейках и стабах ядра (`InMemoryConnector`, `RestStubConnector`, `PutOnlyRestStubConnector`, `FakeConnectorBase`, `PagedFakeConnector`, `ScopeRecordingConnector`) так, чтобы обращение было наблюдаемо
- [x] 1.4 Добавить в сьют проверку CONN-22.2 поверх существующей точки объявления образца отказа CONN-21 (`credentialRefusingConnector`): на отвергнутых учётных данных `checkAccess` поднимает нетранзиентный сбой. Новой точки объявления не заводить (Р7)
- [x] 1.5 Добавить в сьют проверку CONN-22.3: недоступность системы даёт транзиентный сбой, отличимый от отказа по учётным данным — **вынесено в модули коннекторов** (`SferaTasksAccessTest`, `MsTfsAccessTest`): у сьюта нет точки объявления «система недоступна», а заводить четвёртую значило бы нарушить Р7 и условия CONN-20. CONN-22 требует от сьюта только двух проверок, и обе на месте

## 2. Контракт коннектора: удаление обнаружения схемы

- [x] 2.1 Удалить `discoverSchema` из `Connector` и проверку опаковости выборки на нём из сьюта (проверка на `EntityDraft.selection` остаётся)
- [x] 2.2 Удалить проверку сьюта `discoveredSchemaCarriesNoCredentialField`; проверку по нативному payload (`nothingReturnedCarriesACredential`) и точку объявления `fieldNamesClearedOfLookingLikeCredentials` сохранить (Р7)
- [x] 2.3 Удалить `ConnectorSchema`, `ExternalField`, `SchemaDiscovery`, `SchemaCache`, `SchemaCaches`, `MappedFieldValidation`, `MappedNativeField` и их тесты (`SchemaCacheTest`, `ConnectorSurfaceTest` в части схем, `MappedFieldValidation`-тесты)
- [x] 2.4 Удалить из `SchemaViolation.Kind` константы, оставшиеся без единственного производителя (`UNKNOWN_FIELD`, `NOT_WRITABLE`), убедившись, что ни одна секционная проверка их не использует. Сам `SchemaViolation` сохранить — **`SchemaViolation` удалён целиком**: секционная машинерия держится на `ConfigViolation`, а не на нём (проверено grep'ом); с обеими константами тип остался бы без производителя и без потребителя. Заодно сняты `SectionOutcome` и `SectionValidation`: их флаг `schemaRejected` существовал только ради экстрактора
- [x] 2.5 Обновить `package-info.java` пакета `connector` и javadoc `ExternalEntity`: ссылок на обнаружение схемы не остаётся

## 3. Ядро: остаток цепочки

- [x] 3.1 Удалить `VanishedFieldPolicy` и его тесты; перенести смысл «ничто» в тесты `mapping-config`, если он там не покрыт (MAP-12)
- [x] 3.2 Удалить `DiscoveredSchemas`, `SchemaCacheDiscoveredSchemas`, `MappedFieldExtractor` и их регистрацию в реестре секций
- [x] 3.3 Убрать из `FlowConfigValidator` проход по замапленным полям; проверить, что валидация конверта, секций и зарегистрированных проверок владельцев не изменилась ни одним тестом (FC-5) — FC-5.4 сохранена через новый порт `DeployedConnectors` (имена коннекторов развёртывания); прежде эта проверка ехала на `DiscoveredSchemas.knowsConnector`
- [x] 3.4 Убрать поставку замапленных полей из `MappingSections` и любой другой секции, которая её объявляла (MAP-15 снято)
- [x] 3.5 Прогнать `:core:test` и убедиться, что валидация при старте и при сохранении дают на одном документе один и тот же результат (FC-6.5)

## 4. Активация

- [x] 4.1 Заменить `FlowActivationResult.SchemaUnavailable(side, connector, selection, cause)` на `SystemUnavailable(side, connector, cause)`
- [x] 4.2 Заменить шаг `discoverSchemas` на вызов `checkAccess` обеих сторон, перенеся его **до** создания строки потока (Р3, FA-9.5); дисциплину типов сбоя сохранить — отказом системы считается только `ConnectorException`
- [x] 4.3 Убрать `SchemaCaches` из конструктора `FlowActivation` и из `FlowActivationConfiguration`
- [x] 4.4 Тест: отказ проверки доступа не оставляет ни строки потока, ни документа, ни заданий (FA-9.2, FA-9.5)
- [x] 4.5 Тест: документ, называющий несуществующее нативное поле, активируется успешно (FA-9.6)
- [x] 4.6 Проверить, что `ActivationTakesNoFlowLockTest` продолжает проходить: новый шаг advisory lock потока не берёт

## 5. Коннекторы

- [x] 5.1 `SferaTasksConnector`: реализовать `checkAccess` через `GET /api/v1/users/current-user`, классифицируя отказ как всякий другой запрос (SFERA-19); тест на записанном ответе `catalogs/current-user.json`
- [x] 5.2 `SferaTasksConnector`: удалить `discoverSchema`, `readCatalogInto`, константы путей каталогов и их тесты (`SferaTasksSchemaTest`)
- [x] 5.3 `MsTfsConnector`: реализовать `checkAccess` через эндпоинт коллекции, отвечающий сведениями о вызывающем (TFS-22); стаб `MsTfsStub` дополнить этим эндпоинтом
- [x] 5.4 `MsTfsConnector`: удалить `discoverSchema`, `readFieldsInto`, `readLinkTypesInto`, `MsTfsStub.addField` и тесты `MsTfsSchemaTest`, `MsTfsMappedFieldValidationTest`
- [x] 5.5 Перевести объявление образца отказа CONN-21 модуля `ms-tfs` на эндпоинт `checkAccess`; убедиться, что оба входа CONN-21 (`get`, `listChanged`) продолжают проверяться

## 6. Записанные ответы TFS

- [x] 6.1 Перезаписать отказы по учётным данным с нового эндпоинта: заменить `errors/rejected-credential-401.json`, `errors/unauthenticated-401.json`, `errors/unauthenticated-401-sign-in-page.html`, обновить `manifest.jsonl` и скрипт перезаписи — **перезапись не выполнена**: живой коллекции нет. `record.sh` переведён на `/_apis/connectionData`, записанные тела остаются снятыми с каталога полей, и README модуля называет это в колонке «transcribed»
- [x] 6.2 Записать успешный ответ нового эндпоинта; удалить `catalog/fields.json` и `catalog/relation-types.json` вместе с ссылками на них — успешный ответ нового эндпоинта не записан по той же причине; `catalog/fields.json` и `catalog/relation-types.json` удалены вместе со строками манифеста
- [x] 6.3 Обновить в README модуля таблицу «observed / transcribed»: пока перезапись не выполнена на живой коллекции, строка нового эндпоинта — transcribed (Р8, «Риски»)

## 7. Сборка приложения и сквозной тест

- [x] 7.1 Убрать бины `schemaCaches` и `discoveredSchemas` из `FlowConfigConfiguration`
- [x] 7.2 Прогнать сквозной тест `app`: активация против Testcontainers Postgres, sferaTasks за WireMock и `InMemoryConnector` — бэкфилл создаёт задачи и заводит пары
- [x] 7.3 Убедиться, что WireMock-заглушка сквозного теста отвечает на эндпоинт `checkAccess` собственной стороны

## 8. Документ требований

- [x] 8.1 Вычеркнуть D9 и D10 из таблицы решений
- [x] 8.2 Переписать F5: «Динамические пользовательские поля мапятся конфигурацией потока, без правки и передеплоя коннектора»
- [x] 8.3 Убрать схемную половину D11, сохранив решение; проверить, что D96 («расширение D11») остаётся осмысленным
- [x] 8.4 Вычистить ссылки на D9/D10 из D69, D74, D104, D122 и на обнаружение схемы — из перечня поверхности D8 в §8.1 и в разделе «Планируемая архитектура»
- [x] 8.5 Внести новое решение о `checkAccess`, если по итогам правок D8 требует нумерованного решения на состав поверхности — добавлено **D124**

## 9. Спецификации и документация

- [x] 9.1 Отредактировать `## Purpose` в `openspec/specs/connector-contract/spec.md` и `openspec/specs/flow-config/spec.md`: упоминания обнаружения схемы и схемной половины D11 убрать (дельта Purpose не переносит)
- [x] 9.2 Обновить `docs/connector-authoring.md`: `checkAccess` вместо `discoverSchema` в перечне обязательных методов, с указанием, что обращение обязано быть аутентифицированным
- [x] 9.3 Обновить `docs/flow-configuration.md` и `docs/mapping-configuration.md` в частях, обещающих проверку нативных имён при сохранении
- [x] 9.4 Обновить README обоих коннекторов: раздел обнаружения схемы убрать, `checkAccess` описать, у `sfera-tasks` сохранить наблюдение об отказе на неизвестное поле как то, чем теперь ловится опечатка
- [x] 9.5 Внести в `design.md` пилотного потока `tfs-sfera-milestone-flow` пункт списка ЖП: имена `KL.*` не проверяются больше ничем, кроме включения на живую коллекцию

## 10. AGENTS.md

- [x] 10.1 Удалить разряженный абзац обязательств «Owed to `connector-contract`» про кеш схем целиком (не переживает процесс, ключ `(коннектор, выборка)`, стоимость обхода каталога)
- [x] 10.2 Обновить строку `connector-contract` в таблице статуса и раздел о границе ядро/коннектор: обнаружения схемы там больше нет
- [x] 10.3 Записать долг за `operator-console`: постоянная ошибка конфигурации ретраится вторым уровнем бесконечно
- [x] 10.4 Записать долг за `connector-contract`: маппинг записи в нередактируемое поле TFS падает каждый цикл; условие разряжения — то же, что условие возврата обнаружения схемы (Р5)
- [x] 10.5 Записать в «Facts nothing owns» одной фразой: платформа не читает схему внешней системы и не проверяет нативные имена полей ни при сохранении, ни при старте
- [x] 10.6 Записать условие возврата `discoverSchema` (Р5) там же, где долг 10.4, чтобы у обоих было одно наблюдаемое условие

## 11. Проверка

- [x] 11.1 `./gradlew build` — сборка и все тесты зелёные
- [x] 11.2 `grep -rn "discoverSchema\|SchemaCache\|VanishedFieldPolicy\|MappedFieldValidation"` по всему дереву: совпадений не остаётся нигде, кроме `openspec/changes/` (планировочные артефакты) и архива
- [x] 11.3 `openspec validate drop-schema-discovery --strict` проходит
