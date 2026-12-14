package com.example.expense;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.example.expense.dto.CreateExpense;
import com.example.expense.entity.ExpenseCategory;
import com.example.expense.service.ExpenseService;
import com.example.testing.RecoveryStack;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies ordered outbox retries and identical event redelivery after acknowledgement and restart failures. */
@Tag("postgres")
class PublisherRecoveryIT {
    @Test
    void retriesOldestFirstAndResendsIdenticalAcknowledgedEventAfterRestart() throws Exception {
        try (var stack = new RecoveryStack(ExpenseServiceApplication.class)) {
            var app = stack.start(false, true);
            var service = app.getBean(ExpenseService.class);
            var expense = new CreateExpense(UUID.randomUUID(), BigDecimal.ONE, "PLN",
                    ExpenseCategory.OTHER, null, LocalDate.of(2026, 12, 1));
            service.register(expense);
            service.register(expense);
            var db = stack.db;
            var ids = db.queryForList("SELECT event_id FROM outbox_event ORDER BY sequence_no", UUID.class);
            assertThat(ids).hasSize(2);
            RecoveryStack.await("oldest failed while topic unavailable", () -> db.queryForObject(
                    "SELECT attempts FROM outbox_event WHERE event_id = ?", Integer.class, ids.get(0)) >= 1);
            assertThat(db.queryForObject("SELECT attempts FROM outbox_event WHERE event_id = ?", Integer.class, ids.get(1))).isZero();
            // The broker can acknowledge the first row, but the following database write cannot commit.
            db.execute("ALTER TABLE outbox_event ADD CONSTRAINT block_mark CHECK (published_at IS NULL)");
            stack.topic("expense.registered.v1");
            var first = stack.read("expense.registered.v1", 1).getFirst();
            var metrics = app.getBean(MeterRegistry.class);
            RecoveryStack.await("mark failure counted and retry saved", () ->
                    metrics.find("outbox.mark.failures").counter() != null
                    && db.queryForObject("SELECT attempts FROM outbox_event WHERE event_id = ?", Integer.class, ids.get(0)) >= 2);
            stack.stop();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM outbox_event WHERE published_at IS NULL", Integer.class)).isEqualTo(2);
            db.execute("ALTER TABLE outbox_event DROP CONSTRAINT block_mark");
            stack.start(false, true);
            RecoveryStack.await("both acknowledged", () -> db.queryForObject(
                    "SELECT COUNT(*) FROM outbox_event WHERE published_at IS NOT NULL", Integer.class) == 2);
            var expected = db.queryForList("SELECT payload FROM outbox_event ORDER BY sequence_no", String.class);
            var records = stack.readUntil("expense.registered.v1", rows -> rows.size() >= 3
                    && java.util.Arrays.equals(rows.getLast().value(), RecoveryStack.bytes(expected.getLast())));
            assertThat(records.getLast().value()).isEqualTo(RecoveryStack.bytes(expected.getLast()));
            for (var copy : records.subList(0, records.size() - 1)) {
                assertThat(copy.key()).isEqualTo(first.key());
                assertThat(copy.value()).isEqualTo(RecoveryStack.bytes(expected.getFirst()));
            }
        }
    }
}
