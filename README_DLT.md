# DLT testing and recovery operator

A **dead-letter topic (DLT)** keeps rejected events and their failure details for
investigation. The **`kafka-dlt` operator** is a Java command-line tool that lets you
`inspect` a selected DLT record and `replay` it after fixing the problem. Use
`--repair FILE` to supply corrected JSON.

## Why schema version 2 is rejected

`schemaVersion` identifies the application's event format, not the Kafka server
version. [Budget's validator](services/budget-service/src/main/java/com/example/budget/events/Incoming.java)
currently accepts only `ExpenseRegistered` events with `"schemaVersion": 1`.
Changing that field to `2` produces valid JSON but an unsupported event contract.
Kafka stores it; Budget rejects it before updating spending.

```mermaid
flowchart TD
    T["Console producer sends JSON"] --> K["expense.registered.v1"]
    K --> L["Spring Kafka calls Budget's listener"]
    L --> V{"Supported version and valid fields?"}
    V -->|"Yes: version 1"| B["Deduplicate and update the matching budget"]
    V -->|"No: version 2"| Q["Listener catches InvalidEvent"]
    Q --> D["Publish original record to expense.registered.v1.DLT"]
    D --> O["Operator: inspect, repair, replay"]
    O --> K
```

The [listener](services/budget-service/src/main/java/com/example/budget/events/EventListener.java)
explicitly publishes to `source.topic() + ".DLT"`; Kafka does not do this
automatically. Budget must be running to process the source topic.

## 1. Build the operator and start the stack

Use JDK 21, Docker Compose, curl and `uuidgen`. Start in the repository root;
configure `.env` as described in the [main README](README.md).

```sh
cd tools/kafka-dlt
./mvnw package
java -jar target/kafka-dlt.jar --help
cd ../..

./scripts/run-kafka-local.sh
dc() { docker compose -f compose.yml -f compose.kafka.yml "$@"; }
dlt() { java -jar tools/kafka-dlt/target/kafka-dlt.jar "$@"; }
```

The tool has its own Maven wrapper (`mvnw.cmd` on Windows). From the repository
root you can also build with `tools/kafka-dlt/mvnw -f tools/kafka-dlt/pom.xml package`.
The operator uses `localhost:9092`; override with `--bootstrap HOST:PORT` if needed.
Run the remaining steps in the same terminal to retain the variables and functions.

## 2. Create a demo budget and event

This complete version-1 JSON describes a 5 PLN expense. Fresh UUIDs isolate each run.
Keep this file as the repair, then change only the version in the outgoing record.

```sh
DLT_DEMO_DIR=$(mktemp -d)
DLT_USER=$(uuidgen)
DLT_EVENT=$(uuidgen)

cat > "$DLT_DEMO_DIR/repaired.json" <<JSON
{
  "eventId": "$DLT_EVENT",
  "eventType": "ExpenseRegistered",
  "schemaVersion": 1,
  "occurredAt": "2026-12-01T10:00:00Z",
  "correlationId": "$(uuidgen)",
  "payload": {
    "expenseId": "$(uuidgen)", "userId": "$DLT_USER",
    "amount": "5.00", "currency": "PLN", "category": "GROCERIES",
    "expenseDate": "2026-12-01"
  }
}
JSON

curl -fsS -X POST http://localhost:8082/api/budgets \
  -H 'Content-Type: application/json' \
  -d "{\"userId\":\"$DLT_USER\",\"category\":\"GROCERIES\",\"currency\":\"PLN\",\"monthlyLimit\":100,\"budgetMonth\":\"2026-12\"}"
```

## 3. Publish version 2 and find its DLT record

The console producer reads one record per line. This converts the example to one
line and changes `"schemaVersion": 1` to `"schemaVersion": 2`.

```sh
{
  sed 's/"schemaVersion": 1/"schemaVersion": 2/' "$DLT_DEMO_DIR/repaired.json" | tr -d '\n'
  printf '\n'
} | dc exec -T kafka /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server kafka:19092 --topic expense.registered.v1

printf 'Find eventId: %s\n' "$DLT_EVENT"
dc exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:19092 --topic expense.registered.v1.DLT \
  --from-beginning --property print.partition=true \
  --property print.offset=true --property print.headers=true
```

Find your event ID and `error:Unsupported event type or version`. Note its printed
**DLT partition and offset**, then press **Ctrl+C**. Earlier records may appear too.
The `source-offset` header is a different coordinate; do not use it to inspect the DLT.

## 4. Inspect, repair and verify

Set the variables directly from step 3's printed DLT coordinates. For output
starting with `Partition:2 Offset:0`, use the assignments below. Replace `2` and
`0` if your selected record has different coordinates; do not use `source-offset`.
The operator takes the source topic name **without `.DLT`**. Before replay, the
budget's `spentAmount` should be zero.

```sh
# Replace these values with the DLT partition and offset printed in step 3.
DLT_PARTITION=1
DLT_OFFSET=0
dlt inspect expense.registered.v1 "$DLT_PARTITION" "$DLT_OFFSET"
curl -fsS "http://localhost:8082/api/budgets?userId=$DLT_USER&month=2026-12"

dlt replay expense.registered.v1 "$DLT_PARTITION" "$DLT_OFFSET" \
  --repair "$DLT_DEMO_DIR/repaired.json"
curl -fsS "http://localhost:8082/api/budgets?userId=$DLT_USER&month=2026-12"
```

Repeat the last GET until `spentAmount` is `5`. No notification is expected below
the 100 PLN limit. This synthetic Kafka event bypasses the Expense API, so it does
not create an Expense database row.

Replay preserves identifiers, key and partition and appends a new source-topic
record. It leaves the DLT entry intact. Replaying the same event again should keep
spending at 5 after processing because Budget deduplicates it. Version 2 cannot
be replayed unchanged: it needs the complete version-1 repair shown above.

## 5. Clean up the temporary file

Run this in the same terminal when finished. The guide does not delete the file
automatically. These commands remove the local demo file and its empty directory;
Kafka records and the demo budget remain.

```sh
rm "$DLT_DEMO_DIR/repaired.json"
rmdir "$DLT_DEMO_DIR"
unset DLT_DEMO_DIR
```

For `budget.exceeded.v1.DLT`, use `budget.exceeded.v1` as the operator's source
argument. See the [Kafka tests](tests/kafka/README.md) for automated DLT checks
and the [operations guide](docs/architecture.md) for recovery procedures.
