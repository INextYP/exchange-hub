# ADR-0001. Модульный монолит на Spring Modulith + отдельное приложение-эмулятор

Статус: принято, 2026-12-21.

## Контекст
Нужно основное приложение с явными границами ответственности (задания, отправка, приём, оператор, сверка, аудит, пользователи) и внешний сервис, который «живёт отдельно» (D08): свой процесс, своя БД, независимый счётчик исполнений. Ориентир нагрузки — 20 пользователей и 5000 заданий: микросервисы не нужны.

## Решение
Gradle-многомодульный проект:
- `app` — Spring Boot 4.2.1 + Spring Modulith, Java 25. Пакет `dev.exchangehub.app`, модули-пакеты: `tasks`, `dispatch`, `inbound`, `operator`, `reconciliation`, `audit`, `identity`, плюс `demo` (прокси к API управления эмулятора) и `common` (Problem Details, `Clock`, общие типы; открытый shared-модуль).
- `emulator` — отдельное Spring Boot приложение, пакет `dev.exchangehub.emulator`, своя база `emulator` со своим пользователем, свой порт (8081), свой контейнер.
- `web` — React + TypeScript + Vite, собирается pnpm; статика встраивается в jar `app` (один контейнер для UI и API).

Разрешённые зависимости модулей `app` (проверяются тестом `ApplicationModules.verify()` + ArchUnit):

| Модуль | Может зависеть от |
|---|---|
| `audit` | `common` (самый нижний: остальные пишут в него через `AuditLog` в своей транзакции) |
| `identity` | `audit`, `common` |
| `tasks` | `identity`, `audit`, `common` |
| `dispatch` | `tasks`, `audit`, `common` |
| `inbound` | `tasks`, `audit`, `common` |
| `operator` | `tasks`, `dispatch`, `inbound`, `identity`, `audit`, `common` |
| `reconciliation` | `tasks`, `dispatch` (клиент внешней системы), `identity`, `audit`, `common` |
| `demo` | `dispatch` (клиент), `identity`, `audit`, `common` |

Межмодульное взаимодействие — через публичные классы корневого пакета модуля и синхронные доменные события (`TaskTransitioned` и др., `@EventListener` в той же транзакции). Внутренности (подпакеты, `internal`) недоступны другим модулям. Пример: создание задания (T1) публикует событие, модуль `dispatch` в той же транзакции создаёт запись outbox — так `tasks` не зависит от `dispatch`.

Уточнение 2026-12-21 (фаза 2): `audit` сделан нижним модулем вместо «слушателя событий `tasks`» — аудит пишут и `operator`, и `inbound`, и `reconciliation`, и `demo`, и `identity` (вход); зависимость «аудит → все» была бы циклом.

Уточнение 2026-12-21 (ревью PR1, замечание 6): применение внешнего сообщения — правило порядка по `sequence` (ADR-0003) и вставка ключа дедупликации в `processed_message` — нужно трём модулям: `inbound` (push), `dispatch` (`latestResult` из запроса статуса, spec §6.3, §7.3) и `reconciliation` (`APPLY_EXTERNAL_STATE`, §8). Чтобы не вводить зависимостей `dispatch → inbound` и `reconciliation → inbound`, этот шаг принадлежит модулю **`tasks`** (публичный API применения внешнего сообщения; `tasks` владеет таблицей `processed_message`). `inbound` отвечает за сырое сохранение, подпись, разбор, схему и карантин и вызывает `tasks`. Граф зависимостей не меняется. Реализация — PR3/PR5.

## Последствия
- Эмулятор подключается к тестам `app` только как `testImplementation` и поднимается отдельным `SpringApplication`-контекстом на своём порту со своей БД — реальный HTTP, никаких моков.
- Пакеты `app` и `emulator` не пересекаются, сканирование компонентов не смешивает контексты (проверяется ArchUnit: `app` не импортирует `emulator` в main-коде).
