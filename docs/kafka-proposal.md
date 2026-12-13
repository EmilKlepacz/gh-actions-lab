# Kafka integration proposal

For the coding task, use the [agent implementation brief and acceptance criteria](kafka-implementation.md).

Status: design proposal, not an implemented Kafka integration. The current
applications and `compose.yml` still use HTTP between services. The configuration
below is a proposed implementation template; it has not been run as a Kafka stack.

## Recommendation

Replace the two internal HTTP calls with durable events. Keep the public REST
APIs and each service's database. Use transactional outboxes in Expense and Budget,
and duplicate-safe consumers in Budget and Notification. Start with a polling
outbox publisher inside each producing service; Kafka Connect, Debezium, Kafka
Streams and a schema registry are not required for this first implementation.

Kafka is useful here if the goal is to learn event-driven services, tolerate
downstream outages, or add independent consumers such as reporting. For the
current small application it adds operational complexity; throughput alone does
not justify it. The concrete benefit is accepting an expense while Budget or
Notification is unavailable and completing the work when they recover.

## Current architecture

The repository has three Java 21 / Spring Boot 4.1.3 applications. Each has an
independent Maven build, Flyway migrations and database credentials. Locally,
one PostgreSQL 17.12 container hosts all three databases; H2 is an alternative
per-JVM development profile. Notification currently stores notifications for
the API to return; it does not send email or push messages.

```mermaid
flowchart LR
    C[HTTP client]
    E[Expense :8081]
    B[Budget :8082]
    N[Notification :8083]
    C -->|Create/read expenses| E
    C -->|Manage/read budgets| B
    C -->|Read/mark notifications| N
    E -->|Synchronous HTTP: registered expense| B
    B -->|Synchronous HTTP: limit crossed| N
    subgraph PG[One local PostgreSQL instance]
        ED[(expense_db)]
        BD[(budget_db)]
        ND[(notification_db)]
    end
    E --> ED
    B --> BD
    N --> ND
```

`ExpenseController.register()` calls the transactional `ExpenseService.register()`
and then `BudgetClient.send()`. Budget locks the matching budget, increments the
total, commits, and then its controller calls `NotificationClient.send()` when
the limit is crossed. Finally, Notification saves an unread notification.

Consequently, a downstream failure can return HTTP 502 even though the expense
and possibly the budget update have already committed. There are no automatic
HTTP retries or consumer deduplication. Repeating a POST can create another
expense, and submitting the same registered expense to Budget can count it twice.

Source: [Expense controller](../services/expense-service/src/main/java/com/example/expense/controller/ExpenseController.java),
[Budget processing](../services/budget-service/src/main/java/com/example/budget/service/BudgetService.java),
[Budget controller](../services/budget-service/src/main/java/com/example/budget/controller/BudgetController.java),
[Notification service](../services/notification-service/src/main/java/com/example/notification/service/NotificationService.java).

## Proposed architecture

An outbox is a database table containing events waiting to be published. Writing
the business row and its outbox row in the same database transaction closes the
gap between saving data and publishing its event.

```mermaid
flowchart LR
    C[HTTP client]
    E[Expense API]
    B[Budget API and consumer]
    N[Notification API and consumer]
    C -->|HTTP| E
    C -->|HTTP| B
    C -->|HTTP| N
    E -->|One transaction| ED[(expense_db: expense + outbox)]
    ED --> EP[Expense outbox publisher]
    subgraph K[Kafka]
        ER[expense.registered.v1]
        BE[budget.exceeded.v1]
        DLT[Dead-letter topics]
    end
    EP --> ER
    ER --> B
    B -->|One transaction| BD[(budget_db: budget + inbox + outbox)]
    BD --> BP[Budget outbox publisher]
    BP --> BE
    BE --> N
    N -->|One transaction| ND[(notification_db: notification + inbox)]
    B -.->|Invalid event| DLT
    N -.->|Invalid event| DLT
```

The publishers run inside their owning applications. There are still three
applications and three databases, plus one Kafka broker for local development.
An inbox records which events a consumer has already processed.

