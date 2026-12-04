package com.example.budget;

import java.math.BigDecimal;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import com.example.budget.client.NotificationClient;
import com.example.budget.dto.BudgetResponse;
import com.example.budget.dto.BudgetStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ActiveProfiles("h2")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BudgetIT {
    @Autowired
    private DataSource dataSource;

    private RestClient api;
    private final UUID user = UUID.randomUUID();

    @BeforeEach
    void connect(@Value("${local.server.port}") int port) {
        api = RestClient.create("http://localhost:" + port);
    }

    @Test
    void preservesPopulatedV1TableWhenUpgrading() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        var jdbc = new JdbcTemplate(dataSource);
        var config = Flyway.configure().dataSource(dataSource).schemas(schema);
        config.target("1").load().migrate();
        jdbc.update("INSERT INTO " + schema + ".budget (id, amount_limit) VALUES (?, 0)", user);
        config.target("latest").load().migrate();

        assertThat(jdbc.queryForObject("SELECT amount_limit FROM " + schema + ".budget_v1_archive WHERE id = ?",
                String.class, user)).isEqualTo("0.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".budget", Integer.class)).isZero();
    }

    @MockitoBean
    private NotificationClient notifications;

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
        var response = api.post().uri("/internal/budgets/expenses").contentType(MediaType.APPLICATION_JSON).body("""
                {"id":"%s","userId":"%s","amount":%s,"currency":"PLN","category":"%s","expenseDate":"%s"}
                """.formatted(UUID.randomUUID(), userId, amount, category, date)).retrieve().toBodilessEntity();
        assertThat(response.getStatusCode().value()).isEqualTo(204);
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
        verifyNoInteractions(notifications);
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
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(new JdbcTemplate(dataSource).queryForObject("SELECT spent_amount FROM budget WHERE id = ?",
                    BigDecimal.class, id)).isEqualByComparingTo("52.50");
            return null;
        }).when(notifications).send(any());

        spend("99", "2027-01-01");
        assertThat(get(id).spentAmount()).isEqualByComparingTo("0");
        spend("49", "2026-12-31");
        assertThat(get(id).status()).isEqualTo(BudgetStatus.WITHIN_LIMIT);
        spend("1", "2026-12-01");
        assertThat(get(id).status()).isEqualTo(BudgetStatus.LIMIT_REACHED);
        verifyNoInteractions(notifications);
        spend("2.50", "2026-12-31");
        spend("1", "2026-12-02");
        assertThat(get(id).status()).isEqualTo(BudgetStatus.EXCEEDED);
        assertThat(get(id).remainingAmount()).isEqualByComparingTo("-3.50");
        verify(notifications).send(argThat(n -> n.userId().equals(user) && n.type().equals("BUDGET_EXCEEDED")));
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
        verify(notifications).send(any());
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
        assertThatThrownBy(() -> spend("123456789e2147483647", "2026-12-01"))
                .isInstanceOf(HttpClientErrorException.BadRequest.class);
        assertThat(get(id).spentAmount()).isEqualByComparingTo("0");
        verifyNoInteractions(notifications);
    }

    @Test
    void rejectsAnUnrepresentableTotalAndKeepsThePreviousBalance() {
        UUID id = create().body(BudgetResponse.class).id();
        spend("99999999999999999.99", "2026-12-01");
        assertThatThrownBy(() -> spend("0.01", "2026-12-01")).isInstanceOf(HttpClientErrorException.Conflict.class);
        assertThat(get(id).spentAmount()).isEqualByComparingTo("99999999999999999.99");
        verify(notifications).send(any());
    }

    @Test
    void failureToNotifyLeavesCommittedSpendingVisible() {
        UUID id = create().body(BudgetResponse.class).id();
        doThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY)).when(notifications).send(any());
        assertThatThrownBy(() -> spend("51", "2026-12-01")).isInstanceOf(HttpServerErrorException.BadGateway.class);
        assertThat(get(id).spentAmount()).isEqualByComparingTo("51");
        verify(notifications).send(any());
    }
}
