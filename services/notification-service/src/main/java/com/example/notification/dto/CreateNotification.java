package com.example.notification.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import com.example.notification.entity.NotificationType;

public record CreateNotification(
        @NotNull UUID userId,
        @NotNull NotificationType type,
        @NotBlank @Size(max = 255) String message) {
}
