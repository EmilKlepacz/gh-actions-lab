package com.example.expense.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;

import com.example.expense.dto.ExpenseResponse;
import com.example.expense.entity.Expense;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ExpenseMapper {
    ExpenseResponse toResponse(Expense expense);
}
