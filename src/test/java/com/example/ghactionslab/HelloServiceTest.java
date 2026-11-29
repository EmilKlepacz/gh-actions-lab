package com.example.ghactionslab;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HelloServiceTest {
    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private HelloService helloService;

    @Test
    void returnsTheGreetingStoredInPostgres() {
        when(jdbcTemplate.queryForObject("SELECT message FROM greeting WHERE id = 1", String.class))
                .thenReturn("Hello from the database!");

        assertThat(helloService.greeting()).isEqualTo("Hello from the database!");
        verify(jdbcTemplate).queryForObject("SELECT message FROM greeting WHERE id = 1", String.class);
    }
}
