package com.example.expense.events;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "outbox.enabled", matchIfMissing = true)
@Slf4j
public class OutboxPublisher {
    private final JdbcTemplate jdbc;
    private final KafkaTemplate<byte[], byte[]> kafka;
    private final MeterRegistry metrics;
    // Only the scheduled worker accesses this deadline when the database cannot store retry state.
    private Instant retryPersistenceAfter = Instant.MIN;

    public OutboxPublisher(JdbcTemplate jdbc, KafkaTemplate<byte[], byte[]> kafka, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.metrics = metrics;
        metrics.gauge("outbox.pending", this, publisher -> publisher.jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE published_at IS NULL", Long.class));
        metrics.gauge("outbox.oldest.seconds", this, publisher -> publisher.oldestAge());
    }

    private long oldestAge() {
        var oldest = jdbc.queryForObject("SELECT MIN(created_at) FROM outbox_event WHERE published_at IS NULL",
                OffsetDateTime.class);
        return oldest == null ? 0 : Math.max(0, Duration.between(oldest.toInstant(), Instant.now()).toSeconds());
    }

    record Pending(UUID id, String topic, String key, String payload, int attempts, OffsetDateTime nextAttempt) {}

    @Scheduled(fixedDelayString = "${outbox.poll-ms:200}")
    public void publish() {
        if (Instant.now().isBefore(retryPersistenceAfter)) {
            return;
        }
        var rows = jdbc.query("""
                SELECT event_id, topic, record_key, payload, attempts, next_attempt_at
                FROM outbox_event WHERE published_at IS NULL ORDER BY sequence_no LIMIT 32
                """, (rs, i) -> new Pending(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getInt(5), rs.getObject(6, OffsetDateTime.class)));
        for (var row : rows) {
            if (row.nextAttempt().toInstant().isAfter(Instant.now())) {
                return;
            }
            try {
                kafka.send(row.topic(), row.key().getBytes(StandardCharsets.UTF_8),
                        row.payload().getBytes(StandardCharsets.UTF_8)).get(6, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                scheduleRetry(row, ex);
                return;
            }
            try {
                jdbc.update("UPDATE outbox_event SET published_at = CURRENT_TIMESTAMP WHERE event_id = ?", row.id());
            } catch (DataAccessException ex) {
                metrics.counter("outbox.mark.failures").increment();
                scheduleRetry(row, ex);
                return;
            }
            log.info("Published event={} topic={}", row.id(), row.topic());
        }
    }

    private void scheduleRetry(Pending row, Exception failure) {
        metrics.counter("outbox.publish.failures").increment();
        long seconds = Math.min(60, 1L << Math.min(row.attempts(), 6));
        try {
            jdbc.update("""
                    UPDATE outbox_event SET attempts = attempts + 1, next_attempt_at = ?
                    WHERE event_id = ? AND published_at IS NULL
                    """, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(seconds), row.id());
            log.warn("Retrying event={} in {} seconds after {}", row.id(), seconds, failure.getClass().getSimpleName());
        } catch (DataAccessException ex) {
            retryPersistenceAfter = Instant.now().plusSeconds(60);
            log.warn("Could not persist retry for event={}. Pausing publisher for 60 seconds after {}",
                    row.id(), ex.getClass().getSimpleName());
        }
    }
}
