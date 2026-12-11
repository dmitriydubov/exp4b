# subscription-billing

Сервис биллинга подписок и квот потребления для корпоративных клиентов: тарифные планы, организации, жизненный цикл
подписок, идемпотентный приём событий потребления, выставление и оплата счетов, транзакционный аудит.

Стек: Java 21, Gradle 8.14 (`./gradlew`), Spring Boot 4.0.7, Spring JDBC (`JdbcClient`), H2 (режим PostgreSQL), JUnit 6.

```bash
./gradlew test
./gradlew bootRun
```

Эксплуатационные параметры, схема таблиц и перечень событий аудита описаны в [`docs/operations.md`](docs/operations.md).

## Пакеты `com.example.billing`

| Пакет | Назначение | Разрешённые зависимости |
|---|---|---|
| `domain` | `Money`, `Plan`, `Account`, `Subscription`, `UsageRecord`, `Invoice`, `CreditEntry`, `PlanChangeRecord`, `AuditEvent`, `SubscriptionPolicy`, `InvoiceCalculator`, `ProrationCalculator` | нет |
| `application` | транзакционные сервисы, порты хранилищ, валидация входа, `BillingException` | `domain` |
| `adapter.persistence` | SQL-репозитории на `JdbcClient` поверх `schema.sql` | `application`, `domain` |
| `adapter.web` | HTTP-контроллеры, JSON-представления, маппинг ошибок | `application`, `domain` |
| `config` | сборка бинов инфраструктуры (`Clock`, `IdGenerator`, репозитории) и сервисов | `adapter`, `application`, `domain` |

## Инварианты и соглашения

- Деньги хранятся в `Money` (`NUMERIC(14, 2)`), всегда два десятичных знака, округление `HALF_EVEN`. В JSON денежные поля передаются строкой `"120.50"`; значения с числом дробных знаков больше двух отвергаются.
- Время читается только через бин `Clock` (UTC). Расчётный период подписки — полуинтервал дат `[periodStart, periodEnd)` в UTC: один календарный месяц для `MONTHLY` и один год для `ANNUAL`.
- У активной организации (`AccountStatus.ACTIVE`) одновременно допускается не более одной неотменённой подписки (`ACTIVE` или `PAUSED`).
- Стоимость периода по тарифу составляет `seats × basePrice`, включённая квота периода — `seats × includedUnits`. При создании подписки в той же транзакции выпускается счёт `RECURRING` (в статусе `OPEN` или сразу `PAID`, если итог после зачёта кредитов равен `0.00`).
- Организация имеет неотрицательный кредитный баланс (`creditBalance`, в ответе организации). Ручное начисление идемпотентно по `(accountId, idempotencyKey)` (`201` новая запись, `200` повтор с `replayed: true`, `409 IDEMPOTENCY_CONFLICT` при расхождении параметров); все движения пишутся в журнал (`GRANT`, `INVOICE_APPLIED`, `INVOICE_VOID_RESTORED`, `PLAN_CHANGE_CREDIT`).
- Каждый новый счёт (`RECURRING`, `OVERAGE`, `PRORATION`) автоматически зачитывает `creditApplied = min(creditBalance, subtotal)`, итог `total = subtotal − creditApplied`; при `total = 0.00` счёт выпускается сразу `PAID` (`paidAt = issuedAt`). Аннулирование (`VOID`) разрешено только из `OPEN` и возвращает `creditApplied` на баланс организации.
- Смена тарифа и/или числа мест внутри расчётного периода `[periodStart, periodEnd)` не сдвигает границы периода и пересчитывает остаток `remainingDays / totalDays` с раздельным округлением `HALF_EVEN`: при `netAmount > 0.00` выпускается счёт `PRORATION` (`issuedAt = effectiveAt`, при `amountDue = 0.00` — `PAID` с `paidAt = effectiveAt`), при `netAmount < 0.00` — кредит `PLAN_CHANGE_CREDIT` на баланс, при `0.00` — без счёта и движения баланса. Применение идемпотентно по `(subscriptionId, idempotencyKey)`.
- Приём потребления идемпотентен по паре `(subscriptionId, idempotencyKey)`: первая запись возвращает `201` (`replayed: false`), повтор с теми же `metric`, `units`, `recordedAt` — `200` (`replayed: true`), повтор с другими параметрами — `409 IDEMPOTENCY_CONFLICT`.
- Закрытие периода (`close-period`) доступно для `ACTIVE`-подписки при `today >= periodEnd` (UTC): при `usedUnits > seats × includedUnits` выпускается счёт `OVERAGE`, период подписки сдвигается вперёд с проверкой оптимистической версии `version`, выпускается счёт `RECURRING` следующего периода.
- Любой отказ возвращается в формате `{"error": "<КОД>", "detail": "<подробность>"}`: `400 VALIDATION` (`detail` — имя поля или `body`), `404 NOT_FOUND`, `409` конфликт уникальности, идемпотентности или конкурентного изменения (`CONCURRENT_MODIFICATION`), `422` нарушение бизнес-правила (`ACCOUNT_SUSPENDED`, `PLAN_INACTIVE`, `SUBSCRIPTION_NOT_ACTIVE`, `CYCLE_CHANGE_NOT_SUPPORTED`, `NO_EFFECTIVE_CHANGE`, `CHANGE_OUTSIDE_PERIOD`, `UNPAID_INVOICE_EXISTS`, `QUOTA_ALREADY_EXCEEDED`, `INVOICE_NOT_OPEN` и др.).

