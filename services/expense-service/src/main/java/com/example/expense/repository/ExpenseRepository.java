package com.example.expense.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.expense.entity.Expense;

public interface ExpenseRepository extends JpaRepository<Expense, UUID> {
    List<Expense> findByUserIdOrderByExpenseDateDescCreatedAtDescIdDesc(UUID userId);
}
