package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.port.out.*;
import java.util.function.Supplier;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Independent READ COMMITTED transactions; unexpected failures become PLAYGROUND_UNAVAILABLE. */
public final class PlaygroundTransactions implements MyHomeUnitOfWork {
    private final TransactionTemplate transaction;

    public PlaygroundTransactions(JdbcTransactionManager manager, int timeoutSeconds) {
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(timeoutSeconds);
    }

    @Override public <T> T transaction(Supplier<T> action) {
        try { return transaction.execute(status -> action.get()); }
        catch (MyHomeStore.InactiveOwner inactive) { throw new MyHomeAccessUseCase.Denied(MyHomeAccessUseCase.Code.AUTH_ACCOUNT_DISABLED); }
        catch (PlaygroundFailure | MyHomeFailure | MyHomeAccessUseCase.Denied expected) { throw expected; }
        catch (RuntimeException unavailable) { throw new PlaygroundFailure(PlaygroundFailure.Code.PLAYGROUND_UNAVAILABLE); }
    }
}
