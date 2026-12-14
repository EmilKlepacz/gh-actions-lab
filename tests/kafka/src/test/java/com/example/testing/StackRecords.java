package com.example.testing;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import tools.jackson.databind.JsonNode;

import static com.example.testing.ServiceJvms.ROOT;
import static com.example.testing.Spending.JSON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Observes Kafka records and offsets, validates event schemas and republishes records to test retries and deduplication. */
record StackRecords(String broker) {
    static final String EXPENSE = "expense.registered.v1";
    static final String CROSSING = "budget.exceeded.v1";
    static final String GROUP = "budget-service-v1";

    List<ConsumerRecord<String, String>> matching(String topic, Predicate<JsonNode> matches, int count) {
        var props = KafkaTestUtils.consumerProps(broker, UUID.randomUUID().toString(), false);
        try (var consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            var partitions = consumer.partitionsFor(topic, Duration.ofSeconds(10)).stream()
                    .map(p -> new TopicPartition(topic, p.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            var results = new ArrayList<ConsumerRecord<String, String>>();
            await().alias(count + " matching records on " + topic).atMost(Spending.TIMEOUT).pollInSameThread().until(() -> {
                for (var record : KafkaTestUtils.getRecords(consumer, Duration.ofMillis(200))) {
                    if (matches.test(JSON.readTree(record.value()))) {
                        results.add(record);
                    }
                }
                return results.size() >= count;
            });
            return results;
        }
    }

    ConsumerRecord<String, String> expenseRecord(String id) {
        return matching(EXPENSE, e -> e.at("/payload/expenseId").asString().equals(id), 1).getFirst();
    }

    Map<TopicPartition, OffsetAndMetadata> offsets(String group) throws Exception {
        try (var admin = Admin.create(Map.of("bootstrap.servers", broker))) {
            return admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get(10, TimeUnit.SECONDS);
        }
    }

    long committed(String group, String topic, int partition) throws Exception {
        var offset = offsets(group).get(new TopicPartition(topic, partition));
        return offset == null ? 0 : offset.offset();
    }

    RecordMetadata publish(ConsumerRecord<String, String> source, String value) throws Exception {
        var props = KafkaTestUtils.producerProps(broker);
        props.put("acks", "all");
        try (var producer = new KafkaProducer<>(props, new StringSerializer(), new StringSerializer())) {
            return producer.send(new ProducerRecord<>(source.topic(), source.partition(), source.key(), value))
                    .get(10, TimeUnit.SECONDS);
        }
    }

    static JsonNode validate(ConsumerRecord<String, String> record) throws Exception {
        var registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        var path = ROOT.resolve("contracts/events/" + record.topic() + ".schema.json");
        var schema = registry.getSchema(JSON.readTree(Files.readString(path)));
        var event = JSON.readTree(record.value());
        assertThat(schema.validate(event, context -> context.executionConfig(c -> c.formatAssertionsEnabled(true))))
                .as(record.topic() + " schema").isEmpty();
        return event;
    }

    void assertRetry(String topic, Predicate<JsonNode> matches) {
        var copies = matching(topic, matches, 2);
        var first = copies.getFirst();
        var retry = copies.get(1);
        assertThat(retry.key()).isEqualTo(first.key());
        assertThat(retry.value()).isEqualTo(first.value());
        assertThat(retry.timestamp() - first.timestamp()).as("post-ack retry delay (ms)").isGreaterThanOrEqualTo(950);
    }
}
