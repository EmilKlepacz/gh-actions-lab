package com.example.notification;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.example.notification.dto.CreateNotification;
import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationType;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationTest {
    @Test
    void preservesTheOriginalReadTime() {
        var notification = new Notification(new CreateNotification(UUID.randomUUID(),
                NotificationType.BUDGET_EXCEEDED, "Limit exceeded"));

        assertThat(notification.isRead()).isFalse();
        assertThat(notification.getReadAt()).isNull();
        notification.markRead();
        var firstRead = notification.getReadAt();
        assertThat(firstRead).isNotNull();
        notification.markRead();
        assertThat(notification.isRead()).isTrue();
        assertThat(notification.getReadAt()).isEqualTo(firstRead);
    }
}
