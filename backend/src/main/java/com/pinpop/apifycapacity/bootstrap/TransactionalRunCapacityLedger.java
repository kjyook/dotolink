package com.pinpop.apifycapacity.bootstrap;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import com.pinpop.apifycapacity.application.port.out.RunCapacityLedger;
import org.springframework.transaction.support.TransactionTemplate;

/** Mechanism is bootstrap-owned. The delegate performs no provider work. */
final class TransactionalRunCapacityLedger implements RunCapacityLedger {
    private final RunCapacityLedger delegate;
    private final TransactionTemplate transactions;
    TransactionalRunCapacityLedger(RunCapacityLedger delegate, TransactionTemplate transactions) {
        this.delegate=delegate; this.transactions=transactions;
    }
    private <T> T tx(Supplier<T> work) { return transactions.execute(status -> work.get()); }
    @Override public Mode inspect() { return tx(delegate::inspect); }
    @Override public boolean addDemand(UUID id, UUID job, Instant deadline) { return tx(() -> delegate.addDemand(id,job,deadline)); }
    @Override public void removeDemand(UUID id) { tx(() -> { delegate.removeDemand(id); return null; }); }
    @Override public Reservation reserve(UUID id, UUID demand, UUID job, Instant deadline) { return tx(() -> delegate.reserve(id,demand,job,deadline)); }
    @Override public boolean arm(UUID id, UUID job, long fence, UUID lease) { return tx(() -> delegate.arm(id,job,fence,lease)); }
    @Override public boolean consume(UUID id, boolean worker) { return tx(() -> delegate.consume(id,worker)); }
    @Override public void cancelBeforeStart(UUID id) { tx(() -> { delegate.cancelBeforeStart(id); return null; }); }
    @Override public void finish(UUID id, boolean confirmed) { tx(() -> { delegate.finish(id,confirmed); return null; }); }
}
