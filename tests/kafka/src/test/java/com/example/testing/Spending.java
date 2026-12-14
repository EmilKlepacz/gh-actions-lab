package com.example.testing;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Shares HTTP operations and eventual-state assertions for spending scenarios across stack test environments. */
record Spending(String expense, String budget, String notification) {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Duration TIMEOUT = Duration.ofSeconds(
            Long.parseLong(System.getenv().getOrDefault("SMOKE_TIMEOUT_SECONDS", "30")));
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    static JsonNode request(String method, String url, Object body, int expectedStatus) throws Exception {
        var data = body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body));
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json").method(method, data).build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s returned %s", method, url, response.body()).isEqualTo(expectedStatus);
        return JSON.readTree(response.body());
    }

    static JsonNode get(String url) throws Exception {
        return request("GET", url, null, 200);
    }

    static void ready(String url) {
        await().alias(url + " health").atMost(Duration.ofSeconds(120)).ignoreException(IOException.class)
                .untilAsserted(() -> assertThat(get(url + "/actuator/health").required("status").asString()).isEqualTo("UP"));
    }

    Account account(int limit) throws Exception {
        var user = UUID.randomUUID().toString();
        var row = request("POST", budget + "/api/budgets", Map.of("userId", user, "category", "GROCERIES",
                "currency", "PLN", "monthlyLimit", limit, "budgetMonth", "2026-12"), 201);
        String id = row.required("id").asString();
        System.out.printf("Created user=%s budget=%s%n", user, id);
        return new Account(this, user, id);
    }

    record Account(Spending api, String user, String id) {
        String budgetUrl() {
            return api.budget + "/api/budgets/" + id;
        }

        String spend(String amount) throws Exception {
            String expense = request("POST", api.expense + "/api/expenses", Map.of("userId", user, "category", "GROCERIES",
                    "currency", "PLN", "amount", new BigDecimal(amount), "expenseDate", "2026-12-01"), 201)
                    .required("id").asString();
            System.out.printf("Created expense=%s for user=%s%n", expense, user);
            return expense;
        }

        JsonNode total(String amount) {
            return await().alias("budget " + id + " spent " + amount).atMost(TIMEOUT)
                    .until(() -> get(budgetUrl()), row -> row.required("spentAmount").decimalValue()
                            .compareTo(new BigDecimal(amount)) == 0);
        }

        JsonNode limit(int amount) throws Exception {
            return request("PATCH", budgetUrl() + "/limit", Map.of("monthlyLimit", amount), 200);
        }

        JsonNode notices() throws Exception {
            return get(api.notification + "/api/notifications?userId=" + user);
        }

        JsonNode notices(int count) {
            return await().alias("notifications for " + user).atMost(TIMEOUT)
                    .until(this::notices, rows -> rows.isArray() && rows.size() == count);
        }
    }

    /** Crosses two budget limits and verifies totals, notification contents and the preserved read status. */
    Account scenario() throws Exception {
        var account = account(100);
        account.spend("80");
        account.spend("20");
        account.total("100");
        assertThat(account.notices().size()).isZero();

        account.spend("5");
        account.spend("2.50");
        assertThat(account.total("107.50").required("remainingAmount").decimalValue()).isEqualByComparingTo("-7.50");
        String firstMessage = "GROCERIES budget for 2026-12 exceeded: spent 105.00 PLN against a limit of 100.00 PLN.";
        String secondMessage = "GROCERIES budget for 2026-12 exceeded: spent 127.50 PLN against a limit of 120.00 PLN.";
        var first = account.notices(1).required(0);
        assertNotice(first, firstMessage, false);
        request("PATCH", notification + "/api/notifications/" + first.required("id").asString() + "/read", null, 200);

        assertThat(account.limit(120).required("remainingAmount").decimalValue()).isEqualByComparingTo("12.50");
        assertThat(account.notices().size()).isOne();
        account.spend("20");
        account.total("127.50");
        var rows = account.notices(2);
        // Notification ordering is not part of the public API.
        boolean firstAtZero = rows.required(0).required("id").equals(first.required("id"));
        assertNotice(rows.required(firstAtZero ? 0 : 1), firstMessage, true);
        assertNotice(rows.required(firstAtZero ? 1 : 0), secondMessage, false);
        return account;
    }

    private static void assertNotice(JsonNode notice, String message, boolean read) {
        assertThat(notice.required("type").asString()).isEqualTo("BUDGET_EXCEEDED");
        assertThat(notice.required("message").asString()).isEqualTo(message);
        assertThat(notice.required("read").asBoolean()).isEqualTo(read);
    }
}
