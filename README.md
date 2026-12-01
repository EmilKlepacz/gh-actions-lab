# gh-actions-lab

Three independent Java 21 / Spring Boot 4.1.3 applications each have their own
Maven wrapper, Docker build, datasource and Flyway migration history.

| Service | Host port | Database |
| --- | --- | --- |
| expense-service | 8081 | expense_db |
| budget-service | 8082 | budget_db |
| notification-service | 8083 | notification_db |

## Run the PostgreSQL stack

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

Edit `.env` with the credentials described above, then start the stack.

```sh
docker compose up --build -d
docker compose ps
```

### Register spending and read a notification

Run these commands in the same shell with `curl` and `jq` installed. A fresh
user UUID gives each run its own budget. Amounts are in PLN, with up to 17 integer
digits and two decimal places. Send dates as `YYYY-MM-DD` and budget months as
`YYYY-MM`, with years from 0001 through 9999.

```sh
user_id=$(uuidgen)
budget_id=$(curl -fsS http://localhost:8082/api/budgets --json "{
  \"userId\": \"$user_id\", \"category\": \"GROCERIES\", \"currency\": \"PLN\",
  \"monthlyLimit\": 100.00, \"budgetMonth\": \"2026-12\"}" | jq -er .id)

expense() {
  curl -fsS http://localhost:8081/api/expenses --json "{
    \"userId\": \"$user_id\", \"category\": \"GROCERIES\", \"currency\": \"PLN\",
    \"amount\": $1, \"description\": \"Market\", \"expenseDate\": \"2026-12-01\"}"
}
expense_id=$(expense 80.00 | jq -er .id)
expense 20.00
expense 5.00
expense 2.50

curl -fsS "http://localhost:8081/api/expenses/$expense_id"
curl -fsS "http://localhost:8081/api/expenses?userId=$user_id"
curl -fsS "http://localhost:8082/api/budgets/$budget_id"
curl -fsS "http://localhost:8082/api/budgets?userId=$user_id&month=2026-12"
notification_id=$(curl -fsS "http://localhost:8083/api/notifications?userId=$user_id&unread=true" | jq -er '.[0].id')
curl -fsS -X PATCH "http://localhost:8083/api/notifications/$notification_id/read"
curl -fsS "http://localhost:8083/api/notifications?userId=$user_id&unread=true"
curl -fsS "http://localhost:8083/api/notifications?userId=$user_id"
curl -fsS -X PATCH "http://localhost:8082/api/budgets/$budget_id/limit" --json '{"monthlyLimit":120.00}'
```

The first two expenses reach the limit exactly. The third generates one notification.
After the fourth, spending is 107.50 PLN and the remaining amount is -7.50 PLN.
Marking the notification as read makes the unread list empty. Raising the limit
to 120.00 PLN brings the budget back within its limit.

Expense commits each registration before posting it to Budget. Budget matches
the user, category, currency and expense month. With no match it returns success.
When spending crosses the monthly limit, Budget commits the total before posting
to Notification. A limit change recalculates the budget status without sending
a spending notification.

Each synchronous HTTP call has a two-second connect timeout. Expense waits up to
12 seconds for Budget, and Budget waits up to five seconds for Notification.
The clients report downstream failures as HTTP 502. These local transactions
cannot provide atomic consistency across services. For example, an expense may
already exist after a 502, or the budget may already reflect it while the
notification is missing. If a new expense would overflow the budget’s
`NUMERIC(19,2)` total, Budget returns 409 and keeps its previous total. Expense
reports this downstream failure as 502 after saving the expense. Failed calls
are logged with the expense or user ID. Check the expense history, budget and notifications
before reconciling a failure. Replaying a POST can duplicate the business
operation. The clients do not retry failed operations.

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

To rebuild just Expense while the other services and PostgreSQL continue running, use the following commands.

```sh
docker compose up -d --build --no-deps expense-service
docker compose logs expense-service
```

If the image and configuration are unchanged, Compose may keep the existing
container. Add `--force-recreate` to the rebuild command to restart it anyway.

Follow the logs from all four containers with `docker compose logs -f`. Press
Ctrl-C to leave the log stream. To stop the stack and keep the database volume,
run `docker compose down`. Adding `--volumes` permanently deletes the
`service_databases` volume, including all three databases and their migration
histories.

## Run a service with H2

Install JDK 21 and set `JAVA_HOME` if needed. Each wrapper downloads Maven
3.9.11 on first use. The `h2` profile is the default when no active Spring
profile is specified. Each JVM creates its own service-named, in-memory H2
database in PostgreSQL compatibility mode. It needs no PostgreSQL instance or
local credentials. Its data lasts for the lifetime of the JVM.

Stop any Compose application that occupies the host port you want to use, for
example with `docker compose stop expense-service`. From the repository root,
run any of these commands in a separate terminal.

```sh
(cd services/expense-service && ./mvnw spring-boot:run -Dspring-boot.run.profiles=h2 -Dspring-boot.run.arguments=--server.port=8081)
(cd services/budget-service && ./mvnw spring-boot:run -Dspring-boot.run.profiles=h2 -Dspring-boot.run.arguments=--server.port=8082)
(cd services/notification-service && ./mvnw spring-boot:run -Dspring-boot.run.profiles=h2 -Dspring-boot.run.arguments=--server.port=8083)
```

Run all three commands to exercise the spending scenario above. `BUDGET_SERVICE_URL`
and `NOTIFICATION_SERVICE_URL` override the local defaults on ports 8082 and 8083. To verify, package and run a single
service with the default profile on port 8080, run the following commands.

```sh
cd services/expense-service
./mvnw verify
java -jar target/app.jar
```

For a host JVM using `postgres`, set `SPRING_PROFILES_ACTIVE=postgres` and
export the service's `DB_USERNAME` and `DB_PASSWORD`. The default JDBC URL
connects to its database on localhost. Set `DB_URL` to override it.

## Run the tests

From any service directory, for example `services/expense-service`, use JDK 21
and that service's Maven wrapper.

| Command | Tests |
| --- | --- |
| `./mvnw test` | Business and HTTP client unit tests, with local stub servers for outgoing HTTP |
| `./mvnw verify` | Unit tests and H2 integration tests |
| `./mvnw verify -Ppostgres-it` | Unit tests and integration tests on both H2 and PostgreSQL |

The PostgreSQL profile requires a running Docker-compatible daemon. Testcontainers
starts a temporary PostgreSQL database for the service. The tests run independently
of Compose and local database credentials. On both engines the integration tests exercise the business endpoints on a random
port, mock outgoing service clients and verify upgrades from populated V1 tables.

Surefire runs the unit tests with JUnit Jupiter 5. Failsafe uses Spring
Boot 4.1.3's managed JUnit Jupiter 6 for the Spring Framework 7 test extension.

Each service has a GitHub Actions workflow that runs the PostgreSQL-inclusive
command on pushes to any branch that change the service or its workflow file.
Each workflow also supports manual runs from the Actions tab.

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
