package com.example.expense.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import com.example.expense.dto.CreateExpense;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Expense {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID userId;

    private BigDecimal amount;

    private String currency;

    @Enumerated(EnumType.STRING)
    private ExpenseCategory category;

    private String description;

    private LocalDate expenseDate;

    private Instant createdAt;

    public Expense(CreateExpense request) {
        this.userId = request.userId();
        this.amount = request.amount();
        this.currency = request.currency();
        this.category = request.category();
        this.description = request.description();
        this.expenseDate = request.expenseDate();
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
