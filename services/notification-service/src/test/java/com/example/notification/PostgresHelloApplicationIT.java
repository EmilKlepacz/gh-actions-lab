package com.example.notification;

import org.junit.jupiter.api.Tag;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@Tag("postgres")
@ActiveProfiles(value = "postgres", inheritProfiles = false)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:tc:postgresql:17.12:///notification_db",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.username=test",
        "spring.datasource.password=test"
})
class PostgresHelloApplicationIT extends HelloApplicationIT {
}
