package com.example.expense.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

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
}
