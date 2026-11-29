package com.example.ghactionslab;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class HelloService {
    private final JdbcTemplate jdbcTemplate;

    public HelloService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public String greeting() {
        return jdbcTemplate.queryForObject("SELECT message FROM greeting WHERE id = 1", String.class);
    }
}
