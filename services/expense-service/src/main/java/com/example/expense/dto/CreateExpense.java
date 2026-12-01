package com.example.expense.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Positive;
import tools.jackson.databind.annotation.JsonDeserialize;

import com.example.expense.entity.ExpenseCategory;

public record CreateExpense(
        @NotNull UUID userId,
        @NotNull @Positive @DecimalMax("99999999999999999.99") @Digits(integer = 17, fraction = 2) BigDecimal amount,
        @NotNull @Pattern(regexp = "PLN") String currency,
        @NotNull ExpenseCategory category,
        @Size(max = 255) String description,
        @NotNull @JsonDeserialize(converter = ExpenseDateParser.class) LocalDate expenseDate) {
}
