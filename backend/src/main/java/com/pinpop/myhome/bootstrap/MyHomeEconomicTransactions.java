package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.port.out.*;
import java.util.function.Supplier;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Separate committed journal prefix and business transaction on the existing pool. */
public final class MyHomeEconomicTransactions implements MyHomeUnitOfWork {
    private final TransactionTemplate transaction;
    public MyHomeEconomicTransactions(JdbcTransactionManager manager) {
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(3);
    }
    @Override public <T> T transaction(Supplier<T> action) {
        try { return transaction.execute(status -> action.get()); }
        catch (MyHomeStore.InactiveOwner inactive) { throw new MyHomeAccessUseCase.Denied(MyHomeAccessUseCase.Code.AUTH_ACCOUNT_DISABLED); }
        catch (MyHomeFailure failure) { throw failure; }
        catch (RuntimeException unavailable) { throw new MyHomeFailure(MyHomeFailure.Code.HOME_UNAVAILABLE, null, null); }
    }
}
