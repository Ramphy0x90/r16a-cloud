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

    /**
     * Runs the action if the current transaction rolls back, including when the commit itself fails.
     * Not run when the outcome is unknown.
     *
     * @throws IllegalStateException if there is no transaction
     */
    public static void afterRollback(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    action.run();
                }
            }
        });
    }
}
