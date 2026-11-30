package com.example.notification;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HelloControllerTest {
    @Test
    void returnsTheGreeting() {
        assertThat(new HelloController().hello()).isEqualTo("Hello from Notification Service");
    }
}
