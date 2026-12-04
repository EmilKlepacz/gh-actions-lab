package com.example.budget.controller;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.budget.client.NotificationClient;
import com.example.budget.dto.BudgetResponse;
import com.example.budget.dto.CreateBudget;
import com.example.budget.dto.RegisteredExpense;
import com.example.budget.dto.UpdateLimit;
import com.example.budget.service.BudgetService;

@RestController
public class BudgetController {
    private final BudgetService budgets;
    private final NotificationClient notifications;

    public BudgetController(BudgetService budgets, NotificationClient notifications) {
        this.budgets = budgets;
        this.notifications = notifications;
    }

    @PostMapping("/api/budgets")
    @ResponseStatus(HttpStatus.CREATED)
    public BudgetResponse create(@Valid @RequestBody CreateBudget request) {
        return budgets.create(request);
    }

    @GetMapping("/api/budgets/{id}")
    public BudgetResponse get(@PathVariable UUID id) {
        return budgets.get(id);
    }

    @GetMapping("/api/budgets")
    public List<BudgetResponse> list(@RequestParam UUID userId,
                                     @RequestParam @Pattern(regexp = CreateBudget.MONTH_PATTERN) String month) {
        return budgets.list(userId, YearMonth.parse(month));
    }

    @PatchMapping("/api/budgets/{id}/limit")
    public BudgetResponse updateLimit(@PathVariable UUID id, @Valid @RequestBody UpdateLimit request) {
        return budgets.updateLimit(id, request.monthlyLimit());
    }

    @PostMapping("/internal/budgets/expenses")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void process(@Valid @RequestBody RegisteredExpense expense) {
        budgets.process(expense).ifPresent(notifications::send);
    }
}
