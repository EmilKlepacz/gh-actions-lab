-- V1 rows have no owner. Preserve the originals for manual reconciliation.
ALTER TABLE budget RENAME TO budget_v1_archive;

CREATE TABLE budget (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    category VARCHAR(50) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    monthly_limit NUMERIC(19, 2) NOT NULL CHECK (monthly_limit > 0),
    spent_amount NUMERIC(19, 2) NOT NULL DEFAULT 0,
    budget_month DATE NOT NULL CHECK (EXTRACT(DAY FROM budget_month) = 1),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_budget_period UNIQUE (user_id, category, currency, budget_month)
);

CREATE INDEX ix_budget_history ON budget (user_id, budget_month);
