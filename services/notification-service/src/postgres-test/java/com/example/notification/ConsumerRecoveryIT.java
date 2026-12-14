package com.example.notification;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import com.example.notification.events.EventListener;
import com.example.notification.service.NotificationService;
import com.example.testing.RecoveryStack;

import static com.example.testing.RecoveryStack.await;
import static com.example.testing.RecoveryStack.bytes;
import static org.assertj.core.api.Assertions.assertThat;

/** Checks notification deduplication and read-state preservation across replay, invalid events and database outages. */
@Tag("postgres")
class ConsumerRecoveryIT {
    private static final String TOPIC = "budget.exceeded.v1";
    private static final String GROUP = "notification-service-v1";
    private static final byte[] KEY = bytes("fixture-key");

    @Test
    void recoversCommittedBusinessTransactionWithUncommittedOffsetAndQuarantinesPermanentFailures() throws Exception {
        try (var stack = new RecoveryStack(NotificationServiceApplication.class)) {
            stack.topic(TOPIC);
            var app = stack.start(false, false);
            var json = JsonMapper.builder().build();
            var event = (ObjectNode) json.readTree(Files.readString(Path.of("../../contracts/events/" + TOPIC + ".fixture.json")));
            event.put("optionalExtension", "accepted");
            var payload = (ObjectNode) event.path("payload");
            payload.put("optionalExtension", true);

            byte[] original = json.writeValueAsBytes(event);
            stack.send(TOPIC, KEY, original);
            var tp = new TopicPartition(TOPIC, 0);
            try (var consumer = stack.consumer(GROUP, TOPIC)) {
                consumer.commitSync(Map.of(tp, new OffsetAndMetadata(0)));
                var record = KafkaTestUtils.getSingleRecord(consumer, TOPIC, Duration.ofSeconds(10));
                app.getBean(EventListener.class).receive(record);
                // Close the consumer and the application after the DB commit, before acknowledging this record.
            }
            assertThat(stack.offset(TOPIC, GROUP)).isZero();
            var id = stack.db.queryForObject("SELECT id FROM notification", UUID.class);
            app.getBean(NotificationService.class).markRead(id);
            stack.start(true, false);
            stack.send(TOPIC, KEY, original);
            await("redelivered and duplicate offsets committed", () -> stack.offset(TOPIC, GROUP) == 2);
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM notification", Integer.class)).isOne();
            assertThat(stack.db.queryForObject("SELECT is_read FROM notification", Boolean.class)).isTrue();
            stack.stop();
            stack.send(TOPIC, KEY, original);
            app = stack.start(true, false);
            await("restart replay", () -> stack.offset(TOPIC, GROUP) == 3);
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM notification", Integer.class)).isOne();
            assertThat(stack.db.queryForObject("SELECT is_read FROM notification", Boolean.class)).isTrue();

            // The DLT is deliberately missing and broker auto-creation is off.
            var metrics = app.getBean(MeterRegistry.class);
            stack.send(TOPIC, KEY, bytes("{broken"));
            await("failed DLT acknowledgment", () -> metrics.find("events.dlt.failures").counter() != null);
            assertThat(stack.offset(TOPIC, GROUP)).isEqualTo(3);
            stack.topic(TOPIC + ".DLT");
            var unsupported = event.deepCopy().put("schemaVersion", 2);
            stack.send(TOPIC, KEY, json.writeValueAsBytes(unsupported));
            var invalid = event.deepCopy();
            ((ObjectNode) invalid.path("payload")).remove("userId");
            stack.send(TOPIC, KEY, json.writeValueAsBytes(invalid));
            await("permanent failures quarantined", () -> stack.offset(TOPIC, GROUP) == 6);
            var dead = stack.read(TOPIC + ".DLT", 3);
            assertThat(dead.get(0).value()).isEqualTo(bytes("{broken"));
            assertThat(dead.get(0).key()).isEqualTo(KEY);
            var headers = dead.get(1).headers();
            assertThat(headers.lastHeader("source-offset").value()).isEqualTo(bytes("4"));
            assertThat(headers.lastHeader("eventId").value()).isEqualTo(bytes(event.path("eventId").asString()));
            assertThat(headers.lastHeader("correlationId").value()).isEqualTo(bytes(event.path("correlationId").asString()));
            assertThat(headers.lastHeader("error")).isNotNull();
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM notification", Integer.class)).isOne();
            assertThat(stack.db.queryForObject("SELECT is_read FROM notification", Boolean.class)).isTrue();
            // Block new PostgreSQL connections and terminate the application pool's existing sessions.
            var next = event.deepCopy().put("eventId", UUID.randomUUID().toString());
            ((ObjectNode) next.path("payload")).put("triggeringExpenseId", UUID.randomUUID().toString());
            stack.databaseAvailable(false);
            try {
                stack.send(TOPIC, KEY, json.writeValueAsBytes(next));
                var poolTimeouts = metrics.get("hikaricp.connections.timeout").counter();
                double before = poolTimeouts.count();
                await("database unavailable across repeated connection timeouts", () -> poolTimeouts.count() >= before + 12);
                assertThat(stack.offset(TOPIC, GROUP)).isEqualTo(6);
            } finally {
                stack.databaseAvailable(true);
            }
            await("database recovery", () -> stack.offset(TOPIC, GROUP) == 7);
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM event_inbox", Integer.class)).isEqualTo(2);
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM notification", Integer.class)).isEqualTo(2);
        }
    }
}
