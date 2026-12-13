package com.example.expense;

import java.util.UUID;
import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import com.example.expense.dto.ExpenseResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("h2")
@SpringBootTest(properties = {"outbox.enabled=false", "spring.kafka.listener.auto-startup=false"},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExpenseIT {
    @Autowired
    private DataSource dataSource;

    private RestClient api;
    private final UUID user = UUID.randomUUID();

    @BeforeEach
    void connect(@Value("${local.server.port}") int port) {
        api = RestClient.create("http://localhost:" + port);
    }

    @Test
    void preservesPopulatedV1AndV2TablesWhenUpgrading() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        var jdbc = new JdbcTemplate(dataSource);
        var config = Flyway.configure().dataSource(dataSource).schemas(schema);
        config.target("1").load().migrate();
        jdbc.update("INSERT INTO " + schema + ".expense (id, amount, currency) VALUES (?, 42.50, 'EUR')", user);
        config.target("2").load().migrate();

        assertThat(jdbc.queryForObject("SELECT currency FROM " + schema + ".expense_v1_archive WHERE id = ?",
                String.class, user)).isEqualTo("EUR");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".expense", Integer.class)).isZero();
        jdbc.update("""
                INSERT INTO %s.expense (id,user_id,amount,currency,category,expense_date,created_at)
                VALUES (?, ?, 41.25, 'PLN', 'OTHER', DATE '2026-12-01', CURRENT_TIMESTAMP)
                """.formatted(schema), user, user);
        config.target("latest").load().migrate();
        assertThat(jdbc.queryForObject("SELECT amount FROM " + schema + ".expense WHERE id = ?", String.class, user))
                .isEqualTo("41.25");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".outbox_event", Integer.class)).isZero();
    }

    private RestClient.ResponseSpec register(String amount, String currency) {
        return api.post().uri("/api/expenses").contentType(MediaType.APPLICATION_JSON).body("""
                {"userId":"%s","amount":%s,"currency":"%s","category":"GROCERIES","expenseDate":"2026-12-01"}
                """.formatted(user, amount, currency)).retrieve();
    }

    @Test
    void registersExpenseWithPendingEvent() {
        var created = register("23.45", "PLN").toEntity(ExpenseResponse.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        var expense = created.getBody();
        assertThat(expense.userId()).isEqualTo(user);
        assertThat(expense.amount()).isEqualByComparingTo("23.45");
        assertThat(expense.createdAt()).isNotNull();
        assertThat(new JdbcTemplate(dataSource).queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE published_at IS NULL AND payload LIKE ?",
                Integer.class, "%" + expense.id() + "%")).isOne();
        assertThat(api.get().uri("/api/expenses/{id}", expense.id()).retrieve().body(ExpenseResponse.class))
                .isEqualTo(expense);
        assertThat(api.get().uri("/api/expenses?userId={u}", user).retrieve().body(ExpenseResponse[].class))
                .containsExactly(expense);
        assertThat(api.get().uri("/api/expenses?userId={u}", UUID.randomUUID()).retrieve().body(ExpenseResponse[].class))
                .isEmpty();
    }

    @Test
    void preservesCalendarDatesAndUnicodeDescriptions() {
        String description = "Weekly groceries 🛒";
        for (String date : new String[]{"0001-01-01", "1582-10-10", "1900-01-01"}) {
            var created = api.post().uri("/api/expenses").contentType(MediaType.APPLICATION_JSON).body("""
                    {"userId":"%s","amount":2,"currency":"PLN","category":"OTHER","expenseDate":"%s","description":"%s"}
                    """.formatted(user, date, description)).retrieve().body(ExpenseResponse.class);
            var stored = api.get().uri("/api/expenses/{id}", created.id()).retrieve().body(ExpenseResponse.class);
            assertThat(stored.expenseDate().toString()).isEqualTo(date);
            assertThat(stored.description()).isEqualTo(description);
        }
    }

    @Test
    void rejectsInvalidAmountsAndUnsupportedCurrency() {
        for (String amount : new String[]{"0", "-1", "1.001", "123456789e2147483647"}) {
            assertThatThrownBy(() -> register(amount, "PLN").toBodilessEntity())
                    .isInstanceOf(HttpClientErrorException.BadRequest.class);
        }
        assertThatThrownBy(() -> register("2", "EUR").toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.BadRequest.class);
    }

    @Test
    void rejectsMalformedCategoriesDatesAndDescriptionsBeforeSaving() {
        for (String fields : new String[]{
                "\"category\":0, \"expenseDate\":\"2026-12-01\"",
                "\"category\":\"1\", \"expenseDate\":\"2026-12-01\"",
                "\"category\":\"OTHER\", \"expenseDate\":20261201",
                "\"category\":\"OTHER\", \"expenseDate\":\"+999999999-12-31\"",
                "\"category\":\"OTHER\", \"expenseDate\":\"2026-02-29\"",
                "\"category\":\"OTHER\", \"expenseDate\":\"2026-12-01\", \"description\":\"%s\"".formatted("x".repeat(256))
        }) {
            String body = """
                    {"userId":"%s","amount":2,"currency":"PLN",%s}
                    """.formatted(user, fields);
            assertThatThrownBy(() -> api.post().uri("/api/expenses").contentType(MediaType.APPLICATION_JSON)
                    .body(body).retrieve().toBodilessEntity()).as(fields).isInstanceOf(HttpClientErrorException.BadRequest.class);
        }
        assertThat(api.get().uri("/api/expenses?userId={u}", user).retrieve().body(ExpenseResponse[].class)).isEmpty();
    }

    @Test
    void outboxFailureRollsBackRegistration() {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("ALTER TABLE outbox_event ADD CONSTRAINT reject_user CHECK (record_key NOT LIKE '" + user + "%')");
        try {
            assertThatThrownBy(() -> register("2", "PLN").toBodilessEntity())
                    .isInstanceOf(HttpServerErrorException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expense WHERE user_id = ?", Integer.class, user)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event WHERE record_key LIKE ?",
                    Integer.class, user + "%")).isZero();
        } finally {
            jdbc.execute("ALTER TABLE outbox_event DROP CONSTRAINT reject_user");
        }
    }

    @Test
    void missingExpenseReturnsNotFound() {
        assertThatThrownBy(() -> api.get().uri("/api/expenses/{id}", UUID.randomUUID()).retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.NotFound.class);
    }
}
