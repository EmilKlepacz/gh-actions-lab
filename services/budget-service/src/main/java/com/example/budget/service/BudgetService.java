package com.example.budget.service;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.budget.dto.BudgetExceededNotification;
import com.example.budget.dto.BudgetResponse;
import com.example.budget.dto.CreateBudget;
import com.example.budget.dto.RegisteredExpense;
import com.example.budget.entity.Budget;
import com.example.budget.mapper.BudgetMapper;
import com.example.budget.repository.BudgetRepository;

@Service
@RequiredArgsConstructor
public class BudgetService {
    private static final BigDecimal MAX_SPENT = new BigDecimal("99999999999999999.99");

    private final BudgetRepository repository;
    private final BudgetMapper mapper;

    @Transactional
    public BudgetResponse create(CreateBudget request) {
        try {
            return mapper.toResponse(repository.saveAndFlush(new Budget(request)));
        } catch (DataIntegrityViolationException ex) {
            if (ex.getMostSpecificCause() instanceof SQLException sql && "23505".equals(sql.getSQLState())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Budget already exists", ex);
            }
            throw ex;
        }
    }

    public BudgetResponse get(UUID id) {
        return mapper.toResponse(repository.findById(id).orElseThrow(BudgetService::notFound));
    }

    public List<BudgetResponse> list(UUID userId, YearMonth month) {
        return repository.findByUserIdAndBudgetMonthOrderByCategory(userId, month.atDay(1))
                .stream().map(mapper::toResponse).toList();
    }

    @Transactional
    public BudgetResponse updateLimit(UUID id, BigDecimal limit) {
        var budget = repository.findLockedById(id).orElseThrow(BudgetService::notFound);
        budget.updateLimit(limit);
        return mapper.toResponse(budget);
    }

    @Transactional
    public Optional<BudgetExceededNotification> process(RegisteredExpense expense) {
        var match = repository.findLockedByUserIdAndCategoryAndCurrencyAndBudgetMonth(
                expense.userId(), expense.category(), expense.currency(), expense.expenseDate().withDayOfMonth(1));
        if (match.isEmpty()) {
            return Optional.empty();
        }
        var budget = match.get();
        if (budget.getSpentAmount().add(expense.amount()).compareTo(MAX_SPENT) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Accumulated spending exceeds the storage limit");
        }
        if (!budget.applyExpense(expense.amount())) {
            return Optional.empty();
        }
        String message = "%s budget for %s exceeded: spent %s %s against a limit of %s %s.".formatted(
                budget.getCategory(), YearMonth.from(budget.getBudgetMonth()), budget.getSpentAmount(),
                budget.getCurrency(), budget.getMonthlyLimit(), budget.getCurrency());
        return Optional.of(new BudgetExceededNotification(budget.getUserId(), "BUDGET_EXCEEDED", message));
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Budget not found");
    }
}
