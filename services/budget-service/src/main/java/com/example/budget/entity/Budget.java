package com.example.budget.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

import com.example.budget.dto.CreateBudget;

@Entity
public class Budget {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID userId;

    @Enumerated(EnumType.STRING)
    private ExpenseCategory category;

    private String currency;

    private BigDecimal monthlyLimit;

    private BigDecimal spentAmount;

    private LocalDate budgetMonth;

    private Instant createdAt;

    protected Budget() {
    }

    public Budget(CreateBudget request) {
        this.userId = request.userId();
        this.category = request.category();
        this.currency = request.currency();
        this.monthlyLimit = request.monthlyLimit();
        this.spentAmount = BigDecimal.ZERO.setScale(2);
        this.budgetMonth = YearMonth.parse(request.budgetMonth()).atDay(1);
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public boolean applyExpense(BigDecimal amount) {
        var previous = spentAmount;
        spentAmount = spentAmount.add(amount);
        return previous.compareTo(monthlyLimit) <= 0 && spentAmount.compareTo(monthlyLimit) > 0;
    }

    public void updateLimit(BigDecimal limit) {
        monthlyLimit = limit;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public ExpenseCategory getCategory() {
        return category;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getMonthlyLimit() {
        return monthlyLimit;
    }

    public BigDecimal getSpentAmount() {
        return spentAmount;
    }

    public LocalDate getBudgetMonth() {
        return budgetMonth;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
