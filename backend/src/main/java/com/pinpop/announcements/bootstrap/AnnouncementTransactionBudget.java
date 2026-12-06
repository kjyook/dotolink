package com.pinpop.announcements.bootstrap;

import java.sql.SQLException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Local PostgreSQL deadlines plus a bounded socket, restored before returning to the shared pool. */
final class AnnouncementTransactionBudget {
    private AnnouncementTransactionBudget() {}
    static void install(JdbcTransactionManager manager,JdbcClient jdbc) {
        var connection=DataSourceUtils.getConnection(java.util.Objects.requireNonNull(manager.getDataSource()));
        try {
            int previous=connection.getNetworkTimeout();connection.setNetworkTimeout(Runnable::run,3000);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    try { if(!connection.isClosed()) connection.setNetworkTimeout(Runnable::run,previous); }
                    catch(SQLException ignored) { /* A broken connection is discarded by the pool. */ }
                }
            });
            jdbc.sql("SET LOCAL transaction_timeout='3s'").update();
            jdbc.sql("SET LOCAL statement_timeout='2s'").update();jdbc.sql("SET LOCAL lock_timeout='1s'").update();
        } catch(SQLException failure) { throw new IllegalStateException("database deadline unavailable"); }
    }
}
