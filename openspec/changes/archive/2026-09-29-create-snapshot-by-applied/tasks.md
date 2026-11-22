## 1. «Дыры» считаются в одном месте

- [x] 1.1 В `core/.../mapping/` — метод `DraftComputation`/`PatchComputation` (или помощник рядом с `MappingComputer`), отдающий множество «дыр»: поля с исходом `MappingOutcome.Incident`, которых нет среди `canonField` результата; поле без `write` (D118) и `Absent` «дырами» не являются. Проверка — модульный тест: несопоставленный enum даёт «дыру», поле без `write` и поле без значения — нет
- [x] 1.2 `ComputationWritesNothingTest` остаётся зелёным (помощник ничего не пишет, D135). Проверка — `./gradlew :core:test --tests '*ComputationWritesNothingTest'`

## 2. Создание без истории (`IL-22.1`–`IL-22.4`, `IL-22.7`)

- [x] 2.1 `LoadCounterpartCreator.create`: снапшот — канон источника минус «дыры» черновика; при «дырах» — одно `target.get(created)`, канон через маппинг цели с реестрами цели, значения по «дырам», которые цель читает (`SideState.readableFieldsOf`), кладутся в снапшот. Без «дыр» — никакого чтения. Проверка — `CounterpartCreationTest`: `IL-22.1` (цель со статусом по умолчанию → снапшот несёт статус цели), `IL-22.2`, `IL-22.3` (фейк считает вызовы `get` — ноль), `IL-22.7`
- [x] 2.2 Чтение цели обёрнуто в перехват всех `RuntimeException`: «дыры» отсутствуют, `WARN` с типом отказа (без `getMessage()`), создание завершается. Проверка — `CreateRefusalBoundaryTest`: `get` бросает пустой ответ / `TransientConnectorException` / постоянный отказ / `CredentialRefusedException` — `create` возвращает пару, исключения нет, `IL-22.4`; `LogLinesCarryNoExceptionMessageTest` зелёный
- [x] 2.3 Сквозной сценарий `IL-22.1`: после добавления соответствия в справочник и `RETRY_CAUSE` адресное перечитывание переносит статус как изменение одной стороны, без `BOTH_SIDES_DIVERGED`. Проверка — тест на Testcontainers рядом с `UserFieldEndToEndTest` (или в `core/.../changedetection/` у тестов `addressed-retry`), который до правки краснеет на текущем коде

## 3. Перенос ревизий на создании (`IL-22.5`, `IL-22.6`)

- [x] 3.1 `RevisionReplay.Steps`: база следующего шага — состояние ревизии минус «дыры» патча шага (для пути создания); `SteadyStateReplay` своей базой управляет сам и от этого не зависит. Проверка — `RevisionReplayTest`: «дыра» ревизии 1 входит в патч ревизии 2 и повторно поднимает инцидент; `IL-22.5` — поле, ставшее сопоставимым на ревизии 3, уезжает её патчем
- [x] 3.2 `LoadCounterpartCreator.replay`: по завершении (`complete`) — снапшот из последней базы, при оставшихся «дырах» — одно чтение цели по правилу 2.1–2.2; при уступке (`partial`) чтения нет. Проверка — `RevisionReplayTest`/`CounterpartCreationTest`: чтений цели ровно одно при «дыре» в конце и ноль при уступке
- [x] 3.3 `LoadCounterpartCreator.resumeFrom`: база — пустой `CanonComputation`; первый патч несёт полное состояние ревизии `lastApplied+1`; `updatedAt` при пустом остатке — из чтения на `lastApplied`, как прежде; по завершении — снапшот и чтение по 3.2. Проверка — `ReplayResumeTest`: `IL-22.6` (уступка с «дырой», правка справочника до возобновления → поле доставлено первым патчем возобновления)

- [x] 3.4 Ревью PR #107: `resumeFrom` при пустом остатке переписывает в цель состояние ревизии-якоря с пустой базы и строит снапшот по «дырам» этой записи (`IL-22.8`); `FieldComputation.holesOf` считает «дырой» и `MappingOutcome.Deferred` (`IL-22.9`). Проверка — `ReplayResumeTest` (два случая пустого остатка), `MappingComputerTest` (отложенный `$lookup()` — «дыра» черновика и патча)

## 4. Установившийся перенос (`RR-5.4`)

- [x] 4.1 `SteadyStateReplay.advancedBy` накладывает на снапшот состояние ревизии **минус «дыры» патча**; проверка `targetFieldsThatMovedAway` идёт против этой базы. Проверка — `SteadyStateReplayTest`: ревизия с несопоставимым значением — снапшот по полю прежний, пакет не останавливается на следующей ревизии, `RR-5.3` зелёный

## 5. Приёмка

- [x] 5.1 Полный прогон `./gradlew build` зелёный; `DryRunMatchesTheTransferTest` зелёный (черновик не менялся). Проверка — вывод сборки
- [x] 5.2 Если `create-permit` к этому моменту реализован — тест 2.2 прогоняется поверх его `unrecorded` и подтверждает, что разрешение на создание после отказа чтения цели **не** возвращено. Проверка — тест зелёный; если не реализован — отметка в описании PR
  - Отметка: к моменту реализации `create-permit` не был реализован (только предложение, 9cfb59f); инвариант держал `CounterpartCreationTest` `IL-22.4` — четыре вида отказа `get` после создания, из создателя не выходит исключение
  - После слияния `create-permit` (#106): `CounterpartCreationTest.aRefusedReadAfterCreationGivesNoPermitBack` гоняет настоящий `LoadCounterpartCreator` за `LoadMatcher` по тем же четырём отказам — двойник записан на пару, разрешение на создание пусто, ни `CREATE_REFUSED`, ни `CREATE_UNCONFIRMED`

## 6. Документы

- [x] 6.1 AGENTS.md: снять обязательство «Owed to `initial-load` by `addressed-retry`» (#103); уточнить факт «A mapping that does not round-trip stops a replay…» — снапшот реплея — состояние ревизии **минус «дыры»**; строка `initial-load` в таблице Status — `IL-22`. Проверка — `grep -n '#103' AGENTS.md` пуст
- [x] 6.2 Архивация: `IL-22` и `RR-5.4` свёрнуты в `openspec/specs/`; issue #103 закрыт коммитом-исправлением. Проверка — `openspec validate --strict` зелёный