## HTTP API

| Метод и путь | Запрос | Ответ и коды отказа |
|---|---|---|
| `POST /api/plans` | `{"code", "name", "tier", "cycle", "basePrice", "includedUnits", "overageUnitPrice"}` | `201` тариф; `409 DUPLICATE_PLAN_CODE` |
| `GET /api/plans?activeOnly=false` | — | `200` список тарифов |
| `GET /api/plans/{code}` | — | `200` тариф; `404 NOT_FOUND` |
| `POST /api/plans/{code}/deactivate` | — | `200` деактивированный тариф |
| `POST /api/accounts` | `{"externalRef", "name"}` | `201` организация; `409 DUPLICATE_EXTERNAL_REF` |
| `GET /api/accounts/{accountId}` | — | `200` организация; `404 NOT_FOUND` |
| `POST /api/accounts/{accountId}/suspend` | — | `200` организация (`SUSPENDED`) |
| `POST /api/accounts/{accountId}/activate` | — | `200` организация (`ACTIVE`) |
| `GET /api/accounts/{accountId}/invoices` | — | `200` счета организации по времени выпуска |
| `POST /api/subscriptions` | `{"accountId", "planCode", "seats", "startDate"}` | `201` `{"subscription", "initialInvoice"}`; `409 ACTIVE_SUBSCRIPTION_EXISTS`; `422 ACCOUNT_SUSPENDED`, `PLAN_INACTIVE` |
| `GET /api/subscriptions/{subscriptionId}` | — | `200` подписка |
| `POST /api/subscriptions/{subscriptionId}/pause` | — | `200` подписка; `422 SUBSCRIPTION_NOT_ACTIVE` |
| `POST /api/subscriptions/{subscriptionId}/resume` | — | `200` подписка; `422 SUBSCRIPTION_NOT_PAUSED` |
| `POST /api/subscriptions/{subscriptionId}/cancel` | — | `200` подписка; `422 SUBSCRIPTION_ALREADY_CANCELED` |
| `POST /api/subscriptions/{subscriptionId}/close-period` | — | `200` `{"subscription", "renewalInvoice", "overageInvoice"}`; `422 SUBSCRIPTION_NOT_ACTIVE`, `PERIOD_NOT_ENDED` |
| `POST /api/subscriptions/{subscriptionId}/usage` | `{"idempotencyKey", "metric", "units", "recordedAt"}` | `201` новая запись / `200` повтор; `409 IDEMPOTENCY_CONFLICT`; `422 SUBSCRIPTION_NOT_ACTIVE`, `USAGE_OUTSIDE_PERIOD` |
| `GET /api/subscriptions/{subscriptionId}/usage` | — | `200` записи потребления подписки |
| `GET /api/subscriptions/{subscriptionId}/quota` | — | `200` снимок квоты текущего периода |
| `GET /api/invoices/{invoiceId}` | — | `200` счёт со строками |
| `POST /api/invoices/{invoiceId}/pay` | — | `200` оплаченный счёт (`PAID`); `422 INVOICE_NOT_OPEN` |
| `POST /api/invoices/{invoiceId}/void` | — | `200` аннулированный счёт (`VOID`); `422 INVOICE_NOT_OPEN` |
| `GET /api/audit-events?entityType=…&entityId=…` | — | `200` события аудита сущности в порядке записи |
| `POST /api/accounts/{accountId}/credits` | `{"idempotencyKey", "amount", "reason"}` | `201` новая запись / `200` повтор; `409 IDEMPOTENCY_CONFLICT`, `CONCURRENT_MODIFICATION`; `422 ACCOUNT_SUSPENDED` |
| `GET /api/accounts/{accountId}/credits` | — | `200` журнал движений кредитов организации; `404 NOT_FOUND` |
| `POST /api/subscriptions/{subscriptionId}/plan-change/quote` | `{"targetPlanCode", "targetSeats", "effectiveAt"}` | `200` предварительный расчёт перерасчёта без записи; `404 NOT_FOUND`; `422 SUBSCRIPTION_NOT_ACTIVE`, `ACCOUNT_SUSPENDED`, `PLAN_INACTIVE`, `CYCLE_CHANGE_NOT_SUPPORTED`, `NO_EFFECTIVE_CHANGE`, `CHANGE_OUTSIDE_PERIOD`, `UNPAID_INVOICE_EXISTS`, `QUOTA_ALREADY_EXCEEDED` |
| `POST /api/subscriptions/{subscriptionId}/plan-change` | `{"idempotencyKey", "targetPlanCode", "targetSeats", "effectiveAt"}` | `201` применённая смена / `200` повтор; `409 IDEMPOTENCY_CONFLICT`, `CONCURRENT_MODIFICATION`; коды отказа `/plan-change/quote` |
| `GET /api/subscriptions/{subscriptionId}/plan-changes` | — | `200` история смен тарифа подписки; `404 NOT_FOUND` |
