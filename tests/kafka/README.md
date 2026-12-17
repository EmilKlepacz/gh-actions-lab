# Kafka event flow

Run from the repository root with JDK 21 and Docker.

```sh
./scripts/kafka-test.sh
```

The script packages each service and runs [KafkaSpendingIT](src/test/java/com/example/testing/KafkaSpendingIT.java).
Testcontainers starts a Kafka broker and three Java containers on a private
network. Each service uses its own in-memory H2 database. The test reaches
the services and Kafka through dynamically assigned host ports.

## Follow one expense

1. Create a 100 PLN grocery budget and register a 105 PLN expense over HTTP.
2. Read `expense.registered.v1` and match the expense ID from the HTTP response.
3. Check that the budget shows 105 PLN spent and that `budget.exceeded.v1`
   identifies the same expense, budget and correlation ID.
4. Fetch the user's notifications and check for one budget alert with the correct amounts.

[StackRecords](src/test/java/com/example/testing/StackRecords.java) checks the
record keys and validates the messages against [the schemas](../../contracts/events).
Awaitility waits for records, totals and notifications for up to 30 seconds
each. Set `SMOKE_TIMEOUT_SECONDS` to adjust the timeout.

A separate parameterized test sends malformed JSON to each topic and checks
that its consumer preserves the key and value on the corresponding `.DLT` topic.
For manual repair and replay, see the [DLT guide](../../README_DLT.md).

## Check a running stack

`./scripts/kafka-smoke-test.sh` exercises two budget crossings and notification
read status using HTTP only. It expects services on localhost ports 8081,
8082 and 8083, or the URLs in `EXPENSE_URL`, `BUDGET_URL` and `NOTIFICATION_URL`.
