package com.example.expense.controller;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.expense.client.BudgetClient;
import com.example.expense.dto.CreateExpense;
import com.example.expense.dto.ExpenseResponse;
import com.example.expense.service.ExpenseService;

@RestController
public class ExpenseController {
    private final ExpenseService expenses;
    private final BudgetClient budgets;

    public ExpenseController(ExpenseService expenses, BudgetClient budgets) {
        this.expenses = expenses;
        this.budgets = budgets;
    }

    @PostMapping("/api/expenses")
    @ResponseStatus(HttpStatus.CREATED)
    public ExpenseResponse register(@Valid @RequestBody CreateExpense request) {
        var expense = expenses.register(request);
        budgets.send(expense);
        return expense;
    }

    @GetMapping("/api/expenses/{id}")
    public ExpenseResponse get(@PathVariable UUID id) {
        return expenses.get(id);
    }

    @GetMapping("/api/expenses")
    public List<ExpenseResponse> history(@RequestParam UUID userId) {
        return expenses.history(userId);
    }
}
