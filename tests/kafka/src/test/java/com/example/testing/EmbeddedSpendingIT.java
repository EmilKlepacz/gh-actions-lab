package com.example.testing;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;

import static com.example.testing.ServiceJvms.ROOT;
import static com.example.testing.StackRecords.CROSSING;
import static com.example.testing.StackRecords.EXPENSE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Exercises packaged services with H2 and embedded Kafka, checking event contracts and duplicate handling. */
@EmbeddedKafka(partitions = 3, topics = {"expense.registered.v1", "expense.registered.v1.DLT",
        "budget.exceeded.v1", "budget.exceeded.v1.DLT"}, brokerProperties = "auto.create.topics.enable=false")
class EmbeddedSpendingIT {
    @Test
    void spendingThroughTheKraftBroker(EmbeddedKafkaBroker broker, @TempDir Path temp) throws Exception {
        try (var services = new ServiceJvms(temp)) {
            var urls = new ArrayList<String>();
            for (String name : ServiceJvms.SERVICES) {
                Path jar = ROOT.resolve("services/" + name + "-service/target/app.jar");
                urls.add(services.start(name, jar, broker.getBrokersAsString(), "h2", 0, Map.of()));
            }
            var account = new Spending(urls.get(0), urls.get(1), urls.get(2)).scenario();
            var notifications = account.notices();
            var records = new StackRecords(broker.getBrokersAsString());
            var crossings = records.matching(CROSSING, e -> e.at("/payload/budgetId").asString().equals(account.id()), 2);
            var crossing = crossings.getFirst();
            var event = StackRecords.validate(crossing);
            var expense = records.expenseRecord(event.at("/payload/triggeringExpenseId").asString());
            assertThat(expense.key()).isEqualTo(account.user() + ":GROCERIES:PLN:2026-12");
            assertThat(crossing.key()).isEqualTo(account.id());
            assertThat(StackRecords.validate(expense).required("correlationId")).isEqualTo(event.required("correlationId"));

            // Wait for both service groups to commit the duplicate before checking their durable effects.
            var expenseCopy = records.publish(expense, expense.value());
            var crossingCopy = records.publish(crossing, crossing.value());
            await().atMost(Spending.TIMEOUT).until(() ->
                    records.committed(StackRecords.GROUP, EXPENSE, expenseCopy.partition()) > expenseCopy.offset());
            await().atMost(Spending.TIMEOUT).until(() ->
                    records.committed("notification-service-v1", CROSSING, crossingCopy.partition()) > crossingCopy.offset());
            account.total("127.50");
            assertThat(account.notices().values()).containsExactlyInAnyOrderElementsOf(notifications.values());
        }
    }
}