| Topic | Producer | Consumer group | Record key |
| --- | --- | --- | --- |
| `expense.registered.v1` | Expense outbox publisher | `budget-service-v1` | `userId:category:currency:YYYY-MM` |
| `budget.exceeded.v1` | Budget outbox publisher | `notification-service-v1` | `budgetId` |
| `expense.registered.v1.DLT` | Budget error handler | Explicit operator recovery | Original key |
| `budget.exceeded.v1.DLT` | Notification error handler | Explicit operator recovery | Original key |

Start with three partitions per topic and one replica locally. Multiple instances
of a service share its consumer group. A later analytics service gets a separate
group so it receives its own copy of the events.

Use a versioned JSON envelope with `eventId`, `eventType`, `schemaVersion`,
`occurredAt`, `correlationId` and `payload`. Generate the event ID once when writing
the outbox and preserve it on every retry. Expense payload: `expenseId`, `userId`,
`amount`, `currency`, `category`, `expenseDate`. Budget payload: `budgetId`,
`userId`, `triggeringExpenseId`, `category`, `budgetMonth`, `spentAmount`,
`monthlyLimit`, `currency`. Use decimal strings for money on the wire and
`BigDecimal` in Java. Notification formats its message from that snapshot.
Do not pass JPA entities or Java class names as the event contract.

## New flow: crossing a 100 PLN budget

1. The client creates a budget through the existing Budget REST API.
2. The client registers a 5 PLN expense when spending is already 100 PLN.
   Expense saves the expense and `ExpenseRegistered` outbox row together.
3. Expense returns **201 Created as soon as its database transaction commits**.
   This confirms the expense exists, not that downstream processing is complete.
4. Expense's publisher sends the stored event to `expense.registered.v1` and
   marks it published only after Kafka acknowledges it.
5. Budget consumes it. In one database transaction it inserts the inbox marker,
   locks the matching budget, updates spending to 105 PLN, and inserts a
   `BudgetExceeded` outbox row. A duplicate causes no business changes.
6. Only after that database transaction commits may the listener complete and
   its Kafka offset advance. Budget's publisher sends `budget.exceeded.v1`.
7. Notification consumes that event and commits both its inbox marker and one
   unread `BUDGET_EXCEEDED` notification, then allows the offset to advance.
8. The client polls the existing budget and notification GET endpoints. A further
   2.50 PLN expense eventually raises spending to 107.50 PLN without another
   crossing notification.

```mermaid
sequenceDiagram
    actor C as Client
    participant E as Expense
    participant K as Kafka
    participant B as Budget
    participant N as Notification
    C->>E: POST /api/expenses
    E->>E: Commit expense + outbox
    E-->>C: 201 Created
    E->>K: Publish ExpenseRegistered
    K->>B: Deliver event
    B->>B: Commit inbox + budget + outbox
    B->>K: Commit consumed offset
    B->>K: Publish BudgetExceeded
    K->>N: Deliver event
    N->>N: Commit inbox + notification
    N->>K: Commit consumed offset
    C->>B: GET budget (may require polling)
    C->>N: GET notifications (may require polling)
```

## Reliability and business semantics

