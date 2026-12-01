package com.example.budget.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;

import com.example.budget.entity.Budget;
import com.example.budget.entity.ExpenseCategory;

public record BudgetResponse(
        UUID id,
        UUID userId,
        ExpenseCategory category,
        String currency,
        BigDecimal monthlyLimit,
        BigDecimal spentAmount,
        YearMonth budgetMonth,
        Instant createdAt,
        BigDecimal remainingAmount,
        BudgetStatus status) {
    public static BudgetResponse from(Budget budget) {
        var remaining = budget.getMonthlyLimit().subtract(budget.getSpentAmount());
        var status = switch (remaining.signum()) {
            case -1 -> BudgetStatus.EXCEEDED;
            case 0 -> BudgetStatus.LIMIT_REACHED;
            default -> BudgetStatus.WITHIN_LIMIT;
        };
        return new BudgetResponse(
                budget.getId(),
                budget.getUserId(),
                budget.getCategory(),
                budget.getCurrency(),
                budget.getMonthlyLimit(),
                budget.getSpentAmount(),
                YearMonth.from(budget.getBudgetMonth()),
                budget.getCreatedAt(),
                remaining,
                status);
    }
}
