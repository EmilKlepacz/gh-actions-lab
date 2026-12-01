package com.example.budget.dto;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import com.example.budget.entity.ExpenseCategory;

public record CreateBudget(
        @NotNull UUID userId,
        @NotNull ExpenseCategory category,
        @NotNull @Pattern(regexp = "PLN") String currency,
        @NotNull @Positive @DecimalMax("99999999999999999.99") @Digits(integer = 17, fraction = 2) BigDecimal monthlyLimit,
        @NotNull @Pattern(regexp = MONTH_PATTERN) String budgetMonth) {
    public static final String MONTH_PATTERN = "(?!0000)[0-9]{4}-(0[1-9]|1[0-2])";
}
