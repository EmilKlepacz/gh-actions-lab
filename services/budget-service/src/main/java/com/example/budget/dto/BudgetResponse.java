package com.example.budget.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;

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
}
