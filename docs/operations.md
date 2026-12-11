# Эксплуатация `subscription-billing`

Сводка конфигурации, таблиц реляционного хранилища и событий транзакционного аудита. Описание предметной модели и HTTP API приведено в [`README.md`](../README.md).

## Свойства конфигурации (`application.properties`)

| Свойство | Значение по умолчанию | Назначение |
|---|---|---|
| `spring.application.name` | `subscription-billing` | Имя сервиса в контексте Spring Boot |
| `spring.datasource.url` | `jdbc:h2:mem:billing;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1` | Встроенная БД H2 в режиме совместимости с PostgreSQL |
| `spring.datasource.driver-class-name` | `org.h2.Driver` | JDBC-драйвер хранилища |
| `spring.sql.init.mode` | `always` | Применение DDL из `classpath:schema.sql` при старте контекста |

## Реляционная схема (`src/main/resources/schema.sql`)

| Таблица | Ключи и ограничения | Назначение |
|---|---|---|
| `plans` | `PRIMARY KEY (code)` | Каталог тарифных планов (`MONTHLY` / `ANNUAL`, базовая ставка за место, квота за место, ставка перерасхода) |
| `accounts` | `PRIMARY KEY (id)`, `UNIQUE (external_ref)` | Организации-клиенты, их статус (`ACTIVE`, `SUSPENDED`) и кредитный баланс (`credit_balance`) |
| `subscriptions` | `PRIMARY KEY (id)`, `FOREIGN KEY (account_id, plan_code)`, поле `version` | Подписки, границы текущего периода `[period_start, period_end)` и версия оптимистической блокировки |
| `usage_records` | `PRIMARY KEY (id)`, `UNIQUE (subscription_id, idempotency_key)` | События потребления ресурсов с защитой от дублей |
| `invoices` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `FOREIGN KEY (subscription_id, account_id)` | Выставленные счета (`RECURRING`, `OVERAGE`, `PRORATION`), зачтённый кредит (`credit_applied`) и статус (`OPEN`, `PAID`, `VOID`) |
| `invoice_lines` | `PRIMARY KEY (id)`, `FOREIGN KEY (invoice_id) ON DELETE CASCADE` | Строки счёта в порядке `line_order` |
| `audit_events` | `PRIMARY KEY (id)`, `UNIQUE (seq)` | Журнал доменных событий, записываемый в одной транзакции с изменением состояния |
| `credit_entries` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `FOREIGN KEY (account_id)`, `UNIQUE (account_id, idempotency_key)` | Журнал движений кредитного баланса организации (`GRANT`, `INVOICE_APPLIED`, `INVOICE_VOID_RESTORED`, `PLAN_CHANGE_CREDIT`) |
| `plan_changes` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `FOREIGN KEY (subscription_id, from_plan_code, to_plan_code)`, `UNIQUE (subscription_id, idempotency_key)` | История применённых смен тарифа и числа мест внутри расчётного периода |

## События аудита

| `entity_type` | `event_type` | Когда записывается |
|---|---|---|
| `ACCOUNT` | `ACCOUNT_CREATED` | Создание организации |
| `ACCOUNT` | `ACCOUNT_SUSPENDED` | Перевод активной организации в `SUSPENDED` |
| `ACCOUNT` | `ACCOUNT_ACTIVATED` | Возврат приостановленной организации в `ACTIVE` |
| `SUBSCRIPTION` | `SUBSCRIPTION_CREATED` | Оформление новой подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_PAUSED` | Приостановка активной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_RESUMED` | Возобновление приостановленной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_CANCELED` | Отмена подписки |
| `SUBSCRIPTION` | `PERIOD_CLOSED` | Закрытие расчётного периода и переход к следующему |
| `INVOICE` | `INVOICE_ISSUED` | Выпуск счёта (`RECURRING`, `OVERAGE` или `PRORATION`) |
| `INVOICE` | `INVOICE_PAID` | Оплата открытого счёта |
| `INVOICE` | `INVOICE_VOIDED` | Аннулирование открытого счёта |
| `ACCOUNT` | `CREDITS_GRANTED` | Ручное начисление кредитов организации |
| `ACCOUNT` | `CREDITS_APPLIED` | Автоматический зачёт кредитов в новый счёт |
| `ACCOUNT` | `CREDITS_RESTORED` | Возврат зачтённых кредитов при аннулировании открытого счёта |
| `ACCOUNT` | `CREDITS_EARNED` | Начисление кредита на баланс по перерасчёту смены тарифа |
| `SUBSCRIPTION` | `SUBSCRIPTION_PLAN_CHANGED` | Применение смены тарифа или числа мест внутри периода |
