package com.example.budget;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import com.example.budget.dto.BudgetStatus;
import com.example.budget.dto.CreateBudget;
import com.example.budget.entity.Budget;
import com.example.budget.entity.ExpenseCategory;
import com.example.budget.mapper.BudgetMapper;

import static org.assertj.core.api.Assertions.assertThat;

class BudgetTest {
    @Test
    void onlyCrossingFromAtOrBelowTheLimitSignalsANotification() {
        var mapper = Mappers.getMapper(BudgetMapper.class);
        var budget = new Budget(new CreateBudget(UUID.randomUUID(), ExpenseCategory.GROCERIES, "PLN",
                new BigDecimal("50.00"), "2026-12"));

        assertThat(budget.applyExpense(new BigDecimal("49.99"))).isFalse();
        assertThat(mapper.toResponse(budget).status()).isEqualTo(BudgetStatus.WITHIN_LIMIT);
        assertThat(budget.applyExpense(new BigDecimal("0.01"))).isFalse();
        assertThat(mapper.toResponse(budget).status()).isEqualTo(BudgetStatus.LIMIT_REACHED);
        assertThat(budget.applyExpense(new BigDecimal("2.50"))).isTrue();
        assertThat(budget.applyExpense(BigDecimal.ONE)).isFalse();
        assertThat(mapper.toResponse(budget).status()).isEqualTo(BudgetStatus.EXCEEDED);
        assertThat(mapper.toResponse(budget).remainingAmount()).isEqualByComparingTo("-3.50");
    }
}
