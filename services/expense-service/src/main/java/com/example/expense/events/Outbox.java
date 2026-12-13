package com.example.expense.events;

import java.time.Instant;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@Slf4j
@RequiredArgsConstructor
public class Outbox {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    record Envelope(UUID eventId, String eventType, int schemaVersion, Instant occurredAt,
                    UUID correlationId, Object payload) {}

    public void append(String topic, String type, String key, UUID correlationId, UUID expenseId, Object payload) {
        UUID eventId = UUID.randomUUID();
        var envelope = new Envelope(eventId, type, 1, Instant.now(), correlationId, payload);
        jdbc.update("INSERT INTO outbox_event (event_id, topic, record_key, payload) VALUES (?, ?, ?, ?)",
                eventId, topic, key, json.writeValueAsString(envelope));
        log.info("Queued {} event={} expense={} correlation={}", type, eventId, expenseId, correlationId);
    }
}
