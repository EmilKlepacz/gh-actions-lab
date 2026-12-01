package com.example.expense.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import com.example.expense.entity.Expense;
import com.example.expense.entity.ExpenseCategory;

public record ExpenseResponse(
        UUID id,
        UUID userId,
        BigDecimal amount,
        String currency,
        ExpenseCategory category,
        String description,
        LocalDate expenseDate,
        Instant createdAt) {
    public static ExpenseResponse from(Expense expense) {
        return new ExpenseResponse(
                expense.getId(),
                expense.getUserId(),
                expense.getAmount(),
                expense.getCurrency(),
                expense.getCategory(),
                expense.getDescription(),
                expense.getExpenseDate(),
                expense.getCreatedAt());
    }
}
