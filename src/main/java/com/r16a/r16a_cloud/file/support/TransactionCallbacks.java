package com.r16a.r16a_cloud.file.support;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Ties work that cannot be rolled back, such as storage changes, to the outcome of the current transaction.
 */
public final class TransactionCallbacks {

    private TransactionCallbacks() {
    }

    /**
     * Runs the action after the current transaction commits, or now when there is none.
     */
    public static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
