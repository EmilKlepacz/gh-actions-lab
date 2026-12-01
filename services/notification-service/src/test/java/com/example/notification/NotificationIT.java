package com.example.notification;

import java.util.UUID;
import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import com.example.notification.dto.NotificationResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("h2")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationIT {
    @Autowired
    private DataSource dataSource;

    private RestClient api;
    private final UUID user = UUID.randomUUID();

    @BeforeEach
    void connect(@Value("${local.server.port}") int port) {
        api = RestClient.create("http://localhost:" + port);
    }

    @Test
    void preservesPopulatedV1TableWhenUpgrading() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        var jdbc = new JdbcTemplate(dataSource);
        var config = Flyway.configure().dataSource(dataSource).schemas(schema);
        config.target("1").load().migrate();
        jdbc.update("INSERT INTO " + schema + ".notification (id, message) VALUES (?, 'Existing message')", user);
        config.target("latest").load().migrate();

        assertThat(jdbc.queryForObject("SELECT message FROM " + schema + ".notification_v1_archive WHERE id = ?",
                String.class, user)).isEqualTo("Existing message");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".notification", Integer.class)).isZero();
    }

    @Test
    void createsListsAndMarksReadOnlyOnce() {
        var created = api.post().uri("/internal/notifications").contentType(MediaType.APPLICATION_JSON).body("""
                {"userId":"%s","type":"BUDGET_EXCEEDED","message":"Groceries budget exceeded"}
                """.formatted(user)).retrieve().toEntity(NotificationResponse.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        var notification = created.getBody();
        assertThat(notification.read()).isFalse();
        assertThat(notification.readAt()).isNull();
        assertThat(list(user, true)).containsExactly(notification);
        assertThat(list(UUID.randomUUID(), false)).isEmpty();

        var read = markRead(notification.id());
        assertThat(read.read()).isTrue();
        assertThat(read.readAt()).isNotNull();
        assertThat(markRead(notification.id()).readAt()).isEqualTo(read.readAt());
        assertThat(list(user, true)).isEmpty();
        assertThat(list(user, false)).containsExactly(read);
    }

    @Test
    void rejectsInvalidTypeAndBlankOrOversizedMessages() {
        for (String fields : new String[]{
                "\"type\":0, \"message\":\"Over limit\"",
                "\"type\":\"BUDGET_EXCEEDED\", \"message\":\" \"",
                "\"type\":\"BUDGET_EXCEEDED\", \"message\":\"%s\"".formatted("x".repeat(256))
        }) {
            var body = "{\"userId\":\"" + user + "\"," + fields + "}";
            assertThatThrownBy(() -> api.post().uri("/internal/notifications").contentType(MediaType.APPLICATION_JSON)
                    .body(body).retrieve().toBodilessEntity()).isInstanceOf(HttpClientErrorException.BadRequest.class);
        }
        assertThat(list(user, false)).isEmpty();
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
}
