package com.example.kafka;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Command(name = "kafka-dlt", mixinStandardHelpOptions = true,
        description = "Inspect one dead-letter record or replay it to its original topic and partition.")
public class DltCommand implements Callable<Integer> {
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    enum Action { inspect, replay }

    @Parameters(index = "0", paramLabel = "inspect|replay")
    private Action action;
    @Parameters(index = "1", paramLabel = "SOURCE", description = "expense.registered.v1 or budget.exceeded.v1")
    private String source;
    @Parameters(index = "2", paramLabel = "DLT_PARTITION")
    private int partition;
    @Parameters(index = "3", paramLabel = "DLT_OFFSET")
    private long offset;
    @Option(names = "--bootstrap", defaultValue = "localhost:9092")
    private String bootstrap;
    @Option(names = "--repair", description = "Replay a corrected JSON envelope from this file.")
    private Path repair;

    public static void main(String[] args) {
        System.exit(new CommandLine(new DltCommand()).setExecutionExceptionHandler((ex, command, parsed) -> {
            command.getErr().println(ex.getMessage());
            return 1;
        }).execute(args));
    }

    @Override
    public Integer call() throws Exception {
        if (!List.of("expense.registered.v1", "budget.exceeded.v1").contains(source)) {
            throw new IllegalArgumentException("Unknown source topic: " + source);
        }
        if (partition < 0 || offset < 0) {
            throw new IllegalArgumentException("Partition and offset must be nonnegative");
        }
        var record = readSelectedRecord();
        var headers = new LinkedHashMap<String, String>();
        for (var header : record.headers()) {
            if (header.value() != null) {
                headers.put(header.key(), new String(header.value(), StandardCharsets.UTF_8));
            }
        }
        if (action == Action.inspect) {
            var inspection = JSON.createObjectNode();
            inspection.put("keyBase64", record.key() == null ? null : Base64.getEncoder().encodeToString(record.key()));
            inspection.set("headers", JSON.valueToTree(headers));
            inspection.put("value", record.value() == null ? null : new String(record.value(), StandardCharsets.UTF_8));
            System.out.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(inspection));
        } else {
            byte[] value = repair == null ? record.value() : Files.readAllBytes(repair);
            var event = validateReplay(source, headers, record.value(), value);
            try (var producer = new KafkaProducer<>(Map.of("bootstrap.servers", bootstrap, "acks", "all",
                    "enable.idempotence", true, "max.block.ms", 10000, "request.timeout.ms", 5000,
                    "delivery.timeout.ms", 10000), new ByteArraySerializer(), new ByteArraySerializer())) {
                var ack = producer.send(new ProducerRecord<>(source, partition, record.key(), value)).get(12, TimeUnit.SECONDS);
                System.out.printf("Published event=%s correlation=%s to %s[%d] offset=%d%n",
                        event.required("eventId").asString(), event.required("correlationId").asString(),
                        ack.topic(), ack.partition(), ack.offset());
            }
        }
        return 0;
    }

    private ConsumerRecord<byte[], byte[]> readSelectedRecord() {
        var location = new TopicPartition(source + ".DLT", partition);
        try (var consumer = new KafkaConsumer<>(Map.of("bootstrap.servers", bootstrap, "enable.auto.commit", false,
                "allow.auto.create.topics", false, "auto.offset.reset", "none", "max.poll.records", 1),
                new ByteArrayDeserializer(), new ByteArrayDeserializer())) {
            consumer.assign(List.of(location));
            consumer.seek(location, offset);
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            long remaining;
            while ((remaining = deadline - System.nanoTime()) > 0) {
                var records = consumer.poll(Duration.ofNanos(remaining)).records(location);
                if (!records.isEmpty()) {
                    if (records.getFirst().offset() == offset) {
                        return records.getFirst();
                    }
                    break;
                }
            }
        }
        throw new IllegalArgumentException("Selected DLT record is unavailable: " + location + " offset " + offset);
    }

    static JsonNode validateReplay(String source, Map<String, String> headers, byte[] original, byte[] value) throws Exception {
        if (value == null) {
            throw new IllegalArgumentException("Missing record value. Supply --repair with a valid envelope.");
        }
        var event = JSON.readTree(value);
        try (var schema = DltCommand.class.getResourceAsStream("/contracts/" + source + ".schema.json")) {
            var registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
            var errors = registry.getSchema(schema).validate(event, ctx -> ctx.executionConfig(c -> c.formatAssertionsEnabled(true)));
            if (!errors.isEmpty()) {
                throw new IllegalArgumentException("Invalid replay envelope: " + errors);
            }
        }
        for (String id : List.of("eventId", "correlationId")) {
            preserveId(id, headers.get(id), event.path(id));
        }
        if (original != null) {
            JsonNode originalEvent;
            try {
                originalEvent = JSON.readTree(original);
            } catch (JacksonException invalidJson) {
                return event; // Only the DLT headers can identify an unparseable envelope.
            }
            for (String id : List.of("expenseId", "triggeringExpenseId", "budgetId")) {
                preserveId(id, originalEvent.path("payload").path(id).asString(null), event.path("payload").path(id));
            }
        }
        return event;
    }

    private static void preserveId(String field, String original, JsonNode replacement) {
        if (original == null) {
            return;
        }
        // Headers or payloads from a rejected event can use compact, braced, or URN UUIDs.
        String hex = original.replaceFirst("^(?:urn:)?uuid:", "").replaceFirst("^\\{", "")
                .replaceFirst("\\}$", "").replace("-", "");
        if (hex.matches("(?i)[0-9a-f]{32}") && !hex.equalsIgnoreCase(replacement.asString("").replace("-", ""))) {
            throw new IllegalArgumentException("Repair must preserve the original " + field);
        }
    }
}
