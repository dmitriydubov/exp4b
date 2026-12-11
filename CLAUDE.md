# subscription-billing

Сервис биллинга подписок и квот потребления: одна корневая сборка Gradle — тарифы, организации, подписки, идемпотентный
учёт потребления, счета и транзакционный аудит на Spring Boot 4, Spring JDBC и H2 (режим PostgreSQL). Устройство пакетов,
инварианты и HTTP API — `README.md`, конфигурация и схема таблиц — `docs/operations.md`, реестр проверенных фактов
документации — `docs/verified-docs.md`.
gauntlet охраняет корневую сборку (`module=` пуст в `gauntlet/config/gauntlet.properties`).

@gauntlet/RULES.md
