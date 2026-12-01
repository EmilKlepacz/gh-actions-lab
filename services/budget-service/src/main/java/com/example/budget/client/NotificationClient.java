package com.example.budget.client;

import java.net.http.HttpClient;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import com.example.budget.dto.BudgetExceededNotification;

@Component
public class NotificationClient {
    private static final Logger log = LoggerFactory.getLogger(NotificationClient.class);
    private final RestClient client;

    public NotificationClient(@Value("${clients.notification-service.base-url}") String baseUrl,
            @Value("${clients.notification-service.read-timeout}") Duration readTimeout) {
        var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(transport);
        factory.setReadTimeout(readTimeout);
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public void send(BudgetExceededNotification request) {
        try {
            client.post().uri("/internal/notifications").contentType(MediaType.APPLICATION_JSON)
                    .body(request).retrieve().onStatus(status -> !status.is2xxSuccessful(), (req, res) -> {
                        throw new RestClientException("Notification Service returned " + res.getStatusCode());
                    }).toBodilessEntity();
        } catch (RestClientException ex) {
            log.warn("Notification Service call failed for user {}", request.userId(), ex);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Notification Service call failed", ex);
        }
    }
}
