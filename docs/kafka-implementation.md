# Agent implementation brief: Kafka spending flow

Status: ready for implementation. This document specifies work to perform; it
does not claim that Kafka is already implemented. Use the existing
[architecture proposal](kafka-proposal.md) for diagrams and configuration examples.

## Objective

Replace the synchronous Expense → Budget → Notification HTTP chain with durable
Kafka events. An expense request must succeed once the expense and its outgoing
event are committed locally, without waiting for Kafka, Budget or Notification.
Downstream processing must recover after outages without double-counting expenses
or creating duplicate notifications.

Implement the application changes, migrations, local infrastructure, automated
tests, CI and documentation together. Preserve the three independent Java 21 /
Spring Boot builds and service-owned databases. Keep public API routes, validation,
response bodies and successful status codes compatible. Document that budget and
notification reads become eventually consistent.

## Scope decisions

- Use polling transactional outboxes in Expense and Budget; publishers run inside
  their applications. Use inbox deduplication in Budget and Notification.
- Support one application instance and one active publisher worker per producing
  service for this milestone. Document this deployment constraint. Do not claim
  safe multi-instance publishing without implementing and testing coordination.
- Retain both PostgreSQL and H2 profiles. Use PostgreSQL plus Kafka for restart
  and recovery tests; an in-memory H2 database is not durable across restarts.
- Preserve consumption-time budget matching. A missing budget is a recorded,
  acknowledged no-op. No historical expense backfill is performed.
- Exclude HTTP `Idempotency-Key` support, budget history/effective-time rules,
  Kafka Streams, Debezium, Kafka Connect, a schema registry, email/push delivery
  and production cluster provisioning from this milestone. Document that two
  separate expense POSTs still create two expenses.
- Remove the internal HTTP transport after cutover. Do not dual-publish through
  HTTP and Kafka or silently fall back to HTTP on Kafka failure.

## Implementation description

### 1. Define the event contracts

Add versioned JSON schemas and representative fixtures under `contracts/events/`.
Use service-local transport DTOs so every service remains independently buildable.
Validate required fields and supported versions; allow additive optional fields.
Reuse existing amount, date, category and currency restrictions where applicable.

Every envelope contains `eventId` (UUID), `eventType`, `schemaVersion` (1),
`occurredAt` (UTC instant), `correlationId` (UUID) and `payload`. Generate IDs when
the originating outbox row is written, not on publication. Carry the original
correlation ID into the Budget event. Encode money as decimal strings and handle
it as `BigDecimal`. Do not serialize JPA entities or require Java class headers.

| Topic | Event type | Payload | Record key | Consumer group |
| --- | --- | --- | --- | --- |
| `expense.registered.v1` | `ExpenseRegistered` | `expenseId`, `userId`, `amount`, `currency`, `category`, `expenseDate` | `userId:category:currency:YYYY-MM` | `budget-service-v1` |
| `budget.exceeded.v1` | `BudgetExceeded` | `budgetId`, `userId`, `triggeringExpenseId`, `category`, `budgetMonth`, `spentAmount`, `monthlyLimit`, `currency` | `budgetId` | `notification-service-v1` |

Provide `expense.registered.v1.DLT` and `budget.exceeded.v1.DLT` with the same
partition counts as their source topics. Provision all four topics explicitly
with three partitions and replication factor one for local development.

### 2. Add durable storage

Add new Flyway migrations after the existing versions. Leave applied migrations
and existing business rows intact. Hibernate must continue validating the schema.

Expense and Budget each need an `outbox_event` table containing the stable event
ID, topic, record key, serialized payload, creation time, published time, attempt
count and next attempt time. Add a suitable index for pending events. Store enough
information to reproduce the exact event on every attempt.

