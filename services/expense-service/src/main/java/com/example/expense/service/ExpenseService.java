package com.example.expense.service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.expense.dto.CreateExpense;
import com.example.expense.dto.ExpenseResponse;
import com.example.expense.entity.Expense;
import com.example.expense.entity.ExpenseCategory;
import com.example.expense.events.Outbox;
import com.example.expense.mapper.ExpenseMapper;
import com.example.expense.repository.ExpenseRepository;

@Service
@RequiredArgsConstructor
public class ExpenseService {
    private final ExpenseRepository repository;
    private final ExpenseMapper mapper;

    private final Outbox outbox;

    record ExpenseRegistered(UUID expenseId, UUID userId, String amount, String currency,
                             ExpenseCategory category, LocalDate expenseDate) {}

    @Transactional
    public ExpenseResponse register(CreateExpense request) {
        var expense = repository.save(new Expense(request));
        var payload = new ExpenseRegistered(expense.getId(), request.userId(), request.amount().toPlainString(),
                request.currency(), request.category(), request.expenseDate());
        String key = "%s:%s:%s:%s".formatted(request.userId(), request.category(), request.currency(),
                YearMonth.from(request.expenseDate()));
        outbox.append("expense.registered.v1", "ExpenseRegistered", key, UUID.randomUUID(), expense.getId(), payload);
        return mapper.toResponse(expense);
    }

    public ExpenseResponse get(UUID id) {
        return repository.findById(id).map(mapper::toResponse)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Expense not found"));
    }

    public List<ExpenseResponse> history(UUID userId) {
        return repository.findByUserIdOrderByExpenseDateDescCreatedAtDescIdDesc(userId)
                .stream().map(mapper::toResponse).toList();
    }
}
