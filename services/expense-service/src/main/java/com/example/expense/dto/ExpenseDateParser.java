package com.example.expense.dto;

import java.time.LocalDate;

import tools.jackson.databind.util.StdConverter;

/** The wire format is a calendar date with a four-digit year. */
public class ExpenseDateParser extends StdConverter<String, LocalDate> {
    @Override
    public LocalDate convert(String value) {
        if (value.length() != 10 || value.startsWith("0000")) {
            throw new IllegalArgumentException("Expected an expense date in YYYY-MM-DD format, year 0001 to 9999");
        }
        return LocalDate.parse(value);
    }
}
