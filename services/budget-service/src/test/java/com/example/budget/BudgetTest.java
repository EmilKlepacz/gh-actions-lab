package com.example.budget;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.example.budget.dto.BudgetResponse;
import com.example.budget.dto.BudgetStatus;
import com.example.budget.dto.CreateBudget;
import com.example.budget.entity.Budget;
import com.example.budget.entity.ExpenseCategory;

import static org.assertj.core.api.Assertions.assertThat;

class BudgetTest {
    @Test
    void onlyCrossingFromAtOrBelowTheLimitSignalsANotification() {
        var budget = new Budget(new CreateBudget(UUID.randomUUID(), ExpenseCategory.GROCERIES, "PLN",
                new BigDecimal("50.00"), "2026-12"));

        assertThat(budget.applyExpense(new BigDecimal("49.99"))).isFalse();
        assertThat(BudgetResponse.from(budget).status()).isEqualTo(BudgetStatus.WITHIN_LIMIT);
        assertThat(budget.applyExpense(new BigDecimal("0.01"))).isFalse();
        assertThat(BudgetResponse.from(budget).status()).isEqualTo(BudgetStatus.LIMIT_REACHED);
        assertThat(budget.applyExpense(new BigDecimal("2.50"))).isTrue();
        assertThat(budget.applyExpense(BigDecimal.ONE)).isFalse();
        assertThat(BudgetResponse.from(budget).status()).isEqualTo(BudgetStatus.EXCEEDED);
        assertThat(BudgetResponse.from(budget).remainingAmount()).isEqualByComparingTo("-3.50");
    }
}
