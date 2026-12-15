package com.example.testing;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class KafkaSpendingIT {
    @AutoClose
    static final Network network = Network.newNetwork();

    @Container
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.2")
            .withNetwork(network).withListener("kafka:19092");

    @Container
    static final GenericContainer<?> expense = service("expense");
    @Container
    static final GenericContainer<?> budget = service("budget");
    @Container
    static final GenericContainer<?> notification = service("notification");

    private static GenericContainer<?> service(String name) {
        var jar = MountableFile.forHostPath("../../services/" + name + "-service/target/app.jar");
        return new GenericContainer<>("eclipse-temurin:21-jre-alpine")
                .withNetwork(network).dependsOn(kafka)
                .withCopyFileToContainer(jar, "/app.jar")
                .withCommand("java", "-Xmx256m", "-jar", "/app.jar")
                .withEnv("SPRING_PROFILES_ACTIVE", "h2")
                .withEnv("SPRING_KAFKA_BOOTSTRAP_SERVERS", "kafka:19092")
                .withExposedPorts(8080)
                .waitingFor(Wait.forHttp("/actuator/health").withStartupTimeout(Duration.ofMinutes(2)));
    }

    private static String url(GenericContainer<?> service) {
        return "http://" + service.getHost() + ":" + service.getMappedPort(8080);
    }

    @Test
    void expenseExceedsBudgetAndCreatesOneNotification() throws Exception {
        var api = new Spending(url(expense), url(budget), url(notification));
        var records = new StackRecords(kafka.getBootstrapServers());
        var account = api.account(100);
        String expenseId = account.spend("105");

        var registered = records.event("expense.registered.v1", account.user() + ":GROCERIES:PLN:2026-12");
        assertThat(registered.at("/payload/expenseId").asString()).isEqualTo(expenseId);

        account.total("105");
        var exceeded = records.event("budget.exceeded.v1", account.id());
        assertThat(exceeded.at("/payload/budgetId").asString()).isEqualTo(account.id());
        assertThat(exceeded.at("/payload/triggeringExpenseId").asString()).isEqualTo(expenseId);
        assertThat(exceeded.required("correlationId")).isEqualTo(registered.required("correlationId"));

        var notice = account.notices(1).required(0);
        assertThat(notice.required("type").asString()).isEqualTo("BUDGET_EXCEEDED");
        assertThat(notice.required("message").asString()).contains("105.00 PLN", "100.00 PLN");
    }

    @ParameterizedTest
    @ValueSource(strings = {"expense.registered.v1", "budget.exceeded.v1"})
    void malformedEventGoesToDeadLetterTopic(String topic) throws Exception {
        var records = new StackRecords(kafka.getBootstrapServers());
        String key = UUID.randomUUID().toString();
        records.send(topic, key, "invalid JSON");
        assertThat(records.read(topic + ".DLT", key)).isEqualTo("invalid JSON");
    }
}
