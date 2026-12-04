package com.example.expense;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.example.expense.client.BudgetClient;
import com.example.expense.controller.ExpenseController;
import com.example.expense.dto.CreateExpense;
import com.example.expense.dto.ExpenseResponse;
import com.example.expense.entity.ExpenseCategory;
import com.example.expense.service.ExpenseService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ExpenseTest {
    @Test
    void forwardsTheRegisteredExpenseAndReturnsIt() {
        var expenses = mock(ExpenseService.class);
        var budgets = mock(BudgetClient.class);
        var request = new CreateExpense(UUID.randomUUID(), BigDecimal.TEN, "PLN", ExpenseCategory.HOUSING,
                null, LocalDate.of(2026, 12, 1));
        var stored = new ExpenseResponse(UUID.randomUUID(), request.userId(), request.amount(), request.currency(),
                request.category(), null, request.expenseDate(), Instant.now());
        when(expenses.register(request)).thenReturn(stored);

        assertThat(new ExpenseController(expenses, budgets).register(request)).isEqualTo(stored);
        verify(budgets).send(stored);
    }
}
