# Диаграммы платформы синхронизации

Дополняет [`sync-platform-requirements-v2.0.md`](./sync-platform-requirements-v2.0.md) визуальным материалом. Нумерация разделов и `D`/`F`-ссылки — из основного документа; здесь ничего не переопределяется, только иллюстрируется.

## 1. Компонентная схема (топология «звезда»)

Иллюстрирует 6.2 (канон — контракт движка), 6.7/D6 (звезда: коннектор мапится на канон, не на другой коннектор) и 8.3 (основные таблицы). Коннекторы двух потоков друг с другом не взаимодействуют — единственный путь от одного потока к другому лежит через персистентный снапшот в ядре (cross-flow lookup, D92).

```mermaid
flowchart TB
    subgraph Own["Собственная система"]
        OwnAPI["REST API"]
    end

    subgraph ExtA["Внешняя система A\n(поток 1)"]
        EA["REST API"]
    end

    subgraph ExtB["Внешняя система B\n(поток 2)"]
        EB["REST API"]
    end

    subgraph Core["Ядро — моносервис (Java/Spring Boot, N6)"]
        direction TB
        Sched["db-scheduler\nрасписание, такт пересчёта (D33, D102)"]
        ConnOwn["Коннектор:\nсобственная система"]
        Engine["Sync Engine\nканоникализация · трёхсторонний мерж ·\nmaster-разрешение · маппинг (JSONata)"]
        ConnA["Коннектор A"]
        ConnB["Коннектор B"]
    end

    subgraph Storage["Состояние (8.3)"]
        PG[("PostgreSQL\nentity_pair · watermark · snapshot ·\npending_operation · attachment_ref ·\ncross_flow_lookup_subscription")]
    end

    ConnOwn <-->|pull / listChanged| OwnAPI
    ConnOwn <--> Engine
    Engine <--> ConnA
    Engine <--> ConnB
    ConnA <-->|pull / listChanged| EA
    ConnB <-->|pull / listChanged| EB

    Engine <--> PG
    Sched --> Engine

    ConnA -.->|"нет прямой связи (D6)"| ConnB
```

## 2. Базовая операция синхронизации

Один такт одного потока: симметричный pull-опрос обеих сторон (своя и внешняя система) по watermark, трёхстороннее сравнение и применение результата. Соответствует разделу 5 (модель транспорта), 6.1 (разрешение конфликтов), 6.3 (снапшот и хеширование), 6.4 (watermark с окном перекрытия).

```mermaid
sequenceDiagram
    participant ConnA as Коннектор стороны A
    participant SysA as Система стороны A
    participant Eng as Sync Engine
    participant DB as PostgreSQL<br>(snapshot / watermark)
    participant ConnB as Коннектор стороны B
    participant SysB as Система стороны B

    Note over SysA,SysB: Такт синхронизации потока (интервал — параметр потока, N7).<br>Сторона A / сторона B — своя и внешняя система в любом порядке (master, 6.1, задаётся отдельно и не влияет на транспорт)

    par Pull стороны A
        Eng->>DB: прочитать watermark(flow, selection, scope, A)
        Eng->>ConnA: listChanged(scope, watermark − Δ)
        ConnA->>SysA: GET изменённые записи
        SysA-->>ConnA: страница данных (курсор updated_at, id)
        ConnA-->>Eng: сущности стороны A
        Eng->>Eng: toCanon() + хеш (RFC 8785, 6.3)
        Eng->>DB: watermark = max(updated_at) по пакету, сторона A (D41)
    and Pull стороны B
        Eng->>DB: прочитать watermark(flow, selection, scope, B)
        Eng->>ConnB: listChanged(scope, watermark − Δ)
        ConnB->>SysB: GET изменённые записи
        SysB-->>ConnB: страница данных (курсор updated_at, id)
        ConnB-->>Eng: сущности стороны B
        Eng->>Eng: toCanon() + хеш
        Eng->>DB: watermark = max(updated_at) по пакету, сторона B (D41)
    end

    Eng->>DB: прочитать снапшот пары (V) и текущие хеши A / B
    Eng->>Eng: трёхстороннее сравнение по полю (6.1, D14)

    alt хеш стороны == снапшот
        Eng->>Eng: эхо собственной записи — пропуск (D1)
    else изменилась одна сторона
        Eng->>ConnB: update(id, patch) / create — применить к другой стороне (пример: B)
        ConnB->>SysB: PATCH / POST
    else изменились обе (конфликт)
        Eng->>Eng: принять значение master, отброшенное — в discarded_value (D52)
        Eng->>ConnB: update() к non-master стороне (пример: B)
        ConnB->>SysB: PATCH
    end

    Eng->>DB: обновить снапшот и хеши, entity_pair.state = SYNCED
```

## 3. Разрешение конфликтов (6.1)

Одна функция для поля и для сущности целиком; удаление — не отдельная стратегия, а значение в том же сравнении. Дерево ниже — то же самое, что таблица истинности 6.1, в виде решения.

