package com.example.notification.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import com.example.notification.entity.Notification;

public interface NotificationRepository extends JpaRepository<Notification, UUID> {
    List<Notification> findByUserIdOrderByCreatedAtDescIdDesc(UUID userId);

    List<Notification> findByUserIdAndReadFalseOrderByCreatedAtDescIdDesc(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Notification> findLockedById(UUID id);
}
