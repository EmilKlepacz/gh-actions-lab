# gh-actions-lab

Three independent Java 21 / Spring Boot 4.1.3 applications each have their own
Maven wrapper, Docker build, datasource and Flyway migration history.

See [README_DLT: testing dead-letter delivery and using the recovery operator](README_DLT.md)
for a walkthrough of invalid events, inspection, repair and replay.

| Service | Host port | Database |
| --- | --- | --- |
| expense-service | 8081 | expense_db |
| budget-service | 8082 | budget_db |
| notification-service | 8083 | notification_db |

See the [architecture history and diagrams](docs/architecture.md) to see architecture.

Docker Compose starts one PostgreSQL instance and waits for its TCP health check
before starting the three applications. Each application uses the `postgres`
Spring profile and connects to its database at `postgres:5432` on the Compose
network. The published ports are bound to loopback. Each database has a dedicated login and owner. The other application
logins do not have permission to connect.

From the repository root, copy the local settings if you don't already have an
`.env` file. Before the first startup, set a password for the `postgres`
administrator and a distinct username and password for each application. Use
three different application usernames, separate from the administrator. Git
ignores `.env`.

```sh
cp -n .env.example .env
```

After configuring the credentials, run the startup and smoke scripts from the repository root.
They require Docker Compose v2, Bash, curl and JDK 21. The startup script provisions
the four Kafka topics and waits for all three HTTP services.

```sh
./scripts/run-kafka-local.sh
./scripts/kafka-smoke-test.sh
```

The smoke scenario creates a fresh user, reaches a 100 PLN limit exactly, then
crosses it. Spending reaches 107.50 PLN and one unread notification appears.
After marking it read and raising the limit to 120 PLN, another 20 PLN expense
creates a second crossing. Each asynchronous assertion polls for up to
`SMOKE_TIMEOUT_SECONDS` (default 30 seconds in the test).
For manual execution, run the requests individually and observe the wait steps.
[Spending scenario](requests/spending-scenario.http)

Expense returns 201 once its local expense and outgoing event commit together.
Budget totals and notifications are eventually consistent. Two separate expense
POSTs create two expenses. Budget matches user, category, PLN currency and expense
month at consumption time. A budget created or edited during a backlog can therefore
affect the result. A missing match is durably ignored. An expense that would
overflow the total is quarantined for reconciliation.

Amounts support 17 integer digits and two decimal places. Dates use `YYYY-MM-DD`
and budget months use `YYYY-MM`, with years from 0001 through 9999.
See the [Kafka operations guide](docs/architecture.md) for deployment limits,
recovery, retention and coordinated cutover.

### Watch Kafka events live

With the stack running, open a terminal in the repository root and start the console consumer.

```sh
docker compose -f compose.yml -f compose.kafka.yml exec kafka \
  /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:19092 \
  --include 'expense\.registered\.v1|budget\.exceeded\.v1' \
  --property print.partition=true \
  --property print.offset=true \
  --property print.key=true
```

Leave it running while you submit the [spending scenario requests](requests/spending-scenario.http).
Each expense produces an `ExpenseRegistered` record. The expense that crosses the budget
limit also triggers a `BudgetExceeded` record with the same `correlationId`.

The command streams new records. Add `--from-beginning` to include retained records
from earlier runs. Press Ctrl+C to stop the consumer.

**Explore a database with Docker**

From the repository root, open the expense database in the running container.

```sh
docker compose exec postgres psql -U postgres -d expense_db
```

In `psql`, type `\dt` to list tables, `SELECT * FROM expense LIMIT 10;` to see rows, and `\q` to exit.
For another service, replace `expense_db` with `budget_db` or `notification_db`.

To connect from the host, use a PostgreSQL client on `127.0.0.1:5432`. For
example, with the example Expense username, enter the password you configured
for `EXPENSE_DB_PASSWORD` when prompted.

```sh
psql -h 127.0.0.1 -p 5432 -U expense_app -d expense_db -W
```

In `psql`, use `\dt` to list tables and use the following query to inspect the
history for the connected database.

```sql
SELECT * FROM flyway_schema_history ORDER BY installed_rank;
```

## Run services in IntelliJ or from the shell

Start PostgreSQL, Kafka and the topics, then stop any Compose JVMs occupying the
service ports. Start one JVM per service. Use its main class in IntelliJ or run
`./mvnw spring-boot:run` in its service directory.

```sh
./scripts/run-kafka-local.sh --infra-only
docker compose -f compose.yml -f compose.kafka.yml stop expense-service budget-service notification-service
```

Set `SPRING_PROFILES_ACTIVE=postgres`, `SPRING_KAFKA_BOOTSTRAP_SERVERS=localhost:9092`
and the service's host `SERVER_PORT` from the table above. Set `DB_USERNAME` and
`DB_PASSWORD` in each run configuration from its entries in `.env`. The default
`DB_URL` is `jdbc:postgresql://localhost:5432/<service database>`. Compose containers
use `kafka:19092` and `postgres:5432`. Run the same smoke script against either setup.

The default H2 profile uses a separate in-memory database for each JVM. Use
PostgreSQL for restart and replay tests so the inbox and business data survive
alongside Kafka offsets. Stop host JVMs first when switching back to Compose.
To stop Compose and preserve both named volumes, run
`docker compose -f compose.yml -f compose.kafka.yml down`.