```mermaid
flowchart TD
    Start["Снапшот V · сторона A · сторона B"] --> Q1{"Изменилась ровно\nодна сторона?"}

    Q1 -->|да| R1["Применить изменение\nна противоположную сторону"]
    Q1 -->|нет| Q2{"Ни одна сторона\nне менялась?"}

    Q2 -->|да| R2["Ничего не делать"]
    Q2 -->|нет: обе изменились| Q3{"Обе стороны\nудалили сущность?"}

    Q3 -->|да| R3["Обе удалены — надгробие (D23)"]
    Q3 -->|нет| Q4{"master удалил,\nslave изменил значение?"}

    Q4 -->|да| R4["Удаление → slave;\nотброшенное значение slave → discarded_value (D52)"]
    Q4 -->|нет| Q5{"master изменил значение,\nslave удалил сущность?"}

    Q5 -->|да| R5["Восстановление сущности в slave\nсо значением master: перепривязка пары\nв создаваемую (D77, D152, ENTITY_RESTORED)"]
    Q5 -->|нет| R6["Оба изменили разные значения:\nпобеждает master (D53);\nотброшенное значение slave → discarded_value (D52)"]

    style R3 fill:#eee,stroke:#999
    style R4 fill:#fee,stroke:#c00
    style R5 fill:#fee,stroke:#c00
    style R6 fill:#fee,stroke:#c00
```

Поля с `kind: crossFlowLookup` и зеркалируемые связи в это дерево не попадают вовсе — они исключены из конфликт-детекции целиком (D103, D95, см. диаграмму 5).

## 4. Машина состояний пары (D12)

`entity_pair` не удаляется — переходы происходят между семью состояниями. Пара всегда одна на связку `(flow_id, selection, external_id_a, external_id_b)`.

`SKIPPED` — состояние покоя, не терминальное: правило пропуска перепроверяется на обычном такте, и как только оно перестаёт совпадать с записью, пара возвращается в `PENDING` (D12; сценарий — 9.7 примеров маппинга).

`DEFERRED` — тоже состояние покоя, и отложить можно пару в любом из двух рабочих состояний: и `PENDING` (ребёнок пришёл раньше родителя — сущность ещё не создана), и `SYNCED`. Пара входит в него, когда для неё заведена отложенная операция (`pending_operation`), и выходит, когда неразрешённых отложенных операций у неё не осталось, — возвращаясь в то состояние, из которого была отложена (D12). Возврат применяет такт потока-владельца пары под его advisory lock (D34) по факту готовности зависимости; перепроверки зависимости по расписанию не происходит (D28).

```mermaid
stateDiagram-v2
    [*] --> PENDING: первичная загрузка /\nобнаружена новая сущность

    PENDING --> SYNCED: успешная синхронизация\n(вкл. поревизионный перенос, D84)
    PENDING --> SKIPPED: правило пропуска\nсрабатывает (F4)
    SKIPPED --> PENDING: правило пропуска больше\nне совпадает с записью (D12, 9.7)
    PENDING --> ERROR: сбой при создании
    PENDING --> DEFERRED: незавершённая зависимость\nдо первой синхронизации\n(ребёнок раньше родителя, F11)
    DEFERRED --> PENDING: зависимость появилась,\nсоздание продолжается (D12)

    SYNCED --> SYNCED: изменение с одной стороны,\nприменено без конфликта
    SYNCED --> NEEDS_ATTENTION: конфликт без авто-разрешения\n(MANUAL, D55) / restore выключен (D77)
    SYNCED --> PENDING: перепривязка восстановлением\n(D152, флаг restore)
    DEFERRED --> PENDING: перепривязка восстановлением\n(D152)
    SYNCED --> DEFERRED: незавершённая зависимость\n(связь F11 / межпоточный lookup D93)
    SYNCED --> DELETED: удаление синхронизировано\nна обе стороны
    SYNCED --> ERROR: сбой синхронизации\n(rate limit, permission, transform)

    DEFERRED --> SYNCED: зависимость появилась\n(событие, не таймаут — D28)
    DEFERRED --> ERROR: TTL просрочен (D30)

    ERROR --> SYNCED: причина устранена +\nавтоматический повтор (D69)
    NEEDS_ATTENTION --> SYNCED: решение оператора\nчерез resolution (D57, D71)

    DELETED --> SYNCED: запись вернулась\nна обеих сторонах (D12)
    DELETED --> PENDING: запись вернулась на одной стороне,\nперепривязка (D152, флаг restore);\nпри выключенном флаге пара остаётся в DELETED (D77)
```

## 5. Межпоточная зависимость (7.12)

Cross-flow lookup читает не коннектор и не внешнюю систему другого потока, а его персистентный снапшот; подписка и такт пересчёта не дают значению устареть навсегда (D101, D102).