Use **at-least-once delivery with idempotent database effects**. Kafka transactions
alone cannot atomically commit PostgreSQL and Kafka. Spring's synchronized
transactions still have a second-commit failure window; the outbox avoids relying
on that window for delivery. See [Spring Kafka transaction behavior](https://docs.spring.io/spring-kafka/reference/kafka/transactions.html).

| Failure | Required behavior |
| --- | --- |
| Kafka unavailable | Expense can still commit; the outbox accumulates pending events and retries later. Monitor backlog and disk capacity. |
| Publisher crashes after sending but before marking published | It resends the same event ID; the consumer deduplicates it. |
| Consumer crashes after DB commit but before offset commit | Kafka redelivers; the inbox prevents another budget increment or notification. |
| Consumer's database unavailable | Roll back, retain the offset and retry/pause the partition; do not discard business events because an outage lasts longer than a retry count. |
| Malformed event or unsupported schema | Publish to the DLT, verify that publish succeeded, then advance the source offset; alert and retain the original record and error metadata. |
| Budget total exceeds storage capacity | Treat as a permanent business failure requiring reconciliation. The original Expense POST already succeeded; it cannot receive a later HTTP 409/502. |

Make inbox uniqueness database-enforced, e.g. `(consumer_name, event_id)`, with
an atomic insert-if-absent inside the business transaction. A check followed by
an unconstrained insert is unsafe. Budget should also uniquely record the source
`expenseId`, protecting against accidental republishing with a new event ID.
Implement this for both PostgreSQL and H2 if both profiles remain supported;
do not catch a constraint violation and continue in an already failed transaction.
Keep deduplication records at least as long as supported replay/backfill history.

Preserve the current business rules: match user, category, currency and expense
month; notify only on a transition from at-or-below to above the limit; a limit
edit itself sends no notification. Another later crossing after a limit increase
can legitimately produce another notification.

Initially, a missing budget is a recorded no-op, matching today's intent: mark
the event processed, count it in metrics, and do not retry forever. **With delayed
delivery, matching now happens at consumption time.** A budget created, or a
limit edited, during a backlog can therefore affect the result. Create the budget
before recording expenses in the demo. If expense-time policy is required, add
versioned budget history and explicit effective-time rules before implementation;
Kafka alone does not order REST budget edits against expense events.

Keys place related events in one partition, but do not establish database commit
order across multiple publishers. Start with one active ordered publisher per
service; stop on a failed send instead of skipping ahead. Multiple publishers
require per-key sequencing/ownership. Consumers should process each partition
sequentially and keep Budget's existing row locks. Avoid retry topics initially,
because letting later events overtake failed ones can change crossing behavior.
DLT recovery also needs reconciliation if later events have already been applied.

Kafka does not deduplicate two separate client POST requests. Add an HTTP
`Idempotency-Key` contract with a unique database record, request hash and stored
result if clients must safely retry expense creation after a timeout.

## Implementation plan

| Area | Concrete change |
| --- | --- |
| All three `pom.xml` files | Add Boot-managed `org.springframework.boot:spring-boot-starter-kafka`; add Kafka integration-test support. Keep the existing Boot parent version. |
| Event contracts | Add versioned JSON schemas and fixtures, including validation and compatibility tests. Keep service builds independent. |
| Expense | Add a new Flyway migration for `outbox_event`; write it in `ExpenseService.register()`; remove `BudgetClient.send()` from `ExpenseController`; add a publisher using `KafkaTemplate`. |
| Budget | Add inbox/source-expense uniqueness and an outbox migration. Add an `@KafkaListener` that calls a separate transactional application service. Reuse matching, row locking, overflow and crossing logic; write the crossing event in that transaction. Remove `NotificationClient` from this flow. |
| Notification | Add an inbox migration and `@KafkaListener`; deduplicate and create the notification in one transaction. Keep list/read APIs. |
| Publisher | Store event ID, key, topic, JSON payload, creation time, published time, attempt count and next attempt time; index pending rows. Retry failures with backoff and mark published only on confirmed send. |
| Configuration | Add Kafka properties, explicit topic creation, group IDs, validation, error handling and publisher scheduling. Remove unused HTTP URL settings after cutover. |
| Local infrastructure | Add a KRaft broker and persistent volume, separate host/container listeners, a health check, and explicit topic provisioning. |
| Tests and CI | Add Kafka + PostgreSQL Testcontainers tests and a full-stack eventual-consistency scenario. Extend workflow path filters to cover shared schemas/infrastructure and add a stack smoke-test workflow. |
| Operations | Expose consumer lag, oldest pending outbox age, publish failures, duplicates, ignored expenses and DLT count. Carry event/expense/correlation IDs in logs. Provide a controlled replay command. |

Use new migrations such as V3; never edit applied V1/V2 migrations. The optional
HTTP idempotency contract needs its own persistence migration as well.

For Spring, use a record listener with auto-commit disabled. Have it call a
separate `@Transactional` bean and return only after that bean commits. Configure
the container to commit offsets after successful processing; propagate failures
to the error handler. `KafkaTemplate` and `@KafkaListener` are supported by
[Spring Boot's Kafka integration](https://docs.spring.io/spring-boot/4.1/reference/messaging/kafka.html).

For the lab, perform a coordinated cutover: pause new expense writes, allow
in-flight HTTP requests to finish, deploy the three Kafka-enabled applications,
and resume. Retire the two internal POST endpoints so they cannot bypass inbox
handling. Do not send both HTTP and Kafka for the same operation. Keep existing
budget totals; publish only new expenses after cutover. Replaying all existing
expenses into those totals would double-count them. Historical rebuilding needs
a separate empty projection and notification suppression/reconciliation.

## Running locally after implementation

### Compose template

Create `compose.kafka.yml` at the repository root with this content. It overlays
the existing Compose file. This template provisions a broker and connection
settings; it does not add event handling to the current Java applications.
The pinned image and listener layout follow the [Apache Kafka Docker guide](https://kafka.apache.org/41/getting-started/docker/)
and [official single-node example](https://github.com/apache/kafka/blob/4.1.2/docker/examples/docker-compose-files/single-node/plaintext/docker-compose.yml).

```yaml
services:
  kafka:
    image: apache/kafka:4.1.2
    ports:
      - "127.0.0.1:9092:9092"
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: INTERNAL://:19092,EXTERNAL://:9092,CONTROLLER://:9093
      KAFKA_ADVERTISED_LISTENERS: INTERNAL://kafka:19092,EXTERNAL://localhost:9092
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: INTERNAL:PLAINTEXT,EXTERNAL:PLAINTEXT,CONTROLLER:PLAINTEXT
      KAFKA_INTER_BROKER_LISTENER_NAME: INTERNAL
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@kafka:9093
      CLUSTER_ID: 4L6g3nShT-eMCtK--X86sw
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_MIN_ISR: 1
      KAFKA_AUTO_CREATE_TOPICS_ENABLE: "false"
      KAFKA_LOG_DIRS: /tmp/kraft-combined-logs
    volumes:
      - kafka_data:/tmp/kraft-combined-logs
    healthcheck:
      test: ["CMD", "/opt/kafka/bin/kafka-topics.sh", "--bootstrap-server", "kafka:19092", "--list"]
      interval: 5s
      timeout: 5s
      retries: 20
      start_period: 15s
  expense-service:
    environment:
      SPRING_KAFKA_BOOTSTRAP_SERVERS: kafka:19092
    depends_on:
      kafka:
        condition: service_healthy
  budget-service:
    environment:
      SPRING_KAFKA_BOOTSTRAP_SERVERS: kafka:19092
      SPRING_KAFKA_CONSUMER_GROUP_ID: budget-service-v1
    depends_on:
      kafka:
        condition: service_healthy
  notification-service:
    environment:
      SPRING_KAFKA_BOOTSTRAP_SERVERS: kafka:19092
      SPRING_KAFKA_CONSUMER_GROUP_ID: notification-service-v1
    depends_on:
      kafka:
        condition: service_healthy
volumes:
  kafka_data:
```

KRaft handles Kafka metadata without ZooKeeper. Host JVMs connect to
`localhost:9092`; Compose applications connect to `kafka:19092`. A container's
`localhost` refers to itself. Bootstrap and advertised addresses must both be
reachable by the client.

Prepare `.env` using the existing README, retaining existing credentials. Then
run from the repository root, after saving the overlay:

```sh
# Start infrastructure and wait for its health checks.
docker compose -f compose.yml -f compose.kafka.yml up -d --wait postgres kafka

# Explicit topic provisioning; safe to repeat for topics already present.
for topic in expense.registered.v1 budget.exceeded.v1 expense.registered.v1.DLT budget.exceeded.v1.DLT; do
  docker compose -f compose.yml -f compose.kafka.yml exec -T kafka \
    /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:19092 \
    --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1
done

# Requires the Java integration described above.
docker compose -f compose.yml -f compose.kafka.yml up -d --build
docker compose -f compose.yml -f compose.kafka.yml ps
docker compose -f compose.yml -f compose.kafka.yml logs -f expense-service budget-service notification-service
```

Kafka retains events for a configured period, not forever; choose retention to
cover the supported outage and replay window, and monitor storage. One broker,
replication factor one and plaintext listeners are local development settings.
A production deployment needs replicated brokers, authentication/authorization,
TLS, retention planning and monitoring.

### Spring configuration template

Merge this under the existing `spring` key in each application's configuration;
do not add a second duplicate root key. This example transports JSON as strings,
so listener code must parse and validate the event envelope explicitly.

```yaml
spring:
  kafka:
    bootstrap-servers: ${SPRING_KAFKA_BOOTSTRAP_SERVERS:localhost:9092}
    producer:
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.apache.kafka.common.serialization.StringSerializer
      acks: all
      properties:
        enable.idempotence: true
    consumer:
      enable-auto-commit: false
      auto-offset-reset: earliest
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
    listener:
      ack-mode: record
```

Set the group IDs from the table above in Budget and Notification, or through
the Compose environment. This YAML is not a complete reliability implementation:
the outbox, inbox and error handler remain application code. Producer idempotence
reduces duplicates from Kafka send retries, but does not replace consumer
deduplication when an outbox row is republished after a restart. See
[Kafka producer configuration](https://kafka.apache.org/41/configuration/producer-configs/)
and [Spring listener acknowledgment modes](https://docs.spring.io/spring-kafka/reference/kafka/receiving-messages/message-listener-container.html).

### Running the Java services in an IDE

Start only `postgres` and `kafka` with the first Compose command. Stop any running
Compose application containers before using their ports on the host. For each
IDE run configuration use:

| Setting | Expense | Budget | Notification |
| --- | --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `postgres` | `postgres` | `postgres` |
| `SERVER_PORT` | `8081` | `8082` | `8083` |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | `localhost:9092` | `localhost:9092` |
| `SPRING_KAFKA_CONSUMER_GROUP_ID` | Not needed | `budget-service-v1` | `notification-service-v1` |
| `DB_URL` | `jdbc:postgresql://localhost:5432/expense_db` | `jdbc:postgresql://localhost:5432/budget_db` | `jdbc:postgresql://localhost:5432/notification_db` |

Also set each service's `DB_USERNAME` and `DB_PASSWORD` to its values from `.env`.
Compose's `.env` is not automatically exported into an IDE or shell. Run the
application main classes, or `./mvnw spring-boot:run` from each service directory
with the same environment variables. Use PostgreSQL for recovery testing: H2's
in-memory inbox and business state disappear on restart while Kafka offsets and
events persist, making mixed-lifetime tests misleading.

### Verify the flow and recovery

Adapt [the existing spending scenario](../requests/spending-scenario.http) to poll
with a deadline for the expected budget total and notification before asserting.
Its immediate GET assertions are not reliable after the asynchronous cutover.

1. Create a fresh user's 100 PLN budget, submit expenses of 80, 20, 5 and 2.50 PLN,
   and wait for spending of 107.50 PLN and exactly one unread notification.
2. Stop Notification, cross a fresh budget, and confirm Expense still returns
   201. Restart Notification and wait for the missing notification.
3. Stop Kafka while applications remain running, register an expense, and confirm
   it and its pending outbox row persist. Restart Kafka and confirm processing.
4. Redeliver the same event ID and confirm that totals and notification count do
   not change. Test the crash windows after publish and after consumer DB commit.
5. Exercise invalid JSON, missing budgets, overflow, concurrent expenses and
   limit edits. Verify DLT records and deliberate recovery behavior.

Inspect events and consumer lag with:

```sh
docker compose -f compose.yml -f compose.kafka.yml exec kafka \
  /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:19092 \
  --topic expense.registered.v1 --from-beginning --property print.key=true

docker compose -f compose.yml -f compose.kafka.yml exec kafka \
  /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:19092 \
  --describe --group budget-service-v1

docker compose -f compose.yml -f compose.kafka.yml exec kafka \
  /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:19092 \
  --describe --group notification-service-v1
```

The console consumer is an observer; do not give it a business consumer group's
ID. Stop the stack with `docker compose -f compose.yml -f compose.kafka.yml down`.
Omit `--volumes` to retain PostgreSQL data and Kafka records/offsets. Resetting
only one side can cause missing or repeated effects; plan resets and replays as
a coordinated operation.
