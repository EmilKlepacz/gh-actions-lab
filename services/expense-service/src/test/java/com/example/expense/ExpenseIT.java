package com.example.expense;

import java.util.UUID;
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

import com.example.expense.client.BudgetClient;
import com.example.expense.dto.ExpenseResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ActiveProfiles("h2")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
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
    void preservesPopulatedV1TableWhenUpgrading() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        var jdbc = new JdbcTemplate(dataSource);
        var config = Flyway.configure().dataSource(dataSource).schemas(schema);
        config.target("1").load().migrate();
        jdbc.update("INSERT INTO " + schema + ".expense (id, amount, currency) VALUES (?, 42.50, 'EUR')", user);
        config.target("latest").load().migrate();

        assertThat(jdbc.queryForObject("SELECT currency FROM " + schema + ".expense_v1_archive WHERE id = ?",
                String.class, user)).isEqualTo("EUR");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".expense", Integer.class)).isZero();
    }

    @MockitoBean
    private BudgetClient budgets;

    private RestClient.ResponseSpec register(String amount, String currency) {
        return api.post().uri("/api/expenses").contentType(MediaType.APPLICATION_JSON).body("""
                {"userId":"%s","amount":%s,"currency":"%s","category":"GROCERIES","expenseDate":"2026-12-01"}
                """.formatted(user, amount, currency)).retrieve();
    }

    @Test
    void registersAndForwardsTheCommittedExpense() {
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            ExpenseResponse forwarded = call.getArgument(0);
            assertThat(new JdbcTemplate(dataSource).queryForObject("SELECT COUNT(*) FROM expense WHERE id = ?",
                    Integer.class, forwarded.id())).isOne();
            return null;
        }).when(budgets).send(any());

        var created = register("23.45", "PLN").toEntity(ExpenseResponse.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        var expense = created.getBody();
        assertThat(expense.userId()).isEqualTo(user);
        assertThat(expense.amount()).isEqualByComparingTo("23.45");
        assertThat(expense.createdAt()).isNotNull();
        verify(budgets).send(expense);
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
        verifyNoInteractions(budgets);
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
        verifyNoInteractions(budgets);
    }

    @Test
    void reportsDownstreamFailureAfterSavingTheExpense() {
        doThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY)).when(budgets).send(any());
        assertThatThrownBy(() -> register("1.00", "PLN").toBodilessEntity())
                .isInstanceOf(HttpServerErrorException.BadGateway.class);
        assertThat(api.get().uri("/api/expenses?userId={u}", user).retrieve().body(ExpenseResponse[].class))
                .hasSize(1);
        verify(budgets).send(any());
    }

    @Test
    void missingExpenseReturnsNotFound() {
        assertThatThrownBy(() -> api.get().uri("/api/expenses/{id}", UUID.randomUUID()).retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.NotFound.class);
    }
}
