package com.example.expense.client;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import com.example.expense.dto.ExpenseResponse;
import com.example.expense.entity.ExpenseCategory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BudgetClientTest {
    private final UUID user = UUID.randomUUID();
    private final ExpenseResponse request = new ExpenseResponse(UUID.randomUUID(), user,
            new BigDecimal("12.34"), "PLN", ExpenseCategory.HOUSING, "Rent", LocalDate.of(2026, 12, 1),
            Instant.parse("2026-12-01T10:00:00Z"));
    private HttpServer server;
    private String url;

    @BeforeEach
    void listen() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        url = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void postsTheExpectedContract() throws Exception {
        var received = new CompletableFuture<String>();
        server.createContext("/internal/budgets/expenses", exchange -> {
            try (exchange) {
                String json = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if ("POST".equals(exchange.getRequestMethod()) && "/internal/budgets/expenses".equals(exchange.getRequestURI().toString())
                        && exchange.getRequestHeaders().getFirst("Content-Type").startsWith("application/json")) {
                    received.complete(json);
                    exchange.sendResponseHeaders(204, -1);
                } else {
                    exchange.sendResponseHeaders(400, -1);
                }
            }
        });
        server.start();

        new BudgetClient(url, Duration.ofSeconds(2)).send(request);
        var mapper = JsonMapper.builder().build();
        var expected = mapper.readTree("""
                {"id":"%s","userId":"%s","amount":12.34,"currency":"PLN","category":"HOUSING","description":"Rent",
                 "expenseDate":"2026-12-01","createdAt":"2026-12-01T10:00:00Z"}
                """.formatted(request.id(), user));
        assertThat(mapper.readTree(received.get(2, TimeUnit.SECONDS))).isEqualTo(expected);
    }

    @Test
    void reportsNonSuccessfulResponsesAsBadGateway() {
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(503, -1);
            }
        });
        server.start();

        var client = new BudgetClient(url, Duration.ofSeconds(2));
        assertThatThrownBy(() -> client.send(request)).isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    @Timeout(5)
    void timesOutIfTheDownstreamDoesNotRespond() {
        server.createContext("/", exchange -> { /* Leave the request unanswered until teardown. */ });
        server.start();

        var client = new BudgetClient(url, Duration.ofMillis(250));
        assertThatThrownBy(() -> client.send(request)).isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
            assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(ex).hasRootCauseInstanceOf(HttpTimeoutException.class);
        });
    }
}
