package com.example.budget.events;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.UUID;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.budget.entity.ExpenseCategory;
import com.example.budget.repository.BudgetRepository;

@Service
@Slf4j
@RequiredArgsConstructor
public class EventProcessor {
    private final JdbcTemplate jdbc;
    private final MeterRegistry metrics;
    private final BudgetRepository budgets;
    private final Outbox outbox;

    record BudgetExceeded(UUID budgetId, UUID userId, UUID triggeringExpenseId, ExpenseCategory category,
                          YearMonth budgetMonth, String spentAmount, String monthlyLimit, String currency) {}

    @Transactional
    public void apply(Incoming event) {
        log.info("Processing event={} expense={} correlation={}", event.eventId(), event.expenseId(), event.correlationId());
        int inserted = jdbc.update("""
                INSERT INTO event_inbox (consumer_name, event_id) VALUES ('budget-service-v1', ?) ON CONFLICT DO NOTHING
                """, event.eventId());
        if (inserted == 0) {
            metrics.counter("events.duplicates").increment();
            return;
        }
        int source = jdbc.update("INSERT INTO source_expense (expense_id) VALUES (?) ON CONFLICT DO NOTHING",
                event.expenseId());
        if (source == 0) {
            metrics.counter("events.duplicates").increment();
            return;
        }
        var match = budgets.findLockedByUserIdAndCategoryAndCurrencyAndBudgetMonth(event.userId(),
                event.category(), event.currency(), event.expenseDate().withDayOfMonth(1));
        if (match.isEmpty()) {
            jdbc.update("UPDATE source_expense SET ignored = TRUE WHERE expense_id = ?", event.expenseId());
            metrics.counter("events.ignored").increment();
            return;
        }
        var budget = match.get();
        if (budget.getSpentAmount().add(event.amount()).compareTo(new BigDecimal("99999999999999999.99")) > 0) {
            throw new InvalidEvent("Accumulated spending exceeds the storage limit");
        }
        if (budget.applyExpense(event.amount())) {
            var crossing = new BudgetExceeded(budget.getId(), event.userId(), event.expenseId(), event.category(),
                    YearMonth.from(budget.getBudgetMonth()), budget.getSpentAmount().toPlainString(),
                    budget.getMonthlyLimit().toPlainString(), event.currency());
            outbox.append("budget.exceeded.v1", "BudgetExceeded", budget.getId().toString(),
                    event.correlationId(), event.expenseId(), crossing);
        }
    }
}
