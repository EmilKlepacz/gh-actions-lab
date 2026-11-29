# gh-actions-lab

A minimal Java 21 / Spring Boot 4.1 application using Maven, PostgreSQL 17 or embedded H2,
Flyway, JUnit 5, and Mockito. `GET /` returns `Hello, world!` as plain text,
read from a greeting seeded by the initial Flyway migration.

## Run locally

Install JDK 21 (set `JAVA_HOME` if needed). The Maven
wrapper downloads Maven on its first run; no Maven installation is required.

### H2 (no database installation required)

Activate the `h2` Spring profile:

```sh
./mvnw spring-boot:run -Dspring-boot.run.profiles=h2
```

H2 runs in memory inside the application. Data is lost when the application
stops; Flyway recreates the schema and seeded greeting on the next start.
This profile uses its own URL and credentials, ignoring the PostgreSQL
`DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` variables. Standard Spring Boot
`SPRING_DATASOURCE_*` variables can still override the H2 settings.

### PostgreSQL (default)

Install Docker with Compose, then run without an active Spring profile:

```sh
docker compose up -d --wait
./mvnw spring-boot:run
```

### Check the application

For either database, in another terminal:

```sh
curl http://localhost:8080/
# Hello, world!
```

Flyway applies `src/main/resources/db/migration` automatically at startup.
For PostgreSQL, the local database is `gh_actions_lab` on port 5432, with username and password
`gh_actions_lab`. These are development credentials. Override `DB_URL`,
`DB_USERNAME`, and `DB_PASSWORD` for another PostgreSQL database; `DB_URL` is a
JDBC URL, for example `jdbc:postgresql://localhost:5432/gh_actions_lab`.
Spring Boot also accepts its standard `SPRING_DATASOURCE_*` environment variables.

Stop Docker-managed PostgreSQL with `docker compose down`. Data persists in a named volume;
`docker compose down -v` deletes the local database and its data.

## Test and package

```sh
./mvnw test                     # unit tests + H2 HTTP/Flyway test; no external database required
./mvnw verify -Ppostgres-it      # also starts the app and tests HTTP + Flyway against PostgreSQL
./mvnw package                  # produces target/gh-actions-lab-0.0.1-SNAPSHOT.jar
java -jar target/gh-actions-lab-0.0.1-SNAPSHOT.jar
# Or use embedded H2:
java -jar target/gh-actions-lab-0.0.1-SNAPSHOT.jar --spring.profiles.active=h2
```

Start PostgreSQL before the integration test and use a dedicated test database
when overriding the connection settings. Leave the `h2` Spring profile inactive
for the PostgreSQL integration build. The integration test runs migrations
and expects the initial seeded greeting. GitHub Actions runs the complete
`verify -Ppostgres-it` build against a PostgreSQL service on each PR and push to main.
