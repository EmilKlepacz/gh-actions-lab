package com.example.notification;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.UUID;
import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import com.example.notification.dto.NotificationResponse;
import com.example.notification.events.EventProcessor;
import com.example.notification.events.Incoming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("h2")
@SpringBootTest(properties = {"outbox.enabled=false", "spring.kafka.listener.auto-startup=false"},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationIT {
    @Autowired
    private DataSource dataSource;

    @Autowired private EventProcessor processor;
    private RestClient api;
    private final UUID user = UUID.randomUUID();

    @BeforeEach
    void connect(@Value("${local.server.port}") int port) {
        api = RestClient.create("http://localhost:" + port);
    }

    @Test
    void preservesPopulatedV1AndV2TablesWhenUpgrading() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        var jdbc = new JdbcTemplate(dataSource);
        var config = Flyway.configure().dataSource(dataSource).schemas(schema);
        config.target("1").load().migrate();
        jdbc.update("INSERT INTO " + schema + ".notification (id, message) VALUES (?, 'Existing message')", user);
        config.target("2").load().migrate();

        assertThat(jdbc.queryForObject("SELECT message FROM " + schema + ".notification_v1_archive WHERE id = ?",
                String.class, user)).isEqualTo("Existing message");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".notification", Integer.class)).isZero();
        jdbc.update("""
                INSERT INTO %s.notification (id,user_id,type,message,is_read,read_at,created_at)
                VALUES (?, ?, 'BUDGET_EXCEEDED', 'Existing crossing', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """.formatted(schema), user, user);
        config.target("latest").load().migrate();
        assertThat(jdbc.queryForObject("SELECT message FROM " + schema + ".notification WHERE id = ?", String.class, user))
                .isEqualTo("Existing crossing");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".event_inbox", Integer.class)).isZero();
    }

    @Test
    void createsListsAndMarksReadOnlyOnce() {
        var event = crossing();
        processor.apply(event);
        var notification = list(user, true)[0];
        assertThat(notification.read()).isFalse();
        assertThat(notification.readAt()).isNull();
        assertThat(list(user, true)).containsExactly(notification);
        assertThat(list(UUID.randomUUID(), false)).isEmpty();

        var read = markRead(notification.id());
        assertThat(read.read()).isTrue();
        assertThat(read.readAt()).isNotNull();
        processor.apply(event);
        assertThat(markRead(notification.id()).readAt()).isEqualTo(read.readAt());
        assertThat(list(user, true)).isEmpty();
        assertThat(list(user, false)).containsExactly(read);
    }

    private Incoming crossing() {
        return new Incoming(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                user, UUID.randomUUID(), "GROCERIES", YearMonth.of(2026, 12),
                new BigDecimal("51.00"), new BigDecimal("50.00"), "PLN");
    }

    @Test
    void notificationFailureRollsBackAndCanBeRetried() {
        var event = crossing();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("ALTER TABLE notification ADD CONSTRAINT reject_user CHECK (user_id <> '" + user + "')");
        try {
            assertThatThrownBy(() -> processor.apply(event)).isInstanceOf(DataAccessException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM event_inbox WHERE event_id = ?", Integer.class, event.eventId())).isZero();
        } finally {
            jdbc.execute("ALTER TABLE notification DROP CONSTRAINT reject_user");
        }
        processor.apply(event);
        assertThat(list(user, false)).hasSize(1);
    }

    @Test
    void missingNotificationReturnsNotFound() {
        assertThatThrownBy(() -> markRead(UUID.randomUUID())).isInstanceOf(HttpClientErrorException.NotFound.class);
    }

    private NotificationResponse[] list(UUID userId, boolean unread) {
        return api.get().uri("/api/notifications?userId={u}&unread={r}", userId, unread)
                .retrieve().body(NotificationResponse[].class);
    }

    private NotificationResponse markRead(UUID id) {
        return api.patch().uri("/api/notifications/{id}/read", id).retrieve().body(NotificationResponse.class);
    }
    @Test
    void internalPostIsRetired() {
        assertThatThrownBy(() -> api.post().uri("/internal/notifications").body("{}").retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.NotFound.class);
    }
}
