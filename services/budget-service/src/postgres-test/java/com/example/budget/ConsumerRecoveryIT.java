package com.example.budget;

import java.math.BigDecimal;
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

import com.example.budget.dto.CreateBudget;
import com.example.budget.entity.ExpenseCategory;
import com.example.budget.events.EventListener;
import com.example.budget.service.BudgetService;
import com.example.testing.RecoveryStack;

import static com.example.testing.RecoveryStack.await;
import static com.example.testing.RecoveryStack.bytes;
import static org.assertj.core.api.Assertions.assertThat;

/** Checks expense deduplication, offset recovery, invalid-event quarantine and processing after database outages. */
@Tag("postgres")
class ConsumerRecoveryIT {
    private static final String TOPIC = "expense.registered.v1";
    private static final String GROUP = "budget-service-v1";
    private static final byte[] KEY = bytes("fixture-key");

    @Test
    void recoversCommittedBusinessTransactionWithUncommittedOffsetAndQuarantinesPermanentFailures() throws Exception {
        try (var stack = new RecoveryStack(BudgetServiceApplication.class)) {
            stack.topic(TOPIC);
            var app = stack.start(false, false);
            var json = JsonMapper.builder().build();
            var event = (ObjectNode) json.readTree(Files.readString(Path.of("../../contracts/events/" + TOPIC + ".fixture.json")));
            event.put("optionalExtension", "accepted");
            var payload = (ObjectNode) event.path("payload");
            payload.put("optionalExtension", true);
            var user = UUID.fromString(payload.path("userId").asString());
            app.getBean(BudgetService.class).create(
                    new CreateBudget(user, ExpenseCategory.GROCERIES,
                            "PLN", BigDecimal.ONE, "2026-12"));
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

            stack.start(true, false);
            stack.send(TOPIC, KEY, original);
            await("redelivered and duplicate offsets committed", () -> stack.offset(TOPIC, GROUP) == 2);
            assertThat(stack.db.queryForObject("SELECT spent_amount FROM budget", BigDecimal.class)).isEqualByComparingTo("5");
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class)).isOne();
            stack.stop();
            stack.send(TOPIC, KEY, original);
            app = stack.start(true, false);
            await("restart replay", () -> stack.offset(TOPIC, GROUP) == 3);
            assertThat(stack.db.queryForObject("SELECT spent_amount FROM budget", BigDecimal.class)).isEqualByComparingTo("5");
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class)).isOne();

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
            assertThat(stack.db.queryForObject("SELECT spent_amount FROM budget", BigDecimal.class)).isEqualByComparingTo("5");
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class)).isOne();
            // Block new PostgreSQL connections and terminate the application pool's existing sessions.
            var next = event.deepCopy().put("eventId", UUID.randomUUID().toString());
            ((ObjectNode) next.path("payload")).put("expenseId", UUID.randomUUID().toString());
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
            var rewrapped = event.deepCopy().put("eventId", UUID.randomUUID().toString());
            stack.send(TOPIC, KEY, json.writeValueAsBytes(rewrapped));
            await("same source expense", () -> stack.offset(TOPIC, GROUP) == 8);
            assertThat(stack.db.queryForObject("SELECT spent_amount FROM budget", BigDecimal.class)).isEqualByComparingTo("10");
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class)).isOne();
            var overflow = event.deepCopy().put("eventId", UUID.randomUUID().toString());
            ((ObjectNode) overflow.path("payload")).put("expenseId", UUID.randomUUID().toString())
                    .put("amount", "99999999999999999.99");
            stack.send(TOPIC, KEY, json.writeValueAsBytes(overflow));
            await("overflow quarantined", () -> stack.offset(TOPIC, GROUP) == 9);
            assertThat(stack.read(TOPIC + ".DLT", 4).getLast().value()).isEqualTo(json.writeValueAsBytes(overflow));
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM source_expense", Integer.class)).isEqualTo(2);
            assertThat(stack.db.queryForObject("SELECT spent_amount FROM budget", BigDecimal.class)).isEqualByComparingTo("10");
            var missing = event.deepCopy().put("eventId", UUID.randomUUID().toString());
            var missingUser = UUID.randomUUID();
            ((ObjectNode) missing.path("payload")).put("expenseId", UUID.randomUUID().toString()).put("userId", missingUser.toString());
            stack.send(TOPIC, KEY, json.writeValueAsBytes(missing));
            await("ignored and acknowledged", () -> stack.offset(TOPIC, GROUP) == 10);
            assertThat(stack.db.queryForObject("SELECT COUNT(*) FROM source_expense WHERE ignored", Integer.class)).isOne();
            app.getBean(BudgetService.class).create(new CreateBudget(
                    missingUser, ExpenseCategory.GROCERIES, "PLN", BigDecimal.TEN, "2026-12"));
            missing.put("eventId", UUID.randomUUID().toString());
            stack.send(TOPIC, KEY, json.writeValueAsBytes(missing));
            await("ignored source replay", () -> stack.offset(TOPIC, GROUP) == 11);
            assertThat(stack.db.queryForObject("SELECT spent_amount FROM budget WHERE user_id = ?", BigDecimal.class,
                    missingUser)).isEqualByComparingTo("0");
        }
    }
}
