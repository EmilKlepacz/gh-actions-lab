package com.example.budget;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import com.example.budget.dto.BudgetResponse;
import com.example.budget.dto.BudgetStatus;
import com.example.budget.entity.ExpenseCategory;
import com.example.budget.events.EventProcessor;
import com.example.budget.events.Incoming;
import com.example.budget.events.InvalidEvent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("h2")
@SpringBootTest(properties = {"outbox.enabled=false", "spring.kafka.listener.auto-startup=false"},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BudgetIT {
    @Autowired
    private DataSource dataSource;

    @Autowired private EventProcessor processor;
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
        jdbc.update("INSERT INTO " + schema + ".budget (id, amount_limit) VALUES (?, 0)", user);
        config.target("2").load().migrate();

        assertThat(jdbc.queryForObject("SELECT amount_limit FROM " + schema + ".budget_v1_archive WHERE id = ?",
                String.class, user)).isEqualTo("0.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".budget", Integer.class)).isZero();
        jdbc.update("""
                INSERT INTO %s.budget (id,user_id,category,currency,monthly_limit,spent_amount,budget_month,created_at)
                VALUES (?, ?, 'OTHER', 'PLN', 100, 41.25, DATE '2026-12-01', CURRENT_TIMESTAMP)
                """.formatted(schema), user, user);
        config.target("latest").load().migrate();
        assertThat(jdbc.queryForObject("SELECT spent_amount FROM " + schema + ".budget WHERE id = ?", String.class, user))
                .isEqualTo("41.25");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".outbox_event", Integer.class)).isZero();
    }

    private RestClient.ResponseSpec create() {
        return create("2026-12");
    }

    private RestClient.ResponseSpec create(String month) {
        return api.post().uri("/api/budgets").contentType(MediaType.APPLICATION_JSON).body("""
                {"userId":"%s","category":"GROCERIES","currency":"PLN","monthlyLimit":50.00,"budgetMonth":"%s"}
                """.formatted(user, month)).retrieve();
    }

    private void spend(String amount, String date) {
        spend(user, "GROCERIES", amount, date);
    }

    private void spend(UUID userId, String category, String amount, String date) {
        processor.apply(new Incoming(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), userId, new BigDecimal(amount), "PLN",
                ExpenseCategory.valueOf(category), LocalDate.parse(date)));
    }

    private int crossings(UUID budgetId) {
        return new JdbcTemplate(dataSource).queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE record_key = ?", Integer.class, budgetId.toString());
    }

    private BudgetResponse get(UUID id) {
        return api.get().uri("/api/budgets/{id}", id).retrieve().body(BudgetResponse.class);
    }

    @Test
    void createsListsAndUpdatesLimit() {
        var created = create().toEntity(BudgetResponse.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        var budget = created.getBody();
        assertThat(budget.spentAmount()).isEqualByComparingTo("0");
        assertThat(budget.remainingAmount()).isEqualByComparingTo("50");
        assertThat(budget.budgetMonth().toString()).isEqualTo("2026-12");
        assertThat(api.get().uri("/api/budgets?userId={u}&month=2026-12", user).retrieve().body(BudgetResponse[].class))
                .extracting(BudgetResponse::id).containsExactly(budget.id());
        assertThatThrownBy(() -> create().toBodilessEntity()).isInstanceOf(HttpClientErrorException.Conflict.class);
        var updated = api.patch().uri("/api/budgets/{id}/limit", budget.id()).contentType(MediaType.APPLICATION_JSON)
                .body("{\"monthlyLimit\":75}").retrieve().body(BudgetResponse.class);
        assertThat(updated.monthlyLimit()).isEqualByComparingTo("75");
        assertThat(get(budget.id()).remainingAmount()).isEqualByComparingTo("75");
    }

    @Test
    void ignoresExpensesForAnotherUserOrCategory() {
        UUID id = create().body(BudgetResponse.class).id();
        spend(UUID.randomUUID(), "GROCERIES", "99", "2026-12-01");
        spend(user, "HEALTH", "99", "2026-12-01");

        assertThat(get(id).spentAmount()).isEqualByComparingTo("0");
        assertThat(crossings(id)).isZero();
    }

    @Test
    void missingBudgetReturnsNotFoundForReadAndLimitUpdate() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> get(id)).isInstanceOf(HttpClientErrorException.NotFound.class);
        assertThatThrownBy(() -> api.patch().uri("/api/budgets/{id}/limit", id).contentType(MediaType.APPLICATION_JSON)
                .body("{\"monthlyLimit\":75}").retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.NotFound.class);
    }

    @Test
    void matchesHistoricalBudgetMonthsAfterRoundTrip() {
        for (String month : new String[]{"0001-01", "1582-10", "1900-01"}) {
            UUID id = create(month).body(BudgetResponse.class).id();
            spend("2.50", month + "-10");
            var stored = get(id);
            assertThat(stored.budgetMonth().toString()).isEqualTo(month);
            assertThat(stored.spentAmount()).isEqualByComparingTo("2.50");
        }
    }

    @Test
    void updatesOnlyTheMatchingPeriodAndSendsOneNotificationAfterCommit() {
        UUID id = create().body(BudgetResponse.class).id();

        spend("99", "2027-01-01");
        assertThat(get(id).spentAmount()).isEqualByComparingTo("0");
        spend("49", "2026-12-31");
        assertThat(get(id).status()).isEqualTo(BudgetStatus.WITHIN_LIMIT);
        spend("1", "2026-12-01");
        assertThat(get(id).status()).isEqualTo(BudgetStatus.LIMIT_REACHED);
        assertThat(crossings(id)).isZero();
        spend("2.50", "2026-12-31");
        spend("1", "2026-12-02");
        assertThat(get(id).status()).isEqualTo(BudgetStatus.EXCEEDED);
        assertThat(get(id).remainingAmount()).isEqualByComparingTo("-3.50");
        assertThat(crossings(id)).isOne();
    }

    @Test
    void concurrentSpendingKeepsEveryExpenseAndSendsOneNotification() throws Exception {
        UUID id = create().body(BudgetResponse.class).id();
        int workers = 8;
        var start = new CyclicBarrier(workers);
        try (var pool = Executors.newFixedThreadPool(workers)) {
            var results = new ArrayList<Future<Void>>();
            for (int i = 0; i < workers; i++) {
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    spend("10.00", "2026-12-01");
                    return null;
                }));
            }
            for (var result : results) {
                result.get(20, TimeUnit.SECONDS);
            }
        }
        assertThat(get(id).spentAmount()).isEqualByComparingTo("80");
        assertThat(crossings(id)).isOne();
    }

    @Test
    void rejectsInvalidBudgetPeriodAndMonetaryInputs() {
        String body = """
                {"userId":"%s","category":"OTHER","currency":"PLN","monthlyLimit":20,"budgetMonth":"2026-12"}
                """.formatted(user);
        for (String invalid : new String[]{body.replace("2026-12", "+999999999-12"),
                body.replace("\"2026-12\"", "[2026,12]"), body.replace("20,", "123456789e2147483647,")}) {
            assertThatThrownBy(() -> api.post().uri("/api/budgets").contentType(MediaType.APPLICATION_JSON)
                    .body(invalid).retrieve().toBodilessEntity()).isInstanceOf(HttpClientErrorException.BadRequest.class);
        }
        assertThatThrownBy(() -> api.get().uri("/api/budgets?userId={u}&month={m}", user, "+999999999-12")
                .retrieve().toBodilessEntity()).isInstanceOf(HttpClientErrorException.BadRequest.class);
        UUID id = create().body(BudgetResponse.class).id();
        assertThatThrownBy(() -> api.patch().uri("/api/budgets/{id}/limit", id).contentType(MediaType.APPLICATION_JSON)
                .body("{\"monthlyLimit\":123456789e2147483647}").retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.BadRequest.class);
        assertThat(get(id).spentAmount()).isEqualByComparingTo("0");
        assertThat(crossings(id)).isZero();
    }

    @Test
    void rejectsAnUnrepresentableTotalAndKeepsThePreviousBalance() {
        UUID id = create().body(BudgetResponse.class).id();
        spend("99999999999999999.99", "2026-12-01");
        assertThatThrownBy(() -> spend("0.01", "2026-12-01")).isInstanceOf(InvalidEvent.class);
        assertThat(get(id).spentAmount()).isEqualByComparingTo("99999999999999999.99");
        assertThat(crossings(id)).isOne();
    }

    @Test
    void crossingFailureRollsBackAndCanBeRetried() {
        UUID id = create().body(BudgetResponse.class).id();
        var event = new Incoming(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                user, new BigDecimal("51"), "PLN", ExpenseCategory.GROCERIES,
                LocalDate.parse("2026-12-01"));
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("ALTER TABLE outbox_event ADD CONSTRAINT reject_crossing CHECK (record_key <> '" + id + "')");
        try {
            assertThatThrownBy(() -> processor.apply(event)).isInstanceOf(DataAccessException.class);
            assertThat(get(id).spentAmount()).isEqualByComparingTo("0");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM event_inbox WHERE event_id = ?", Integer.class, event.eventId())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM source_expense WHERE expense_id = ?", Integer.class, event.expenseId())).isZero();
        } finally {
            jdbc.execute("ALTER TABLE outbox_event DROP CONSTRAINT reject_crossing");
        }
        processor.apply(event);
        processor.apply(event);
        assertThat(get(id).spentAmount()).isEqualByComparingTo("51");
        assertThat(crossings(id)).isOne();
    }
    @Test
    void internalPostIsRetired() {
        assertThatThrownBy(() -> api.post().uri("/internal/budgets/expenses").body("{}").retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.NotFound.class);
    }
}
