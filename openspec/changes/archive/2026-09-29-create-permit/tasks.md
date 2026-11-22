## 1. Схема: отметка становится разрешением

- [x] 1.1 Миграция следующей свободной версии на момент реализации (номер не бронируется): переименовать `entity_pair.create_refused_at` → `create_permitted_at` и частичный индекс `entity_pair_awaiting_refused_creation` → `entity_pair_awaiting_permitted_creation`; данные не трогать. Перегенерировать jOOQ (`./gradlew :core:generateJooq`). Проверка — `FlywayBaselineMigrationTest` и компиляция `core`
- [x] 1.2 `EntityPairRepository`: `createPending` вставляет строку с `create_permitted_at = now`; выборка прохода (`refusedAwaitingCreation` → `awaitingPermittedCreation`) по `PENDING ∧ create_permitted_at is not null ∧ двойник null` в прежнем порядке (прочитанные раньше нечитаемых, по давности); `creationRefusedAt` → `createPermittedAt`; `recordCounterpart` по-прежнему оставляет колонку `null`. Проверка — тесты репозитория на Testcontainers: новая пара рождается с разрешением, пара без разрешения проходом не выбирается (`IL-21.4`), `PAIR-25.5`

## 2. Жизненный цикл: установщики и снятие

- [x] 2.1 `PairLifecycle.consumeCreatePermit(dsl, pairId)` — снимает разрешение отдельным оператором (без обёртки в транзакцию), и `restoreCreatePermit(dsl, pairId)` — возвращает; `forgetRefusal` удалить (снимать после ответа больше нечего). Проверка — `PairCreationRefusalTest` переписан под разрешение: `PAIR-25.1`–`PAIR-25.4`, `PAIR-25.8`
- [x] 2.2 Выход из `SKIPPED` ставит разрешение в том же `UPDATE`, что переход (`SkipGate.reevaluate` → метод `PairLifecycle`, а не общий `transition`); `skip_config_version` обнуляется как прежде. Проверка — `SkipReevaluationTest`: после освобождения пара в `PENDING` с разрешением (`PAIR-25.9`)
- [x] 2.3 `RefusedCreationMarkHasOneWriterTest` → `CreatePermitHasOneWriterTest`: колонку `CREATE_PERMITTED_AT` называют только `EntityPairRepository` и миграции, а её пишущие методы репозитория вызывает только `PairLifecycle`. Проверка — тест зелёный и краснеет на пробной записи из другого класса

## 3. Путь создания: снятие до `create` и одна дверь

- [x] 3.1 `LoadMatcher.createOnto`: после `SkipGate.act` и перед `createCounterpart` — `consumeCreatePermit`; подавленная пара уходит в `SKIPPED`, разрешение при ней остаётся. Проверка — **поведенческий тест порядка**: фейковый целевой коннектор в момент `create` читает пару и требует, чтобы разрешения не было; тест проходит для первого создания (`IL-8.1`)
- [x] 3.2 `LoadMatcher.unrecorded`: для создания на существующем резервировании `CounterpartNotAttemptedException` и `CredentialRefusedException` возвращают разрешение (`restoreCreatePermit`) и бросаются дальше; у первого создания резервирование освобождается, как прежде (`IL-8.4`, `IL-8.6`); неназванный исход разрешение не возвращает и поднимает `CREATE_UNCONFIRMED`. Проверка — `CreateRefusalBoundaryTest` дополнен `PAIR-25.8` и `IL-21.7`
- [x] 3.3 `LoadMatcher.accept`, ветка «пара уже есть»: `PENDING` + разрешение + нет двойника → создание на существующем резервировании; `SKIPPED` → решение о пропуске по этой записи и `SkipGate.reevaluate` с версией `configs.versionOf`, освобождённая — создание в той же доставке, подавленная — остаётся (штамп только при другой версии); `PENDING` без разрешения → `CREATE_UNCONFIRMED`, как прежде. `createRefused` и флаг `retrying` свернуть в одно «создание на существующем резервировании». Проверка — `LoadMatcherTest`: `IL-8.8`, `IL-8.9`, `IL-8.10`, `IL-8.11`, `PAIR-7.1`, `PAIR-7.4`
- [x] 3.4 Текст `CREATE_UNCONFIRMED` в `reportIfUnconfirmed` — по `design.md` («a create was issued… the platform will not create it again»), без упоминания пакета. Проверка — тест сверяет сообщение, `OPS-5.1`
- [x] 3.5 Поведенческий тест порядка из 3.1 распространить на дверь (3.3) и на проход `IL-21` (4.1): при каждом `create` разрешения на паре нет. Проверка — тест зелёный на всех трёх входах

