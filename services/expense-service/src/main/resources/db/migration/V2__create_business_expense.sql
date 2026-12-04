-- V1 rows have no owner. Preserve the originals for manual reconciliation.
ALTER TABLE expense RENAME TO expense_v1_archive;

CREATE TABLE expense (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    amount NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    currency VARCHAR(3) NOT NULL,
    category VARCHAR(50) NOT NULL,
    description VARCHAR(255),
    expense_date DATE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX ix_expense_history ON expense (user_id, expense_date);
