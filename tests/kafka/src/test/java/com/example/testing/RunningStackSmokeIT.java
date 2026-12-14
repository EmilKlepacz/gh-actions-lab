package com.example.testing;

import org.junit.jupiter.api.Test;

/** Checks spending and notifications over HTTP against an already-running stack with configurable URLs. */
class RunningStackSmokeIT {
    @Test
    void spendingCrossesTheBudgetTwice() throws Exception {
        new Spending(url("EXPENSE_URL", 8081), url("BUDGET_URL", 8082), url("NOTIFICATION_URL", 8083)).scenario();
    }

    private static String url(String variable, int port) {
        return System.getenv().getOrDefault(variable, "http://localhost:" + port);
    }
}