```mermaid
sequenceDiagram
    participant SrcExt as Внешняя система<br>(поток-источник)
    participant SrcFlow as Поток-источник
    participant DB as PostgreSQL<br>(entity_pair · cross_flow_lookup_subscription · pending_operation)
    participant Tick as Такт пересчёта<br>(периодическое задание, D102)
    participant ConsFlow as Поток-потребитель
    participant ConsExt as Внешняя система<br>(поток-потребитель)

    SrcFlow->>DB: обычный такт синхронизации (см. диаграмму 2)
    DB->>DB: снапшот entity_pair источника обновлён

    loop интервал правила lookup (D102)
        Tick->>DB: обойти cross_flow_lookup_subscription
        alt поле подписки изменилось с прошлого обхода
            Tick->>DB: pending_operation "межпоточный пересчёт" (D101)
        end
    end

    ConsFlow->>DB: выбрать pending_operation своего потока
    alt снапшот источника ещё не готов (нет entity_pair / поле пусто)
        ConsFlow->>DB: оставить как "межпоточный lookup ожидает" (D93)
        Note over ConsFlow,DB: тот же механизм, что и незавершённая связь (F11, D28)
    else снапшот доступен
        ConsFlow->>DB: $lookup() — прочитать снапшот источника (D92, read-only)
        ConsFlow->>ConsFlow: применить значение к полю kind: crossFlowLookup<br>минуя конфликт-детекцию 6.1 (D103)
        ConsFlow->>ConsExt: update(patch) с вычисленным полем
    end
```

Тот же принцип «read-only / link-only и вне трёхстороннего мержа» действует и для зеркалируемой связи (F19, D95) — только вместо значения поля переносится связь между сущностями.

## 6. Отложенная связь между сущностями (F11)

В отличие от диаграммы 5 (межпоточный lookup — зависимость между *разными* потоками через персистентный снапшот), здесь связь — поле `kind: link` (D100) *внутри одного потока*: иерархическая («родитель», `cardinality: one`) либо бизнес-связь («связанные задачи», `cardinality: many`, D107). Проблема та же по сути: сторона может прислать сущность-ребёнка раньше сущности-родителя, и на момент обработки ребёнка у родителя ещё нет `entity_pair` в этом потоке. Диаграмма детализирует переход `SYNCED → DEFERRED → SYNCED` из машины состояний (диаграмма 4, ветка «связь F11»).

```mermaid
sequenceDiagram
    participant Sys as Сторона потока<br>(своя или внешняя система)
    participant Conn as Коннектор
    participant Eng as Sync Engine
    participant DB as PostgreSQL<br>(entity_pair · pending_operation)

    Note over Sys,DB: Такт синхронизации потока (см. диаграмму 2).<br>Поле-связь: kind: link, пример — "родитель" (cardinality: one, D107)

    Sys-->>Conn: сущность-ребёнок,<br>поле "родитель" = external_id родителя
    Conn-->>Eng: toCanon(): link → nativeValue родителя
    Eng->>DB: создать entity_pair ребёнка без связи,<br>связь — второй проход (D29)
    Eng->>DB: найти entity_pair родителя по external_id<br>(этот же поток, F13: сопоставление 1:1)

    alt entity_pair родителя найден
        DB-->>Eng: entity_pair родителя существует
        Eng->>Eng: трёхсторонний мерж 6.1 для значения связи<br>(cardinality: one — как для скалярного поля, D107)
        Eng->>Conn: update(ребёнок, patch: связь → id родителя)
        Conn->>Sys: PATCH
        Eng->>DB: entity_pair ребёнка: PENDING/SYNCED → SYNCED
    else entity_pair родителя не найден<br>(родитель ещё не синхронизирован)
        Eng->>DB: entity_pair ребёнка → DEFERRED (F11)
        Eng->>DB: pending_operation: зависимость "связь: родитель",<br>ожидаемый ключ = external_id родителя (D31)
    end

    Note over Sys,DB: ...следующие такты синхронизации потока...

    par Родитель синхронизируется отдельным тактом
        Sys-->>Conn: сущность-родитель
        Conn-->>Eng: toCanon() родителя
        Eng->>DB: создать entity_pair родителя, state = SYNCED
    end

    DB-->>Eng: событие "зависимость появилась":<br>external_id родителя теперь разрешим (D28 — по событию, не по таймауту)
    Eng->>DB: выбрать pending_operation,<br>ожидающие этот external_id
    Eng->>Eng: домержить поле-связь (6.1) со значением родителя
    Eng->>Conn: update(ребёнок, patch: связь → id родителя)
    Conn->>Sys: PATCH
    Eng->>DB: entity_pair ребёнка: DEFERRED → SYNCED

    Note over Eng,DB: Если зависимость не разрешилась до TTL —<br>DEFERRED → ERROR, классификатор DEPENDENCY_TIMEOUT (D30, D70)
```

Для `cardinality: many` (например, «связанные задачи») поле ждёт целиком: одна неспаренная цель задерживает весь набор, потому что частично записанный набор следующее сравнение прочитало бы как снятые другой стороной элементы (`LINK-21.1`). Поэлементно поле не ждёт, а **мержится** — когда набор правили обе стороны: снятое любой стороной снимается, добавленное добавляется, и первой едет дельта той стороны, чьи цели разрешаются целиком (D107, `LINK-15`).
