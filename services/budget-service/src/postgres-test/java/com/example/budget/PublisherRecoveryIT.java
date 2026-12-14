package com.example.budget;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.example.budget.dto.CreateBudget;
import com.example.budget.entity.ExpenseCategory;
import com.example.budget.events.EventProcessor;
import com.example.budget.events.Incoming;
import com.example.budget.service.BudgetService;
import com.example.testing.RecoveryStack;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies ordered budget-event publication and identical retries when the published marker cannot be saved. */
@Tag("postgres")
class PublisherRecoveryIT {
    @Test
    void retriesOldestFirstAndResendsIdenticalAcknowledgedEventAfterRestart() throws Exception {
        try (var stack = new RecoveryStack(BudgetServiceApplication.class)) {
            var app = stack.start(false, true);
            var budgets = app.getBean(BudgetService.class);
            var processor = app.getBean(EventProcessor.class);
            var user = UUID.randomUUID();
            var category = ExpenseCategory.GROCERIES;
            var budget = budgets.create(new CreateBudget(user, category, "PLN",
                    BigDecimal.ONE, "2026-12"));
            for (int i = 0; i < 2; i++) {
                processor.apply(new Incoming(UUID.randomUUID(), UUID.randomUUID(),
                        UUID.randomUUID(), user, BigDecimal.TEN, "PLN", category, LocalDate.of(2026, 12, 1)));
                budgets.updateLimit(budget.id(), new BigDecimal("15"));
            }
            var db = stack.db;
            var ids = db.queryForList("SELECT event_id FROM outbox_event ORDER BY sequence_no", UUID.class);
            assertThat(ids).hasSize(2);
            RecoveryStack.await("oldest failed while topic unavailable", () -> db.queryForObject(
                    "SELECT attempts FROM outbox_event WHERE event_id = ?", Integer.class, ids.get(0)) >= 1);
            assertThat(db.queryForObject("SELECT attempts FROM outbox_event WHERE event_id = ?", Integer.class, ids.get(1))).isZero();
            // The broker can acknowledge the first row, but the following database write cannot commit.
            db.execute("ALTER TABLE outbox_event ADD CONSTRAINT block_mark CHECK (published_at IS NULL)");
            stack.topic("budget.exceeded.v1");
            var first = stack.read("budget.exceeded.v1", 1).getFirst();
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
            var records = stack.readUntil("budget.exceeded.v1", rows -> rows.size() >= 3
                    && java.util.Arrays.equals(rows.getLast().value(), RecoveryStack.bytes(expected.getLast())));
            assertThat(records.getLast().value()).isEqualTo(RecoveryStack.bytes(expected.getLast()));
            for (var copy : records.subList(0, records.size() - 1)) {
                assertThat(copy.key()).isEqualTo(first.key());
                assertThat(copy.value()).isEqualTo(RecoveryStack.bytes(expected.getFirst()));
            }
        }
    }
}
