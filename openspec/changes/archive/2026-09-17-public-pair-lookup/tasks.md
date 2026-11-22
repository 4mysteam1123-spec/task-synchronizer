## 1. Измерение до кода

- [x] 1.1 Завести в тестовом контексте `GroupedOpenApi` `public` и проверить, отвечает ли `/v3/api-docs` описанием по умолчанию. Если нет — в этом же изменении завести группу `internal` с `pathsToExclude("/api/public/**")` и поправить адрес в `docs/deployment.md`, `FlowAdminApiWiringTest`, `MappingDryRunSurfaceTest` (design Р5) — **измерено**: springdoc 2.8.13 с группой `public` оставляет `/v3/api-docs` описанием по умолчанию, группа `internal` не заводится
- [x] 1.2 Воспроизвести тестом на текущей цепочке, что `permitAll`-путь при включённой поверхности отвечает `401` на неверный `Authorization: Basic` — довод design Р3 закрепляется наблюдением, а не пересказом; тест затем переписывается в проверку публичной цепочки (задача 4.5)

## 2. Ядро: чтение пар по системе

- [x] 2.1 `core/.../pairinspection/`: вынести запрос пар по идентификатору из `PairSearch.pairsNaming` в общий приватный путь, добавить `state_entered_at` в выбираемые колонки; `PairSearch.byIdentifier` поведения не меняет — существующие тесты `pair-inspection` зелёные без правок
- [x] 2.2 Записи результата: найденная пара по системе (поток, желаемое состояние потока, состояние пары, момент входа, идентификаторы по сторонам с именем коннектора каждой стороны) — без `pairId`, `selection` и меток в публичной части (design Р1, Р6)
- [x] 2.3 Чтение по системе: пары по идентификатору, для каждого различного потока — документ через `FlowConfigRepository.find` и `FlowConfigEnvelope.connectorOf` обеих сторон, состояние через `FlowStateRepository.find`; — **реализовано одним запросом к `flow` (`config`, `state`) по различным потокам, как у `PairCards`**: `InspectionWritesNothingTest` запрещает способности называть пишущие типы, а у обоих репозиториев есть запись; фильтр «совпал на стороне коннектора `system`»; одна строка на пару при совпадении на обеих сторонах; порядок по `flow_id`; без инцидентов и без лока (design Р1)
- [x] 2.4 Тесты на Postgres: PUB-3.1 (номер другой системы не находится), PUB-3.4 (развёрнутый, но не используемый коннектор — пусто), PUB-4.1, PUB-4.2 (`PENDING` без двойника — идентификатор пуст, сторона на месте), PUB-4.3 (остановленный поток), PUB-4.4 (два потока, порядок), PUB-4.5 (пусто), PUB-4.6 (один коннектор на обеих сторонах — один элемент, два идентификатора), PUB-5.1 (`DEFERRED` как есть), PUB-5.2 (`DELETED` как есть), PUB-6.1 (открытый инцидент по записи в ответ не попадает)
- [x] 2.5 `PublicPairLookupTakesNoFlowLockTest` по образцу `InspectionTakesNoFlowLockTest` (PUB-8.1, design Р7)

## 3. Поверхность

- [x] 3.1 `api/.../publicapi/PublicApiProperties` с `ENABLED_PROPERTY = "tasksyncronizer.public-api.enabled"`, `PublicApiHttpSurface implements DeployedHttpSurface`, строка в `api/src/main/resources/META-INF/spring.factories` (PUB-1, FAPI-10)
- [x] 3.2 Представления ответа `PublicPairsView`, `PublicPairView`, `SystemIdView` — только поля PUB-4 (design Р6)
- [x] 3.3 `PublicPairController`: `GET /api/public/v1/pairs?system=&identifier=`; `400 EMPTY_IDENTIFIER` на пустой после `strip()` идентификатор, `400 UNKNOWN_SYSTEM` через `DeployedConnectors.knows` — оба до чтения; описание метода в `@Operation` несёт оговорку PUB-6, обязанность принимать незнакомое состояние (PUB-5), неуникальность `system` в `ids` (PUB-4) и пропадание надгробия после очистки (PUB-5)
- [x] 3.4 `GroupedOpenApi` `public` с описанием группы, несущим правила совместимости PUB-7 (design Р5)
- [x] 3.5 Тест контроллера через настоящий сериализатор: форма ответа ровно из полей PUB-4 (нет `pairId`, `selection`, меток, инцидентов), `total`, пустой идентификатор стороны сериализуется как `null`, `400` с кодами причин, ни одного обращения к базе на `400` (PUB-3.2, PUB-3.3)