## Restart with empty PostgreSQL and Kafka data

**This permanently deletes this Compose project's database data and Kafka history.**
Stop services running in IntelliJ or another host terminal, and stop console
consumers with Ctrl+C. From the repository root, run:

```sh
docker compose -f compose.yml -f compose.kafka.yml down \
  --volumes --remove-orphans

./scripts/run-kafka-local.sh
```

`down` stops and removes the stack's containers and networks. `--volumes` removes
the `service_databases` and `kafka_data` volumes: all expenses, budgets,
notifications, outbox/inbox records, Kafka events and consumer offsets are deleted.
`--remove-orphans` also removes containers from the same Compose project whose
services are no longer defined in these Compose files. The `.env` file is retained.

The startup script recreates PostgreSQL and Kafka storage, provisions empty topics
and starts the applications, which apply Flyway migrations to the fresh databases.
Run the spending or [DLT walkthrough](README_DLT.md) again with fresh demo data.
Use the newly printed DLT partition and offset rather than coordinates from an
earlier run. For a restart that preserves data, omit `--volumes`.

## Run the tests

From any service directory, for example `services/expense-service`, use JDK 21
and that service's Maven wrapper.

| Command | Tests |
| --- | --- |
| `./mvnw test` | Service unit tests |
| `./mvnw verify` | Unit and broker-independent H2 integration tests |
| `./mvnw verify -Ppostgres-it` | Also runs PostgreSQL migrations/business tests and real Kafka/PostgreSQL recovery tests |

Docker-backed tests create isolated containers. When Docker Desktop uses a
per-user socket, export `DOCKER_HOST="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"`
in the test shell. The `tests/kafka` Maven module uses the standard Java layout:
shared recovery support lives under `src/main/java`, and stack tests and their
helpers live under `src/test/java`. Import `tests/kafka/pom.xml` alongside the three
service POMs in your IDE. Enable the Maven `postgres-it` profile and reload Maven
projects to resolve the service recovery tests and their shared support dependency.
Only the Kafka module owns the `RecoveryStack` source folder; services use its JAR
as a test dependency rather than registering the same folder in several modules.

Before running a service's `postgres-it` tests from the command line, install the
shared support from the repository root (repeat after changing `RecoveryStack`):

```sh
services/expense-service/mvnw -f tests/kafka/pom.xml -DskipTests install
```

The service CI workflows perform this step automatically. See the
[Kafka test documentation and recovery flowchart](tests/kafka/README.md) for the
source layout, IDE setup and scenario coverage.

Service recovery tests and full-stack event tests use `KafkaTestUtils` from
`spring-kafka-test` to produce test events and read records for assertions.
JUnit Jupiter 5 runs the unit suite and Boot's Jupiter 6 runs Spring integration tests.

From the repository root, run the Kafka spending and recovery tests with JDK 21.

| Command | Infrastructure and coverage |
| --- | --- |
| `./scripts/kafka-embedded-test.sh` | Builds the three service JARs, starts them on ephemeral ports with H2 and Spring Kafka Test’s embedded KRaft broker, and exercises spending and event delivery. |
| `./scripts/kafka-smoke-test.sh` | Runs the same HTTP spending assertions against an already-running stack. Override service addresses with `EXPENSE_URL`, `BUDGET_URL` and `NOTIFICATION_URL`. |
| `services/expense-service/mvnw -f tests/kafka/pom.xml -Dtest=ComposeRecoveryIT test` | Tests consumer and broker outages, volume and offset persistence, post-ack retries, DLT repair/replay, and host JVM access to Kafka and PostgreSQL. |

The Compose recovery test needs Docker Compose v2, Bash, curl and free loopback ports
5432, 9092, 8081, 8082 and 8083. The test builds the Java DLT operator and creates a unique Compose project with temporary
database passwords and removes that project’s containers and volumes on exit.
[DLT operator setup](docs/architecture.md)

## Provisioning, migrations and persistence

On the first startup with an empty data directory, the PostgreSQL image runs
`infrastructure/postgres/init.sql` to create the logins, databases and access
grants. The Compose volume `service_databases` stores the cluster and survives
container replacement and `docker compose down`. This volume is separate from
the earlier single-application volume.

PostgreSQL skips the initialization script for an existing data directory.
Changing `.env` alone cannot rotate stored passwords or provision missing
databases. For an existing cluster, back up its data and apply the necessary
role or database changes as its administrator, then update the matching
application settings and recreate the affected containers.

On application startup, Flyway reads
`services/<service>/src/main/resources/db/migration/` and records successful
versions in that database's `flyway_schema_history`. Each service uses the same
SQL files for PostgreSQL and H2. V1 creates the service's placeholder table.
V2 preserves that table and its data as `expense_v1_archive`, `budget_v1_archive`
or `notification_v1_archive` and creates the business table under the original
name. Archived rows have no user identifier and require manual reconciliation
before they can be associated with an account.
Add future schema changes as new versioned migrations and keep applied files
intact so Flyway can validate their checksums. A failed migration prevents
application startup. Hibernate uses `ddl-auto: validate` and leaves schema changes to Flyway.
