package com.example.notification.service;

import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.notification.dto.CreateNotification;
import com.example.notification.dto.NotificationResponse;
import com.example.notification.entity.Notification;
import com.example.notification.mapper.NotificationMapper;
import com.example.notification.repository.NotificationRepository;

@Service
@RequiredArgsConstructor
public class NotificationService {
    private final NotificationRepository repository;
    private final NotificationMapper mapper;

    @Transactional
    public NotificationResponse create(CreateNotification request) {
        return mapper.toResponse(repository.save(new Notification(request)));
    }

    public List<NotificationResponse> list(UUID userId, boolean unread) {
        var notifications = unread ? repository.findByUserIdAndReadFalseOrderByCreatedAtDescIdDesc(userId)
                : repository.findByUserIdOrderByCreatedAtDescIdDesc(userId);
        return notifications.stream().map(mapper::toResponse).toList();
    }

    @Transactional
    public NotificationResponse markRead(UUID id) {
        var notification = repository.findLockedById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Notification not found"));
        notification.markRead();
        return mapper.toResponse(notification);
    }
}
