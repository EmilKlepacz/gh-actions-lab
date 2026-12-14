package com.example.notification.events;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.notification.dto.CreateNotification;
import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationType;
import com.example.notification.repository.NotificationRepository;

@Service
@Slf4j
@RequiredArgsConstructor
public class EventProcessor {
    private final JdbcTemplate jdbc;
    private final MeterRegistry metrics;
    private final NotificationRepository notifications;

    @Transactional
    public void apply(Incoming event) {
        log.info("Processing event={} expense={} correlation={}", event.eventId(), event.triggeringExpenseId(), event.correlationId());
        int inserted = jdbc.update("""
                INSERT INTO event_inbox (consumer_name, event_id) VALUES ('notification-service-v1', ?) ON CONFLICT DO NOTHING
                """, event.eventId());
        if (inserted == 0) {
            metrics.counter("events.duplicates").increment();
            return;
        }
        String message = "%s budget for %s exceeded: spent %s %s against a limit of %s %s.".formatted(
                event.category(), event.budgetMonth(), event.spentAmount().toPlainString(), event.currency(),
                event.monthlyLimit().toPlainString(), event.currency());
        notifications.save(new Notification(new CreateNotification(event.userId(), NotificationType.BUDGET_EXCEEDED, message)));
    }
}
