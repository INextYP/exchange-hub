# ADR-0008. Фронтенд: React + Vite + TanStack Query, клиент из OpenAPI

Статус: принято, 2026-12-21.

## Решение
- `web/`: React 19 + TypeScript + Vite, TanStack Query, React Router. pnpm.
- Типы и клиент генерируются из `contracts/app.openapi.yaml` (`openapi-typescript` → `web/src/api/generated/schema.d.ts`, вызовы через `openapi-fetch`). Сгенерированные файлы не правятся руками; CI проверяет, что генерация не даёт diff.
- Сервер проверяется на соответствие контракту: интеграционные тесты валидируют ответы по `contracts/app.openapi.yaml` (OpenAPI-валидатор запросов/ответов), чтобы контракт и реализация не разошлись.
- Обновление статусов — опрос (`refetchInterval` 3–5 с на экранах со статусами), без WebSocket.
- Сборка `web` встраивается в `app` (Gradle-задача копирует `web/dist` в `static/`); dev-режим — Vite proxy на `:8080`.

## Почему
Контракт-первый подход: и фронтенд, и тесты сервера опираются на один файл; руками написанный клиент разошёлся бы с сервером.
