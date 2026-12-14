package com.example.testing;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs one service against isolated Kafka and PostgreSQL containers for recovery tests.
 * Keeps infrastructure alive across application restarts and exposes records, offsets and SQL state.
 */
public class RecoveryStack implements AutoCloseable {
    private final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.2")
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
    private final PostgreSQLContainer pg = new PostgreSQLContainer("postgres:17.12");
    private final Class<?> application;
    private ConfigurableApplicationContext context;
    public final JdbcTemplate db;

    public RecoveryStack(Class<?> application) {
        this.application = application;
        pg.start();
        kafka.start();
        db = new JdbcTemplate(new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()));
    }

    /** Restarts the application with consumers and the outbox publisher independently enabled or disabled. */
    public ConfigurableApplicationContext start(boolean listeners, boolean publisher) {
        stop();
        context = new SpringApplicationBuilder(application).run("--spring.profiles.active=postgres",
                "--spring.main.web-application-type=none", "--spring.datasource.url=" + pg.getJdbcUrl(),
                "--spring.datasource.username=" + pg.getUsername(), "--spring.datasource.password=" + pg.getPassword(),
                "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers(),
                "--spring.kafka.listener.auto-startup=" + listeners, "--outbox.enabled=" + publisher,
                "--outbox.poll-ms=100", "--spring.datasource.hikari.connection-timeout=1000");
        return context;
    }

    /** Stops only the application, preserving broker records and database contents for restart assertions. */
    public void stop() {
        if (context != null) {
            context.close();
            context = null;
        }
    }

    public void topic(String name) throws Exception {
        try (var admin = Admin.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(name, 1, (short) 1))).all().get(15, TimeUnit.SECONDS);
        }
    }

    public static void await(String label, BooleanSupplier predicate) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (!predicate.getAsBoolean()) {
            assertThat(System.nanoTime()).as(label).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    public void send(String topic, byte[] key, byte[] value) throws Exception {
        try (var producer = new KafkaProducer<>(KafkaTestUtils.producerProps(kafka.getBootstrapServers()),
                new ByteArraySerializer(), new ByteArraySerializer())) {
            producer.send(new ProducerRecord<>(topic, 0, key, value)).get(10, TimeUnit.SECONDS);
        }
    }

    public KafkaConsumer<byte[], byte[]> consumer(String group, String topic) {
        var props = KafkaTestUtils.consumerProps(kafka.getBootstrapServers(), group, false);
        var consumer = new KafkaConsumer<>(props, new ByteArrayDeserializer(), new ByteArrayDeserializer());
        consumer.assign(List.of(new TopicPartition(topic, 0)));
        return consumer;
    }

    public List<ConsumerRecord<byte[], byte[]>> read(String topic, int count) throws Exception {
        return readUntil(topic, rows -> rows.size() >= count);
    }

    public List<ConsumerRecord<byte[], byte[]>> readUntil(String topic,
            Predicate<List<ConsumerRecord<byte[], byte[]>>> complete) throws Exception {
        try (var observer = consumer(UUID.randomUUID().toString(), topic)) {
            var rows = new ArrayList<ConsumerRecord<byte[], byte[]>>();
            await(topic + " records", () -> {
                KafkaTestUtils.getRecords(observer, Duration.ofMillis(200)).forEach(rows::add);
                return complete.test(rows);
            });
            return rows;
        }
    }

    public long offset(String topic, String group) {
        var tp = new TopicPartition(topic, 0);
        try (var observer = consumer(group, topic)) {
            OffsetAndMetadata committed = observer.committed(java.util.Set.of(tp), Duration.ofSeconds(5)).get(tp);
            return committed == null ? 0 : committed.offset();
        }
    }

    /** Simulates a database outage or recovery; disabling access also terminates existing connections. */
    public void databaseAvailable(boolean available) {
        String url = pg.getJdbcUrl().replace("/" + pg.getDatabaseName(), "/postgres");
        var admin = new JdbcTemplate(new DriverManagerDataSource(url, pg.getUsername(), pg.getPassword()));
        admin.execute("ALTER DATABASE " + pg.getDatabaseName() + " ALLOW_CONNECTIONS " + available);
        if (!available) {
            admin.queryForList("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = ?", pg.getDatabaseName());
        }
    }

    public static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        try {
            stop();
        } finally {
            kafka.stop();
            pg.stop();
        }
    }
}