## 4. Безопасность и проводка

- [x] 4.1 `FlowAdminSecurity.publicChain(HttpSecurity)`: `securityMatcher("/api/public/**", "/v3/api-docs/public")`, `permitAll`, без `httpBasic`, `STATELESS`, CSRF выключен; `FlowAdminSecurity.denyAllChain(HttpSecurity)` для развёртывания без закрытых поверхностей (design Р3, Р4)
- [x] 4.2 `app/.../PublicApiConfiguration`: условие на флаг публичной группы, бины чтения по системе, контроллера и публичной цепочки с `@Order` выше основной
- [x] 4.3 `FlowAdminConfiguration.Authentication`: условие «включено управление потоками или консоль» (`AnyNestedCondition`) вместо «поднят сервлетный веб-слой»; бин `denyAllChain` — при включённой публичной группе и выключенных закрытых поверхностях
- [x] 4.4 `Application`: исключить `UserDetailsServiceAutoConfiguration` рядом с `JooqAutoConfiguration`, с комментарием о сгенерированном пароле (design Р4)
- [x] 4.5 `PublicApiSecurityTest` — матрица флагов на реальном контексте над Testcontainers Postgres:
  консоль + публичная группа — `/api/public/v1/pairs` без заголовка, с неверным `Basic`, с `Bearer` → `200`; `/v3/api-docs/public` без заголовка → `200`, и в нём нет путей `/api/console` и `/api/admin`; `/api/console/pairs` без заголовка → `401` (PUB-2.1–2.4, FAPI-11.1);
  только публичная группа без учётных данных — контекст поднимается, `/api/public/v1/pairs` → `200`, `/api/console/pairs`, `/api/admin/flows`, `/ui/index.html` → отказ, в журнале нет `generated security password`, бина `UserDetailsService` нет (PUB-1.2, FAPI-11.5);
  консоль без учётных данных — сервис не стартует, как прежде (FAPI-11.2);
  публичная группа выключена, консоль включена — `/api/public/v1/pairs` не отвечает (PUB-1.1)
- [x] 4.6 Убедиться, что проверка «анонимные пути объявляет один модуль» (поиск `.authorizeHttpRequests(`, `.ignoring(`, `.securityMatcher(` вне `api`) зелёная и видит новые вызовы только в `api`

## 5. Документы

- [x] 5.1 `docs/sync-platform-requirements-v2.0.md`: **D148**, ссылка на него в D128, версия 2.27 с записью в «Изменениях» — **сделано на проработке**
- [x] 5.2 `docs/deployment.md`: раздел о публичной группе — настройка, адрес описания контракта, что открыто и кому (соответствие номеров между системами видно всякому, кто достучится до порта; ограничения частоты нет; закрывает прокси), «пары нет» не значит «проблемы нет», надгробие пропадает после `tombstone-retention`, развёртывание только с публичной группой не требует учётных данных и закрывает всё прочее
- [x] 5.3 `AGENTS.md`: строка `public-api` в `## Status`; «Owed to `flow-admin-api`» — запрет смены коннектора стороны у потока, имеющего строки `entity_pair` (design Р8); в «Owed elsewhere» — ограничение частоты запросов публичной группы, без владельца; в `## Conventions` к правилу об анонимных путях — что публичная группа открыта отдельной цепочкой и почему не `permitAll` в общей (design Р3)

## 6. Проверка

- [x] 6.1 `./gradlew build` зелёный; прочитать вывод, а не только код возврата
- [x] 6.2 `openspec validate public-pair-lookup --strict`
