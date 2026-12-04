package com.example.budget.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import com.example.budget.entity.Budget;
import com.example.budget.entity.ExpenseCategory;

public interface BudgetRepository extends JpaRepository<Budget, UUID> {
    List<Budget> findByUserIdAndBudgetMonthOrderByCategory(UUID userId, LocalDate month);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Budget> findLockedByUserIdAndCategoryAndCurrencyAndBudgetMonth(
            UUID userId, ExpenseCategory category, String currency, LocalDate month);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Budget> findLockedById(UUID id);
}
