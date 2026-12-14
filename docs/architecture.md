# Architecture

This document describes the current Kafka-based architecture. The earlier milestones
and HTTP service diagrams are in [Pre-Kafka architecture](architecture_old.md).

## Current spending flow

```mermaid
sequenceDiagram
    actor C as HTTP client
    participant E as Expense
    participant K as Kafka
    participant B as Budget
    participant N as Notification
    C->>E: POST /api/expenses
    E->>E: Commit expense and outbox
    E-->>C: 201 Created
    E->>K: Publish ExpenseRegistered
    K->>B: Deliver expense
    B->>B: Commit inbox, source expense, total and any crossing outbox
    B->>K: Publish BudgetExceeded on a crossing
    K->>N: Deliver crossing
    N->>N: Commit inbox and unread notification
```

The public HTTP APIs and service-owned databases remain independent. Budget
locks the matching row for expense application and limit edits. Reaching the
limit exactly sends no event. Raising a limit can allow a later expense to cross
again. A missing budget is recorded as ignored, including on subsequent replay.
Budget creation and limit edits during an outage can affect delayed expenses
because matching uses the state visible at consumption time.

Run **one application instance and one active publisher per producing service**.
Each worker takes up to 32 visible pending rows in sequence-number order, waits
for the broker acknowledgment and marks the row published. A delayed or failed
head row holds up later visible rows. Concurrent transactions can become visible
in a different order than their sequence allocation. A failed send schedules a
retry with exponential backoff capped at 60 seconds. A failed mark-published
update uses the same retry schedule. If the database cannot store the retry
deadline, the active worker pauses for 60 seconds before reading the head again. A crash between send and
marking the row can duplicate delivery with the same event ID, key and payload.
Each consumer processes a partition sequentially. The database commit precedes
the offset commit. Together these rules provide at-least-once delivery with
deduplicated business effects.

The two source topics and their matching `.DLT` topics each have three partitions
and one replica locally. Broker retention is seven days. Size retention is
unlimited. Plan outage and replay windows within the time retention and monitor
available disk. Both databases retain outbox rows, and inbox and source-expense
records have no automatic deletion. H2 loses these records when a JVM stops.
[Event contracts and fixtures](../contracts/events/)

### Inspect delivery and recover a record

From the repository root, define this shorthand in Bash. In the following
commands, choose the group or service that owns the affected records.

```sh
dc() { docker compose -f compose.yml -f compose.kafka.yml "$@"; }
dc exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:19092 --describe --group budget-service-v1
dc exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:19092 --describe --group notification-service-v1
curl -fsS localhost:8081/actuator/metrics/outbox.pending
curl -fsS localhost:8081/actuator/metrics/outbox.oldest.seconds
curl -fsS localhost:8081/actuator/metrics/outbox.publish.failures
curl -fsS localhost:8081/actuator/metrics/outbox.mark.failures
curl -fsS localhost:8082/actuator/metrics/events.duplicates
curl -fsS localhost:8082/actuator/metrics/events.ignored
curl -fsS localhost:8082/actuator/metrics/events.dlt.failures
dc logs expense-service budget-service notification-service
```

Counters start on the first occurrence and describe the current process. The
backlog gauges read the database. Publisher and processing logs carry IDs for
tracing an event across services. For a broker outage demonstration, stop Kafka
with `dc stop kafka`, POST an expense, inspect the pending gauge, then run
`dc start kafka` and poll the budget. To demonstrate consumer lag, stop Budget
or Notification individually, POST a crossing expense, inspect the group, then
restart the consumer. Use an isolated stack for these exercises.

Malformed JSON, unsupported contracts and overflow preserve the original bytes
and key in the source partition's DLT. Headers identify the source topic,
partition, offset, failure reason and available envelope IDs. A failure to
publish the DLT record leaves the source offset pending. Temporary database
failures also retain the offset and retry until recovery. DLT delivery itself
can duplicate across crashes.

Build the DLT operator with JDK 21 from the repository root.
List DLT entries with metadata, then inspect one selected **DLT partition and
offset**. Replace the example coordinates with those of the selected record.

```sh
tools/kafka-dlt/mvnw -f tools/kafka-dlt/pom.xml package
dc exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:19092 --topic expense.registered.v1.DLT --from-beginning --property print.partition=true --property print.offset=true --property print.headers=true --property print.key=true --timeout-ms 5000
java -jar tools/kafka-dlt/target/kafka-dlt.jar inspect expense.registered.v1 0 42
java -jar tools/kafka-dlt/target/kafka-dlt.jar replay expense.registered.v1 0 42 --repair /tmp/corrected-event.json
```

Omit `--repair` to replay the original after correcting the business condition.
The replay tool validates the envelope, keeps valid identifiers, uses the original
key and partition, and prints the destination offset after acknowledgment. Trace
the event and correlation IDs in the logs and check totals and read state.
Later events may already have changed the budget. Even a successful repaired
replay can require reconciliation of totals, crossing notifications or ignored
expenses. Historical reconstruction requires a separate projection and an
explicit plan for notification effects.

### Cutover and rollback

Pause new expense writes and drain the in-flight HTTP chain. Deploy all three
Kafka-enabled services, provision their topics and verify readiness before
resuming writes. V3 adds delivery tables while preserving existing expenses,
totals and notifications. Only new expenses enter the outbox. For rollback,
pause writes again, drain or reconcile pending outbox, broker and DLT work,
then restore the earlier HTTP services together. Running both transports or
automatically publishing old expenses would duplicate effects.
