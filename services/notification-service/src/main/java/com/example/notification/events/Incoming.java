package com.example.notification.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public record Incoming(UUID eventId, UUID correlationId, UUID budgetId, UUID userId, UUID triggeringExpenseId,
                     String category, YearMonth budgetMonth, BigDecimal spentAmount, BigDecimal monthlyLimit, String currency) {
    private static final Set<String> CATEGORIES = Set.of("GROCERIES", "TRANSPORT", "ENTERTAINMENT", "HOUSING", "HEALTH", "OTHER");

    public static Incoming parse(JsonNode root) {
        if (root == null || !root.path("schemaVersion").isIntegralNumber()
                || !"1".equals(root.path("schemaVersion").toString())
                || !"BudgetExceeded".equals(text(root, "eventType"))) {
            throw new InvalidEvent("Unsupported event type or version");
        }
        try {
            UUID eventId = uuid(root, "eventId");
            UUID correlationId = uuid(root, "correlationId");
            String occurredAt = text(root, "occurredAt");
            if (!occurredAt.endsWith("Z")) {
                throw new InvalidEvent("Expected UTC occurredAt");
            }
            Instant.parse(occurredAt);
            var payload = root.path("payload");
            UUID userId = uuid(payload, "userId");
            String currency = text(payload, "currency");
            if (!currency.equals("PLN")) {
                throw new InvalidEvent("Unsupported currency");
            }
            String category = text(payload, "category");
            String month = text(payload, "budgetMonth");
            if (!month.matches("(?!0000)[0-9]{4}-(0[1-9]|1[0-2])")
                    || !CATEGORIES.contains(category)) {
                throw new InvalidEvent("Invalid budget month or category");
            }
            var spent = money(payload, "spentAmount");
            var limit = money(payload, "monthlyLimit");
            if (spent.compareTo(limit) <= 0) {
                throw new InvalidEvent("BudgetExceeded requires spending above the monthly limit");
            }
            return new Incoming(eventId, correlationId, uuid(payload, "budgetId"), userId,
                    uuid(payload, "triggeringExpenseId"), category, YearMonth.parse(month), spent, limit, currency);
        } catch (IllegalArgumentException | DateTimeParseException ex) {
            throw new InvalidEvent("Invalid identifier, category or calendar value");
        }
    }

    private static String text(JsonNode node, String field) {
        if (!node.path(field).isString()) {
            throw new InvalidEvent("Expected string field " + field);
        }
        return node.path(field).asString();
    }

    private static UUID uuid(JsonNode node, String field) {
        String value = text(node, field);
        var id = UUID.fromString(value);
        if (!id.toString().equalsIgnoreCase(value)) {
            throw new InvalidEvent("Invalid UUID in " + field);
        }
        return id;
    }

    private static BigDecimal money(JsonNode node, String field) {
        String value = text(node, field);
        if (!value.matches("(0|[1-9][0-9]{0,16})([.][0-9]{1,2})?")) {
            throw new InvalidEvent("Invalid decimal in " + field);
        }
        var amount = new BigDecimal(value);
        if (amount.signum() <= 0) {
            throw new InvalidEvent("Expected positive " + field);
        }
        return amount;
    }
}
