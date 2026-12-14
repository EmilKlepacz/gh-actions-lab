package com.example.testing;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static com.example.testing.Spending.JSON;
import static com.example.testing.StackRecords.CROSSING;
import static com.example.testing.StackRecords.EXPENSE;
import static com.example.testing.StackRecords.GROUP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Verifies stack recovery after outages, durable records and offsets, DLT replay, retries and host JVM access. */
class ComposeRecoveryIT {
    private static final String DLT_JAR = "tools/kafka-dlt/target/kafka-dlt.jar";
    private static final String BROKER = "localhost:9092";
    private final Spending api = new Spending("http://127.0.0.1:8081", "http://127.0.0.1:8082", "http://127.0.0.1:8083");
    private final StackRecords records = new StackRecords(BROKER);

    @Test
    void stackRecoversAndRemainsReachableFromHost(@TempDir Path temp) throws Exception {
        try (var project = new ComposeProject(temp)) {
            project.run("tools/kafka-dlt/mvnw", "-B", "-ntp", "-f", "tools/kafka-dlt/pom.xml", "verify");
            project.run("./scripts/run-kafka-local.sh");
            api.scenario();
            var account = api.account(1);

            project.compose("stop", "budget-service");
            String first = account.spend("5");
            var expense = records.expenseRecord(first);
            var envelope = StackRecords.validate(expense);
            assertThat(expense.key()).isEqualTo(account.user() + ":GROCERIES:PLN:2026-12");
            assertThat(records.committed(GROUP, EXPENSE, expense.partition())).isLessThanOrEqualTo(expense.offset());
            assertThat(project.compose("exec", "-T", "kafka", "/opt/kafka/bin/kafka-consumer-groups.sh",
                    "--bootstrap-server", "kafka:19092", "--describe", "--group", GROUP)).contains(EXPENSE);

            project.compose("start", "budget-service");
            Spending.ready(api.budget());
            account.total("5");
            account.notices(1);
            var crossing = records.matching(CROSSING, e -> e.at("/payload/triggeringExpenseId").asString().equals(first), 1)
                    .getFirst();
            assertThat(crossing.key()).isEqualTo(account.id());
            assertThat(StackRecords.validate(crossing).required("correlationId")).isEqualTo(envelope.required("correlationId"));

            account.limit(6);
            project.compose("stop", "notification-service");
            var second = records.expenseRecord(account.spend("5"));
            account.total("10");
            project.compose("start", "notification-service");
            Spending.ready(api.notification());
            account.notices(2);
            await().atMost(Spending.TIMEOUT).until(() -> records.committed(GROUP, EXPENSE, second.partition()) > second.offset());
            var offsets = records.offsets(GROUP);

            project.compose("stop", "kafka");
            String pending = account.spend("5");
            await().alias("unpublished expense").atMost(Spending.TIMEOUT).until(() -> pending(api.expense()) >= 1);
            project.compose("down");
            project.run("./scripts/run-kafka-local.sh", "--infra-only");
            assertThat(records.offsets(GROUP)).isEqualTo(offsets);
            var persisted = records.expenseRecord(first);
            assertThat(persisted.partition()).isEqualTo(expense.partition());
            assertThat(persisted.offset()).isEqualTo(expense.offset());
            assertThat(persisted.key()).isEqualTo(expense.key());
            assertThat(persisted.value()).isEqualTo(expense.value());

            project.compose("up", "-d", "expense-service", "budget-service", "notification-service");
            List.of(api.expense(), api.budget(), api.notification()).forEach(Spending::ready);
            account.total("15");
            account.notices(2);
            assertThat(Spending.get(api.expense() + "/api/expenses/" + pending).required("id").asString()).isEqualTo(pending);

            quarantineAndReplay(project, expense, temp);
            account.total("15");
            account.notices(2);
            forcePostAckRetries(project, account);
            project.run("./scripts/run-kafka-local.sh");
            account.total("20");
            account.notices(3);
            api.scenario();
            hostJvms(project, temp);
        }
    }

    private void quarantineAndReplay(ComposeProject project, ConsumerRecord<String, String> original, Path temp)
            throws Exception {
        var invalid = (ObjectNode) JSON.readTree(original.value());
        invalid.put("schemaVersion", 2);
        records.publish(original, invalid.toString());
        var dead = records.matching(EXPENSE + ".DLT", invalid::equals, 1).getFirst();
        assertThat(dead.partition()).isEqualTo(original.partition());
        String partition = String.valueOf(dead.partition());
        String offset = String.valueOf(dead.offset());
        var inspected = JSON.readTree(project.run("java", "-jar", DLT_JAR, "inspect", EXPENSE, partition, offset));
        assertThat(inspected.at("/headers/eventId")).isEqualTo(invalid.required("eventId"));
        var repair = Files.writeString(temp.resolve("repair.json"), original.value());
        String replay = project.run("java", "-jar", DLT_JAR, "replay", EXPENSE, partition, offset, "--repair",
                repair.toString());
        var position = java.util.regex.Pattern.compile("offset=(\\d+)$").matcher(replay);
        assertThat(position.find()).as("replay acknowledgement: %s", replay).isTrue();
        long replayOffset = Long.parseLong(position.group(1));
        await().alias("replay committed").atMost(Spending.TIMEOUT).until(() -> records.committed(GROUP, EXPENSE, original.partition()) > replayOffset);
    }

    private void forcePostAckRetries(ComposeProject project, Spending.Account account) throws Exception {
        account.limit(16);
        var databases = List.of("expense_db", "budget_db");
        for (String db : databases) {
            project.sql(db, "ALTER TABLE outbox_event ADD CONSTRAINT block_mark CHECK (published_at IS NULL) NOT VALID");
        }
        String id = account.spend("5");
        account.total("20");
        account.notices(3);
        records.assertRetry(EXPENSE, e -> e.at("/payload/expenseId").asString().equals(id));
        records.assertRetry(CROSSING, e -> e.at("/payload/triggeringExpenseId").asString().equals(id));
        for (String db : databases) {
            project.sql(db, "ALTER TABLE outbox_event DROP CONSTRAINT block_mark");
        }
        for (String url : List.of(api.expense(), api.budget())) {
            await().alias(url + " outbox drained").atMost(Spending.TIMEOUT).until(() -> pending(url) == 0);
        }
    }

    private static double pending(String service) throws Exception {
        return Spending.get(service + "/actuator/metrics/outbox.pending").required("measurements")
                .required(0).required("value").asDouble();
    }

    private static void hostJvms(ComposeProject project, Path temp) throws Exception {
        project.compose("stop", "expense-service", "budget-service", "notification-service");
        try (var services = new ServiceJvms(temp)) {
            var urls = new ArrayList<String>();
            for (String service : ServiceJvms.SERVICES) {
                Path jar = temp.resolve(service + ".jar");
                project.compose("cp", service + "-service:/app/app.jar", jar.toString());
                urls.add(services.start(service, jar, BROKER, "postgres", 8081 + urls.size(), project.hostDatabase(service)));
            }
            new Spending(urls.get(0), urls.get(1), urls.get(2)).scenario();
        }
    }
}