Budget and Notification each need an inbox with a database-enforced unique
`(consumer_name, event_id)` key. Budget additionally needs a unique source
`expenseId` record, including ignored expenses, so republishing an expense with a
new envelope ID cannot increment spending again. Insert deduplication records
atomically within the business transaction; avoid check-then-insert races and
continuing after a database error has invalidated the transaction.

Retain inbox/source-expense records for the supported replay history. Do not add
automatic deletion in this milestone. Document outbox and Kafka retention choices.

### 3. Change Expense

Inside `ExpenseService.register()`, save the expense and its `ExpenseRegistered`
outbox row in the same transaction. Return the existing response after commit.
Remove `BudgetClient` from the controller and delete its unused configuration and
transport-specific tests. No Kafka send may execute on the HTTP request path.

If the transaction fails, neither row may persist. If Kafka is unavailable, the
database transaction may still succeed and the pending event must remain durable.

### 4. Implement the outbox publishers

Add Boot-managed Spring Kafka dependencies and a scheduled, configurable publisher
in each producing service. Use acknowledged sends and producer idempotence.
Mark a row published only after a successful broker acknowledgment. Handle send
failures and timeouts with persisted, capped-backoff retry scheduling; transient
failure must not permanently abandon an event.

Use one ordered publisher worker per service. Select pending rows in deterministic
order; when the oldest pending row fails or is waiting for its retry, do not
publish later rows ahead of it. Keep broker waits bounded and separate from HTTP
transactions. A crash after acknowledgment but before marking published must
result in a resend with the same ID, key and payload. Explain that this is
at-least-once delivery, not a distributed exactly-once transaction.

### 5. Change Budget

Add a record listener for `expense.registered.v1`. Parse and validate the event,
then call a separate transactional application-service bean. In that transaction:

1. Establish event and source-expense deduplication. Already processed expenses
   have no additional business effects, even with a different envelope ID.
2. Find and lock the matching budget using the existing user/category/currency/
   expense-month criteria. If none exists, record the ignored result and commit.
3. Check storage overflow and apply the expense using the existing decimal logic.
4. On a transition from at-or-below to above the limit, write a `BudgetExceeded`
   outbox row with the resulting total and limit snapshot.
5. Commit the inbox, source-expense record, budget change and outbox together.

Preserve row locking for concurrent REST limit changes. An increase to the limit
does not itself notify; a subsequent genuine crossing may notify again. Do not
implement one-notification-per-budget uniqueness, which would suppress that case.

Retire `/internal/budgets/expenses` and `NotificationClient`. Keep public budget
creation, retrieval and limit updates. Match against budget state at consumption
time and document the effect of budget creation/limit changes during a backlog.

### 6. Change Notification

Consume `budget.exceeded.v1`. Validate the event and atomically insert an inbox
marker plus one unread `BUDGET_EXCEEDED` notification. Format the message from the
event snapshot, without querying Budget. Keep notification listing and marking
as read, including the current API response shape.

Retire `/internal/notifications`. Duplicate delivery must neither create another
notification nor reset an existing notification's read state.

### 7. Configure consumption and recovery

Disable consumer auto-commit and use record processing. A listener must return
success only after its database transaction commits; offsets may advance after
that point. Process records sequentially within each partition. Do not add
nonblocking retry topics that allow later records to overtake a failed record.

Classify errors explicitly:

| Error | Handling |
| --- | --- |
| Temporary database/network failure | Roll back, retain source offset and retry or pause with backoff; continue polling as needed to maintain group membership. Do not exhaust a small retry count and discard the record. |
| Invalid JSON, unsupported version or invalid business fields | Preserve original content and error metadata in the source topic's DLT. Advance the source offset only after confirmed DLT publication. |
| Budget storage overflow | Roll back all business/deduplication changes and quarantine as a permanent business failure requiring reconciliation. |
| DLT publication fails | Retain the source record for retry; no successful recovery or source-offset advancement. |

