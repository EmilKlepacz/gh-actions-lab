package com.example.budget.service;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.budget.dto.BudgetResponse;
import com.example.budget.dto.CreateBudget;
import com.example.budget.entity.Budget;
import com.example.budget.mapper.BudgetMapper;
import com.example.budget.repository.BudgetRepository;

@Service
@RequiredArgsConstructor
public class BudgetService {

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

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Budget not found");
    }
}
