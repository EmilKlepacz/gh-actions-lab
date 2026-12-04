package com.example.budget.dto;

import java.util.UUID;

public record BudgetExceededNotification(
        UUID userId,
        String type,
        String message) {
}
