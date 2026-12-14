# Kafka tests

This Maven module contains shared recovery support and tests of the complete
expense → budget → notification flow. Use JDK 21.

## Source layout and IDE setup

- `src/main/java/com/example/testing/RecoveryStack.java` provides Kafka and
  PostgreSQL containers, application restarts, record/offset inspection and
  database outage simulation for individual service recovery tests.
- `src/test/java/com/example/testing` contains the stack tests and their helpers.
- Each service's `src/postgres-test/java` contains its publisher or consumer
  recovery tests. These sources and their dependencies are enabled by the Maven
  `postgres-it` profile.

Import this `pom.xml` and the three service POMs into IntelliJ. In the Maven tool
window, enable `postgres-it` under **Profiles**, then reload all Maven projects.
The services resolve `RecoveryStack` through a test-scoped dependency on
`com.example:kafka-stack-tests`, which IntelliJ can link to this module.
Do not mark this module's source directory as a source root of the service modules.

`ComposeRecoveryIT` uses `ComposeProject`, `ServiceJvms`, `Spending` and
`StackRecords`; it does not use `RecoveryStack`. Those stack helpers are in the
same module's standard test source directory.

## Running tests

Run the following commands from the repository root.

Before running a service's recovery tests from the command line, install the
shared support JAR. Repeat this step after modifying `RecoveryStack`; CI installs
it before each service verification job.

```sh
services/expense-service/mvnw -f tests/kafka/pom.xml -DskipTests install
```

Then run `./mvnw verify -Ppostgres-it` from the desired service directory.
Docker is required for the Kafka/PostgreSQL containers. The profile keeps the
shared helper out of production dependencies and production application JARs.
Normal service unit/H2 tests and Docker image builds do not need this dependency.

| Command | Coverage |
| --- | --- |
| `./scripts/kafka-embedded-test.sh` | Packaged services with H2 and embedded Kafka; spending, event contracts and duplicate handling. |
| `./scripts/kafka-smoke-test.sh` | HTTP spending assertions against an already-running stack. |
| `services/expense-service/mvnw -f tests/kafka/pom.xml -Dtest=ComposeRecoveryIT test` | Docker Compose outages, persistence, DLT repair/replay, post-ack retries and host JVM connectivity. |

## Recovery test flow

```mermaid
flowchart TD
    S["Recovery test cases"] --> A["Stop a consumer service"]
    A --> A1["Publish while it is stopped"]
    A1 --> A2["Restart → backlog processed"]

    S --> B["Stop Kafka"]
    B --> B1["Create expense → event stays in outbox"]
    B1 --> B2["Restore stack → pending event delivered"]

    S --> C["Publish invalid event"]
    C --> C1["Move event to dead-letter topic"]
    C1 --> C2["Inspect → repair → replay"]

    S --> D["Kafka accepts event, but DB cannot mark it published"]
    D --> D1["Publisher sends the same event again"]
    D1 --> D2["Consumer deduplicates → one business effect"]

    S --> E["DB commits, but consumer offset is not committed"]
    E --> E1["Restart → Kafka redelivers event"]
    E1 --> E2["Consumer deduplicates → one business effect"]
```

| Case | Tests and assertions |
| --- | --- |
| A: consumer downtime | `ComposeRecoveryIT` stops budget and notification services in turn, then verifies backlog processing after restart. |
| B: Kafka downtime | `ComposeRecoveryIT` verifies that the expense remains saved, the event waits in the outbox, records and offsets survive stack recreation, and delivery resumes. |
| C: invalid events | `ComposeRecoveryIT` inspects, repairs and replays a DLT record. Service `ConsumerRecoveryIT` tests cover malformed/unsupported events and a missing DLT. |
| D: publication marker failure | Service `PublisherRecoveryIT` tests verify identical retries and ordering across restart. `ComposeRecoveryIT` forces retries in both publishers and checks business totals and notification counts. |
| E: offset commit gap | Service `ConsumerRecoveryIT` tests commit business changes without committing the Kafka offset, then restart and verify deduplication. |

The consumer recovery tests also block database connections, verify that offsets
do not advance during the outage, and check that processing resumes after recovery.
Tests poll for observable results with time limits; duplicate assertions wait for
the corresponding consumer offsets before checking that business state is unchanged.
