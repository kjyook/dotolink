package com.pinpop.apifycapacity.bootstrap;

import java.time.Clock;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.apifycapacity.application.port.out.RunCapacityLedger;
import com.pinpop.apifycapacity.application.service.SharedRunCapacityService;
import com.pinpop.apifycapacity.domain.CapacityConfiguration;
import com.pinpop.apifycapacity.infrastructure.persistence.JdbcRunCapacityLedger;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

final class CapacityComposition {
    private CapacityComposition() { }
    static SharedRunCapacity compose(CapacityConfiguration settings, JdbcClient jdbc, JdbcTransactionManager manager) {
        if (jdbc == null || manager == null) {
            if (settings.enabled()) throw new IllegalStateException("shared Apify capacity requires a database");
            // No DB is not proof that an account has never been activated. Actual dispatch stays closed.
            return new SharedRunCapacityService(new UnavailableLedger(), Clock.systemUTC());
        }
        var transactions=new TransactionTemplate(manager);
        transactions.setTimeout(3);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var capacity=new SharedRunCapacityService(new TransactionalRunCapacityLedger(
                new JdbcRunCapacityLedger(jdbc, settings),transactions),Clock.systemUTC());
        if (settings.enabled() && capacity.mode()==SharedRunCapacity.Mode.CLOSED)
            throw new IllegalStateException("shared Apify capacity readiness rejected configuration");
        return capacity;
    }
    private static final class UnavailableLedger implements RunCapacityLedger {
        @Override public Mode inspect() { return Mode.CLOSED; }
        @Override public boolean addDemand(java.util.UUID id, java.util.UUID job, java.time.Instant deadline) { return false; }
        @Override public void removeDemand(java.util.UUID id) { }
        @Override public Reservation reserve(java.util.UUID id, java.util.UUID demand, java.util.UUID job, java.time.Instant deadline) { return Reservation.CLOSED; }
        @Override public boolean arm(java.util.UUID id, java.util.UUID job, long fence, java.util.UUID lease) { return false; }
        @Override public boolean consume(java.util.UUID id, boolean worker) { return false; }
        @Override public void cancelBeforeStart(java.util.UUID id) { }
        @Override public void finish(java.util.UUID id, boolean confirmed) { }
    }
}
