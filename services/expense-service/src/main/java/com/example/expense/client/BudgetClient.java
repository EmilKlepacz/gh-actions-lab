package com.example.expense.client;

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

import com.example.expense.dto.ExpenseResponse;

@Component
public class BudgetClient {
    private static final Logger log = LoggerFactory.getLogger(BudgetClient.class);
    private final RestClient client;

    public BudgetClient(@Value("${clients.budget-service.base-url}") String baseUrl,
            @Value("${clients.budget-service.read-timeout}") Duration readTimeout) {
        var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(transport);
        factory.setReadTimeout(readTimeout);
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public void send(ExpenseResponse request) {
        try {
            client.post().uri("/internal/budgets/expenses").contentType(MediaType.APPLICATION_JSON)
                    .body(request).retrieve().onStatus(status -> !status.is2xxSuccessful(), (req, res) -> {
                        throw new RestClientException("Budget Service returned " + res.getStatusCode());
                    }).toBodilessEntity();
        } catch (RestClientException ex) {
            log.warn("Budget Service call failed for expense {}", request.id(), ex);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Budget Service call failed", ex);
        }
    }
}
