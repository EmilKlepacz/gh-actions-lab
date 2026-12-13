package com.example.kafka;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DltCommandTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String EXPENSE = "expense.registered.v1";
    private static final String BUDGET = "budget.exceeded.v1";

    private byte[] fixture(String topic) throws Exception {
        try (var stream = getClass().getResourceAsStream("/" + topic + ".fixture.json")) {
            return stream.readAllBytes();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {EXPENSE, BUDGET})
    void allowsRepairOfMalformedOrMissingValue(String topic) throws Exception {
        byte[] repaired = fixture(topic);
        for (byte[] original : new byte[][]{null, {}, "bad json".getBytes(StandardCharsets.UTF_8)}) {
            assertEquals(JSON.readTree(repaired), DltCommand.validateReplay(topic, Map.of(), original, repaired));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"eventId", "correlationId"})
    void rejectsChangingIdentityFromDltHeaders(String id) throws Exception {
        byte[] value = fixture(EXPENSE);
        var headers = Map.of(id, UUID.randomUUID().toString().replace("-", ""));
        assertThrows(IllegalArgumentException.class, () -> DltCommand.validateReplay(EXPENSE, headers, null, value));
    }

    @ParameterizedTest
    @ValueSource(strings = {"expenseId", "triggeringExpenseId", "budgetId"})
    void rejectsChangingBusinessIdentity(String id) throws Exception {
        String topic = id.equals("expenseId") ? EXPENSE : BUDGET;
        byte[] original = fixture(topic);
        var event = JSON.readTree(original);
        ((ObjectNode) event.required("payload")).put(id, UUID.randomUUID().toString());
        byte[] repaired = JSON.writeValueAsBytes(event);
        assertThrows(IllegalArgumentException.class, () -> DltCommand.validateReplay(topic, Map.of(), original, repaired));
    }

    @Test
    void rejectsAnInvalidEnvelopeEvenWithoutARepairFile() throws Exception {
        var event = (ObjectNode) JSON.readTree(fixture(EXPENSE));
        event.put("correlationId", "invalid-uuid");
        byte[] invalid = JSON.writeValueAsBytes(event);
        assertThrows(IllegalArgumentException.class, () -> DltCommand.validateReplay(EXPENSE, Map.of(), invalid, invalid));
    }
}
