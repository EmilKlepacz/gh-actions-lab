package com.example.testing;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import tools.jackson.databind.JsonNode;

import static com.example.testing.Spending.JSON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

record StackRecords(String broker) {
    String read(String topic, String key) {
        var config = Map.<String, Object>of("bootstrap.servers", broker,
                "group.id", UUID.randomUUID().toString(), "auto.offset.reset", "earliest");
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            return await().alias(topic + " key " + key).atMost(Spending.TIMEOUT).pollInSameThread().until(() -> {
                for (var record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        return record.value();
                    }
                }
                return null;
            }, value -> value != null);
        }
    }

    void send(String topic, String key, String value) throws Exception {
        try (var producer = new KafkaProducer<>(Map.of("bootstrap.servers", broker),
                new StringSerializer(), new StringSerializer())) {
            producer.send(new ProducerRecord<>(topic, key, value)).get(10, TimeUnit.SECONDS);
        }
    }

    JsonNode event(String topic, String key) throws Exception {
        String value = read(topic, key);
        var registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        var path = Path.of("../../contracts/events", topic + ".schema.json");
        var schema = registry.getSchema(JSON.readTree(Files.readString(path)));
        var event = JSON.readTree(value);
        assertThat(schema.validate(event, context -> context.executionConfig(c -> c.formatAssertionsEnabled(true))))
                .as(topic + " schema").isEmpty();
        return event;
    }
}
