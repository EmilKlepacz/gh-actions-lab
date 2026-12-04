package com.example.budget.client;

import java.net.InetSocketAddress;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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

import com.example.budget.dto.BudgetExceededNotification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationClientTest {
    private final UUID user = UUID.randomUUID();
    private final BudgetExceededNotification request = new BudgetExceededNotification(user, "BUDGET_EXCEEDED", "Limit exceeded");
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
        server.createContext("/internal/notifications", exchange -> {
            try (exchange) {
                String json = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if ("POST".equals(exchange.getRequestMethod()) && "/internal/notifications".equals(exchange.getRequestURI().toString())
                        && exchange.getRequestHeaders().getFirst("Content-Type").startsWith("application/json")) {
                    received.complete(json);
                    exchange.sendResponseHeaders(201, -1);
                } else {
                    exchange.sendResponseHeaders(400, -1);
                }
            }
        });
        server.start();

        new NotificationClient(url, Duration.ofSeconds(2)).send(request);
        var mapper = JsonMapper.builder().build();
        var expected = mapper.readTree("""
                {"userId":"%s","type":"BUDGET_EXCEEDED","message":"Limit exceeded"}
                """.formatted(user));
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

        var client = new NotificationClient(url, Duration.ofSeconds(2));
        assertThatThrownBy(() -> client.send(request)).isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    @Timeout(5)
    void timesOutIfTheDownstreamDoesNotRespond() {
        server.createContext("/", exchange -> { /* Leave the request unanswered until teardown. */ });
        server.start();

        var client = new NotificationClient(url, Duration.ofMillis(250));
        assertThatThrownBy(() -> client.send(request)).isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
            assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(ex).hasRootCauseInstanceOf(HttpTimeoutException.class);
        });
    }
}
