# ADR-0005. Аутентификация: сессия Spring Security + CSRF

Статус: принято, 2026-12-21.

## Решение
- Spring Security, вход `POST /api/auth/login` (JSON), серверная HTTP-сессия (cookie `SESSION`/`JSESSIONID`, `HttpOnly`, `SameSite=Lax`).
- CSRF: `CookieCsrfTokenRepository.withHttpOnlyFalse()` — SPA читает `XSRF-TOKEN` и шлёт `X-XSRF-TOKEN` на изменяющих запросах.
- `/api/inbound/results` — без сессии и CSRF, защищён HMAC-подписью (ADR-0006).
- Пароли — BCrypt; демо-пользователи создаются сидом, пароли в README (демо-окружение).
- Роли проверяются на сервере: `authorizeHttpRequests` по префиксам + `@PreAuthorize` в сервисах; владение заданием (INITIATOR видит только своё) — в запросе к БД (`where initiator_id = :me`), чужое → 404.
- 401/403 возвращаются в формате Problem Details (свои `AuthenticationEntryPoint`/`AccessDeniedHandler`).

## Почему не JWT
Одно SPA на том же origin, нет внешних клиентов API; сессия проще, отзывается на сервере, CSRF закрывается стандартно. JWT в браузере добавил бы вопросы хранения токена и отзыва без выгоды.

## Последствия
Нагрузочный тест логинится и держит cookie; горизонтальное масштабирование потребовало бы общего хранилища сессий (вне объёма v1).