## 4. Проход создания по разрешению

- [x] 4.1 `RefusedCreationRetry` → `PermittedCreationPass` (и `RefusedCreations` — по новому смыслу): выборка из 1.2, вызов двери 3.3 на существующем резервировании; чтение, освобождение по пустому ответу, очередь нечитаемых — без изменений. Проверка — `RefusedCreationRetryTest` переименован и дополнен: `IL-21.6` (пара, освобождённая из `SKIPPED`, запись за водяным знаком, создаётся адресным чтением) и `PAIR-25.7` (крах между резервированием и снятием)

## 5. Свод D69 отдаёт освобождённую запись двери

- [x] 5.1 `SkippedPairSweep.reevaluate`: после освобождения построить `LoadedRecord` из уже прочитанной записи и отдать `LoadedRecordSink.accept` (дверь 3.3); свод получает sink через конструктор, проводка — `ChangeDetectionConfiguration`. Проверка — `SkippedPairSweepTest`: `CD-5.1`, `CD-5.5` (правило снято, запись за водяным знаком — двойник создан в том же такте, `CREATE_UNCONFIRMED` нет)
- [x] 5.2 Граница отказа свода после освобождения: `CredentialRefusedException` — наружу; названные отказы разбирает дверь (`CD-5.7`); прочее — WARN с типом отказа, без `SKIP_REEVALUATION_FAILED`, такт идёт дальше (`CD-5.6`). Проверка — тесты `CD-5.6`, `CD-5.7`; такт доходит до опроса
- [x] 5.3 INFO-строка за такт с числом двойников, созданных сводом, поимённо — DEBUG; без значений полей и без тел ответов. Проверка — тест на захваченный лог (`LogLinesCarryNoExceptionMessageTest` остаётся зелёным)

## 6. Приёмка

- [x] 6.1 Сценарный тест в `app/src/test` по шагам issue #91 поверх HTTP-поверхности: поток активен, запись подавлена правилом (`SKIPPED`); стоп → правило убрано → старт; водяной знак за записью; ожидание — двойник создан на существующей паре, пара `SYNCED`, `CREATE_UNCONFIRMED` не поднят. Проверка — тест зелёный и красный на `main`
- [x] 6.2 `./gradlew build` зелёный

## 7. Документы

- [x] 7.1 Поправка `D149` в [docs/sync-platform-requirements-v2.0.md](../../../docs/sync-platform-requirements-v2.0.md): «ничего не создано» вправе сказать коннектор или ядро, не выдававшее вызова; разрешение на создание, три установщика, снятие до `create`, `CREATE_UNCONFIRMED` ⇔ выданный `create`; запись в журнале изменений документа (через `domain-modeling`). Проверка — текст D149 и строка журнала
- [x] 7.2 [docs/glossary.md](../../../docs/glossary.md): термин «разрешение на создание» (`entity_pair.create_permitted_at`); «отметка отвергнутого создания» — ссылкой на него. Проверка — запись в глоссарии
- [x] 7.3 [docs/deployment.md](../../../docs/deployment.md): заметка в *Upgrading* — переименование колонки не прокатывается узлами разных версий (все узлы стоп до первого нового), текст `CREATE_UNCONFIRMED` сменён и делит отпечаток причины; абзацы runbook, называющие `create_refused_at`, переписаны под разрешение. Проверка — `grep create_refused_at docs/` пусто, кроме истории в *Upgrading* про `V38`
- [x] 7.4 AGENTS.md: строка таблицы `initial-load` (разрешение вместо отметки отвергнутого создания); обязательство `seed-entity-pairs` — две фразы: засеянная пара называет обе стороны и разрешения не несёт (посев не идёт через `createPending` как есть), и операторское «двойника нет» есть выдача разрешения, форма которой остаётся за `seed-entity-pairs`. Проверка — текст в AGENTS.md
- [ ] 7.5 Повторный прогон находки Н-8 из `docs/stand-testing/runs/E2E-20260924-1.md` на стендах после выкладки; результат — в `docs/stand-testing/`. Проверка — запись прогона с исходом по карточке, заменившей `3601`