Preserve original topic, partition, offset, key and available event/correlation
IDs in DLT metadata. DLT delivery may itself duplicate after a crash. Provide an
explicit operator command for inspecting and replaying a selected record while
preserving valid event identity and key. Do not automatically replay the DLT.
Document that repairs or replay after later events can require budget/notification
reconciliation; replay is not a historical rebuild tool.

### 8. Provide local execution and diagnostics

Implement the `compose.kafka.yml` overlay from the proposal, adjusting it as
needed after actual validation. Preserve the existing PostgreSQL volume and
credential setup. Configure `kafka:19092` for containers and `localhost:9092` for
host JVMs, a persistent Kafka volume and an operational broker health check.

Provide `scripts/run-kafka-local.sh` that validates prerequisites, starts and
waits for infrastructure, provisions the four topics idempotently, builds/starts
the services and waits for application readiness with a deadline. It must not
overwrite `.env`, delete volumes or print secrets. A repeat invocation must be safe.

Provide `scripts/kafka-smoke-test.sh` that creates fresh test data, calls the public
APIs and polls for the expected results with a configurable deadline (default
30 seconds). Treat this as a test timeout, not a production latency guarantee.
Make failures print useful diagnostics and return nonzero.

Expose pending outbox count/oldest age, publish failures, duplicate/ignored-event
counts and DLT failures. Provide commands for consumer lag and DLT inspection.
Include event, expense and correlation IDs in relevant logs without exposing
credentials or logging unnecessary personal data.

### 9. Finish tests, CI and documentation

Keep unit tests and H2 integration tests runnable without an external broker.
Use explicit test configuration where listeners/publishers should be disabled;
do not disable Kafka implicitly in production. Add real Kafka + PostgreSQL
Testcontainers coverage for delivery and recovery, rather than only mocked sends.

Keep `./mvnw verify` and `./mvnw verify -Ppostgres-it` working in every service.
Include relevant Kafka integration tests in the Docker-backed verification path.
Update workflow triggers for shared contracts and Kafka infrastructure; add a
full-stack smoke test. Use bounded polling instead of fixed sleeps for assertions.

Update README, architecture documentation and the HTTP spending scenario. If the
HTTP client cannot reliably poll, make the smoke script the authoritative automated
scenario and label the HTTP script's manual wait steps clearly. Include Compose
and IDE instructions, outage demonstrations, shutdown preserving volumes, retention,
DLT recovery and the one-instance deployment constraint.

Describe a coordinated cutover: pause new expense writes, drain the HTTP chain,
deploy all services, resume, and publish only new events. Preserve existing totals
and notifications; never automatically republish all historical expenses. State
that rollback requires reconciling/draining pending Kafka work before restoring
HTTP, rather than running both transports at once.

## Acceptance criteria

Each criterion needs a passing automated test or the explicitly requested local
verification evidence. Do not mark infrastructure behavior verified using mocks.

