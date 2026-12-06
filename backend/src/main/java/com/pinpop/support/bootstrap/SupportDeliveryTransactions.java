package com.pinpop.support.bootstrap;

import com.pinpop.support.application.port.out.SupportDeliveryStore;
import com.pinpop.support.infrastructure.JdbcSupportDeliveryStore;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class SupportDeliveryTransactions implements SupportDeliveryStore {
    private final JdbcClient jdbc;
    private final JdbcTransactionManager manager;
    private final TransactionTemplate tx;
    public SupportDeliveryTransactions(JdbcClient jdbc, JdbcTransactionManager manager) {
        this.jdbc=jdbc;this.manager=manager;tx=new TransactionTemplate(manager);tx.setTimeout(3);
    }
    @Override public <T> T transaction(Function<Session,T> work) {
        try { return tx.execute(ignored->{SupportTransactionBudget.install(manager,jdbc);return work.apply(new JdbcSupportDeliveryStore(jdbc));}); }
        catch (RuntimeException unavailable) { throw new Unavailable(); }
    }
}
