package com.example.budget.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record UpdateLimit(
        @NotNull @Positive @DecimalMax("99999999999999999.99") @Digits(integer = 17, fraction = 2) BigDecimal monthlyLimit) {
}