| ID | Scenario | Required result |
| --- | --- | --- |
| AC-01 | Register a valid expense | Existing response/status are preserved; exactly one expense and one outbox event commit together. No downstream HTTP call or synchronous Kafka send occurs. |
| AC-02 | Force expense/outbox transaction failure | Neither the expense nor the outbox row remains; no event is published. |
| AC-03 | Existing application, Kafka stopped | Expense POST still returns 201 while its database is available. Event remains pending; restarting Kafka delivers it without resubmitting the POST. |
| AC-04 | Fresh 100 PLN budget; expenses 80, 20, 5, 2.50 | Eventually spent amount is 107.50 and remaining amount is -7.50. Exactly one unread crossing notification exists; reaching 100 exactly does not notify. |
| AC-05 | Budget or Notification unavailable | Expense creation succeeds. Restarting the unavailable consumer completes pending work without duplicate effects. Test each service separately. |
| AC-06 | Publish acknowledged; publisher fails before marking row | Retry uses the identical event ID/key/payload; the budget increment or notification occurs once. Test both producing services. |
| AC-07 | Consumer DB commits; process fails before offset commit | Redelivery creates no additional effects. Demonstrate for both Budget and Notification with an actual uncommitted Kafka offset. |
| AC-08 | Same event repeatedly delivered, including after restart | Spending and notification count remain unchanged after first processing. A read notification remains read. |
| AC-09 | Same expense payload/expenseId with a different eventId | Budget applies that expense at most once; no extra crossing event is produced. |
| AC-10 | Inject Budget or Notification transaction failure | All changes in that transaction roll back together; retry succeeds once. A rolled-back inbox marker does not suppress recovery. |
| AC-11 | No matching budget at consumption time | Expense is recorded as ignored and acknowledged. Replay after creating a budget still does not apply the previously ignored expense. |
| AC-12 | Raise limit after spending is 107.50 | Raising to 120 yields 12.50 remaining and no new notification. A later expense of 20 crosses to 127.50 and creates one additional notification. |
| AC-13 | Many concurrent expenses for one budget | Final total equals the sum of unique expenses. Crossing events are not duplicated by races; existing row-lock protection remains effective. |
| AC-14 | Invalid JSON/version/fields or numeric overflow | Original event is quarantined with diagnostics; business state is unchanged. Overflow does not wrap, truncate or count as processed. |
| AC-15 | DLT send fails | Source offset is not advanced past the failing record. After repair, DLT publication and source recovery complete without losing the record. |
| AC-16 | Consumer database outage lasts beyond normal retries | Event is not discarded or classified as permanently invalid. Recovery applies it once. |
| AC-17 | Publisher's first pending event fails | Later pending events are not published ahead of it; after recovery all are published in the documented order. |
| AC-18 | Event contract fixtures | Producers conform to schemas; consumers accept valid fixtures/additive optional fields and reject unsupported versions or invalid required fields. |
| AC-19 | Existing populated database upgraded | New migrations succeed on H2 and PostgreSQL; old migrations are unchanged and business data/totals remain intact. Historical expenses are not automatically emitted. |
| AC-20 | Clean local setup and repeated startup command | The documented script creates four correctly configured topics and starts the working flow. A repeat invocation preserves data and succeeds. |
| AC-21 | Compose versus IDE execution | Demonstrate the full flow with container addresses and with services using the documented host address/configuration. |
| AC-22 | Stack stopped and restarted without volume deletion | Database rows, pending outboxes, Kafka records and committed offsets persist; processing resumes without duplicate business effects. |
| AC-23 | Tests and CI | All three Maven verification paths pass as documented; real Kafka/PostgreSQL recovery tests and the stack smoke test run in CI with bounded timeouts. |
| AC-24 | Public API regression and transport removal | Existing validation, retrieval and mark-read behavior remain compatible. Internal POST endpoints and outgoing HTTP clients/settings are retired; asynchronous processing is the only integration path. |
| AC-25 | Diagnosis and replay | Operators can observe a pending outbox, lag and DLT failure, then inspect/replay a selected event using documented commands and trace its outcome by IDs. |

## Completion evidence

Run the following from the repository root and report the outcomes:

```sh
for service in expense-service budget-service notification-service; do
  (cd "services/$service" && ./mvnw verify) || exit 1
  (cd "services/$service" && ./mvnw verify -Ppostgres-it) || exit 1
done

docker compose -f compose.yml -f compose.kafka.yml config --quiet
./scripts/run-kafka-local.sh
./scripts/kafka-smoke-test.sh
git diff --check
```

Do not print resolved Compose configuration containing database secrets. For
recovery checks use isolated test databases/containers rather than destructive
resets of the user's existing volumes.

Deliver the implementation, tests, scripts, migrations, CI and documentation in
the repository. In the final report, map AC IDs to test names or manual evidence,
list exact commands run and their outcomes, and identify any unverified criteria.
A YAML syntax check alone does not establish that the stack works. Do not mark
the task complete while required behavior remains unimplemented or unverified.
