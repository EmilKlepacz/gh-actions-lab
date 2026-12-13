package com.example.notification.events;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.stereotype.Component;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@Slf4j
@RequiredArgsConstructor
public class EventListener {
    private final ObjectMapper json;
    private final EventProcessor processor;
    private final KafkaTemplate<byte[], byte[]> kafka;
    private final MeterRegistry metrics;

    @Bean
    static DefaultErrorHandler retryHandler() {
        var handler = new DefaultErrorHandler(new FixedBackOff(1000, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.setClassifications(java.util.Map.of(), true);
        return handler;
    }

    @KafkaListener(topics = "budget.exceeded.v1")
    public void receive(ConsumerRecord<byte[], byte[]> record) {
        JsonNode root = null;
        try {
            if (record.value() == null) {
                throw new InvalidEvent("Missing record value");
            }
            root = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(record.value());
        } catch (JacksonException | InvalidEvent ex) {
            quarantine(record, null, "Invalid or missing JSON");
            return;
        }
        try {
            processor.apply(Incoming.parse(root));
        } catch (InvalidEvent ex) {
            quarantine(record, root, ex.getMessage());
        }
    }

    private void quarantine(ConsumerRecord<byte[], byte[]> source, JsonNode root, String reason) {
        var dlt = new ProducerRecord<>(source.topic() + ".DLT", source.partition(), source.key(), source.value());
        header(dlt, "source-topic", source.topic());
        header(dlt, "source-partition", Integer.toString(source.partition()));
        header(dlt, "source-offset", Long.toString(source.offset()));
        header(dlt, "error", reason);
        for (String id : new String[]{"eventId", "correlationId"}) {
            if (root != null && root.path(id).isString() && root.path(id).asString().length() <= 64) {
                header(dlt, id, root.path(id).asString());
            }
        }
        try {
            kafka.send(dlt).get(6, TimeUnit.SECONDS);
        } catch (Exception ex) {
            metrics.counter("events.dlt.failures").increment();
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("DLT publication failed", ex);
        }
        log.warn("Quarantined {} partition={} offset={} reason={}", source.topic(), source.partition(), source.offset(), reason);
    }

    private static void header(ProducerRecord<byte[], byte[]> record, String name, String value) {
        record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
