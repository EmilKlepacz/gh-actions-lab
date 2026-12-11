package com.example.notification.dto;

import java.time.Instant;
import java.util.UUID;

import com.example.notification.entity.NotificationType;

public record NotificationResponse(
        UUID id,
        UUID userId,
        NotificationType type,
        String message,
        boolean read,
        Instant readAt,
        Instant createdAt) {
}
