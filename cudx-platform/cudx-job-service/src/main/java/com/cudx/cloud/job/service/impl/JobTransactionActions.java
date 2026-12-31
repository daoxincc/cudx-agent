package com.cudx.cloud.job.service.impl;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 确保调度器和外部告警只处理已提交的任务变更。 */
final class JobTransactionActions {

    private JobTransactionActions() {
    }

    /**
     * 事务提交后执行操作，无事务时直接执行。
     *
     * @param action 提交后的操作
     */
    static void afterCommit(Runnable action) {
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
