package com.example.notification.controller;

import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.notification.dto.NotificationResponse;
import com.example.notification.service.NotificationService;

@RestController
@RequiredArgsConstructor
public class NotificationController {
    private final NotificationService notifications;

    @GetMapping("/api/notifications")
    public List<NotificationResponse> list(@RequestParam UUID userId, @RequestParam(defaultValue = "false") boolean unread) {
        return notifications.list(userId, unread);
    }

    @PatchMapping("/api/notifications/{id}/read")
    public NotificationResponse markRead(@PathVariable UUID id) {
        return notifications.markRead(id);
    }
}
