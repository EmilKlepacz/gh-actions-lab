package com.example.budget.mapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

import com.example.budget.dto.BudgetResponse;
import com.example.budget.dto.BudgetStatus;
import com.example.budget.entity.Budget;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface BudgetMapper {
    @Mapping(target = "remainingAmount", source = "budget")
    @Mapping(target = "status", source = "budget")
    BudgetResponse toResponse(Budget budget);

    default YearMonth toYearMonth(LocalDate date) {
        return YearMonth.from(date);
    }

    default BigDecimal remainingAmount(Budget budget) {
        return budget.getMonthlyLimit().subtract(budget.getSpentAmount());
    }

    default BudgetStatus status(Budget budget) {
        return switch (budget.getSpentAmount().compareTo(budget.getMonthlyLimit())) {
            case -1 -> BudgetStatus.WITHIN_LIMIT;
            case 0 -> BudgetStatus.LIMIT_REACHED;
            default -> BudgetStatus.EXCEEDED;
        };
    }
}
