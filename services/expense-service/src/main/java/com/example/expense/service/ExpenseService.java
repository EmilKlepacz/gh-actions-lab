package com.example.expense.service;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.expense.dto.CreateExpense;
import com.example.expense.dto.ExpenseResponse;
import com.example.expense.entity.Expense;
import com.example.expense.repository.ExpenseRepository;

@Service
public class ExpenseService {
    private final ExpenseRepository repository;

    public ExpenseService(ExpenseRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public ExpenseResponse register(CreateExpense request) {
        return ExpenseResponse.from(repository.save(new Expense(request)));
    }

    public ExpenseResponse get(UUID id) {
        return repository.findById(id).map(ExpenseResponse::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Expense not found"));
    }

    public List<ExpenseResponse> history(UUID userId) {
        return repository.findByUserIdOrderByExpenseDateDescCreatedAtDescIdDesc(userId)
                .stream().map(ExpenseResponse::from).toList();
    }
}
