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
| `tasks` | `identity`, `common` |
| `dispatch` | `tasks`, `common` |
| `inbound` | `tasks`, `common` |
| `operator` | `tasks`, `dispatch`, `inbound`, `identity`, `common` |
| `reconciliation` | `tasks`, `dispatch` (клиент внешней системы), `identity`, `common` |
| `audit` | `tasks` (события), `identity`, `common` |
| `demo` | `dispatch` (клиент), `common` |
| `identity` | `common` |

Межмодульное взаимодействие — через публичные API-пакеты модулей (`<module>` корень или `api`) и доменные события (`TaskTransitioned` и др.). Внутренности (`internal`) недоступны другим модулям.

## Последствия
- Эмулятор подключается к тестам `app` только как `testImplementation` и поднимается отдельным `SpringApplication`-контекстом на своём порту со своей БД — реальный HTTP, никаких моков.
- Пакеты `app` и `emulator` не пересекаются, сканирование компонентов не смешивает контексты (проверяется ArchUnit: `app` не импортирует `emulator` в main-коде).
