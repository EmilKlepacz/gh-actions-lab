# Pre-Kafka architecture

This document records the earlier greeting application and HTTP-based spending services.
See [the current architecture](architecture.md) for the Kafka implementation.

## Implementation history

| Milestone | What changed | Repository snapshot |
| --- | --- | --- |
| Greeting application | One Spring Boot app served `GET /` by reading a greeting from PostgreSQL. Compose ran the database and Flyway initialized its schema. | [`fd26dcd`](https://github.com/EmilKlepacz/gh-actions-lab/commit/fd26dcd1bf61d3f5f1cddbcfc1c1d98304a0e17c) |
| In-memory profile | The same app could run against H2, giving tests a database inside the JVM. | [`49c097b`](https://github.com/EmilKlepacz/gh-actions-lab/commit/49c097b405c3aa1a4789da1d729705775852a8a5) |
| Spending services | Expense, Budget and Notification gained separate builds, databases, migrations and CI workflows. Compose runs all three apps and one PostgreSQL instance. | [`533270a`](https://github.com/EmilKlepacz/gh-actions-lab/commit/533270a7d7a7fa5acd58729da18e1abf853853cd) |

## Historical HTTP baseline

The following diagrams document the pre-Kafka service interaction.

## HTTP baseline · local infrastructure

```mermaid
flowchart TB
    Client["HTTP client on the host"]
    subgraph Stack["Docker Compose"]
        E["expense-service"]
        B["budget-service"]
        N["notification-service"]
        subgraph PG["One PostgreSQL instance · postgres:5432"]
            ED[("expense_db")]
            BD[("budget_db")]
            ND[("notification_db")]
        end
        E -->|Registered expense via HTTP| B
        B -->|Limit crossing via HTTP| N
        E -->|JDBC| ED
        B -->|JDBC| BD
        N -->|JDBC| ND
    end
    Client -->|8081 · expenses| E
    Client -->|8082 · budgets| B
    Client -->|8083 · notifications| N
```

The host ports bind to loopback. Inside Compose, each app listens on port 8080 and calls its downstream service by Compose name. Each app waits for PostgreSQL's health check, connects with its own database login and applies its own Flyway migrations. The three databases share the `service_databases` volume. For a run outside Compose, the default H2 profile gives each JVM its own in-memory database. [Compose configuration](https://github.com/EmilKlepacz/gh-actions-lab/blob/533270a7d7a7fa5acd58729da18e1abf853853cd/compose.yml) · [Database provisioning](https://github.com/EmilKlepacz/gh-actions-lab/blob/533270a7d7a7fa5acd58729da18e1abf853853cd/infrastructure/postgres/init.sql)

## HTTP baseline · crossing a budget limit

In the spending scenario, a user has spent exactly 100 PLN against a 100 PLN December groceries budget. Registering another 5 PLN triggers the full call chain.

```mermaid
sequenceDiagram
    actor C as HTTP client
    participant E as Expense
    participant B as Budget
    participant N as Notification
    C->>E: POST /api/expenses
    E->>E: Commit the 5 PLN expense
    E->>B: POST /internal/budgets/expenses
    B->>B: Lock matching budget and commit total of 105 PLN
    B->>N: POST /internal/notifications
    N->>N: Commit unread BUDGET_EXCEEDED notification
    N-->>B: 201 Created
    B-->>E: 204 No Content
    E-->>C: 201 Created with expense ID
```

Budget matches on user, category, currency and expense month. With no match it returns 204 immediately. With a match it updates the total and sends a notification only when spending moves from at or below the limit to above it. The next 2.50 PLN expense therefore raises the total to 107.50 PLN and the unread count stays at one. [Runnable spending scenario](https://github.com/EmilKlepacz/gh-actions-lab/blob/533270a7d7a7fa5acd58729da18e1abf853853cd/requests/spending-scenario.http)

The client waits for the downstream calls, but each service commits independently. If Notification is unavailable during the crossing, the caller can receive 502 with both the expense and the new budget total already saved. The HTTP clients do not retry. Repeating the original POST can record the expense and count the spending again. [Expense controller](https://github.com/EmilKlepacz/gh-actions-lab/blob/533270a7d7a7fa5acd58729da18e1abf853853cd/services/expense-service/src/main/java/com/example/expense/controller/ExpenseController.java) · [Budget controller](https://github.com/EmilKlepacz/gh-actions-lab/blob/533270a7d7a7fa5acd58729da18e1abf853853cd/services/budget-service/src/main/java/com/example/budget/controller/BudgetController.java) · [Budget processing](https://github.com/EmilKlepacz/gh-actions-lab/blob/533270a7d7a7fa5acd58729da18e1abf853853cd/services/budget-service/src/main/java/com/example/budget/service/BudgetService.java)
