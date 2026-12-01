# gh-actions-lab

Three independent Java 21 / Spring Boot 4.1.3 applications each have their own
Maven wrapper, Docker build, datasource and Flyway migration history.

| Service | Host port | Database | `GET /api/hello` response |
| --- | --- | --- | --- |
| expense-service | 8081 | expense_db | Hello from Expense Service |
| budget-service | 8082 | budget_db | Hello from Budget Service |
| notification-service | 8083 | notification_db | Hello from Notification Service |

## Run the PostgreSQL stack

Docker Compose starts one PostgreSQL instance and waits for its TCP health check
before starting the three applications. Each application uses the `postgres`
Spring profile and connects to its database at `postgres:5432` on the Compose
network. Each database has a dedicated login and owner. The other application
logins do not have permission to connect.

From the repository root, copy the local settings if you don't already have an
`.env` file. Before the first startup, set a password for the `postgres`
administrator and a distinct username and password for each application. Use
three different application usernames, separate from the administrator. Git
ignores `.env`.

```sh
cp -n .env.example .env
# Edit .env before starting the stack.
docker compose up --build -d
docker compose ps
```

Once the applications have started, check the endpoints.

```sh
curl http://localhost:8081/api/hello
curl http://localhost:8082/api/hello
curl http://localhost:8083/api/hello
```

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

Use the same endpoint checks as above. To verify, package and run a single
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
| `./mvnw test` | Controller unit test, with no Spring context or database |
| `./mvnw verify` | Unit test and H2 integration tests |
| `./mvnw verify -Ppostgres-it` | Unit test and integration tests on both H2 and PostgreSQL |

The PostgreSQL profile requires a running Docker-compatible daemon. Testcontainers
starts a temporary PostgreSQL database for the service. The tests run independently
of Compose and local database credentials. On both engines the integration tests
call `GET /api/hello` on a random port and check the Flyway history and service table.

Surefire runs the controller unit tests with JUnit Jupiter 5. Failsafe uses Spring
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
Add future schema changes as new versioned migrations and keep applied files
intact so Flyway can validate their checksums. A failed migration prevents
application startup. Hibernate uses `ddl-auto: validate` and leaves schema changes to Flyway.
