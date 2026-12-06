package com.pinpop.myhome.bootstrap;

import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.port.out.MyHomeStore;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Owner lock, bootstrap, mutation and receipt share a READ COMMITTED transaction. */
public final class MyHomeTransactions implements MyHomeStorageUseCase {
    private final MyHomeStorageUseCase delegate;
    private final TransactionTemplate transaction;
    public MyHomeTransactions(MyHomeStorageUseCase delegate, JdbcTransactionManager manager) {
        this.delegate = delegate;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(3);
    }
    @Override public MyHomeModels.State getHome(UUID owner, MyHomeModels.CatalogContract contract) { return run(() -> delegate.getHome(owner, contract)); }
    @Override public MyHomeModels.State getDailyWeeklyHome(UUID owner, MyHomeModels.CatalogContract contract) { return run(() -> delegate.getDailyWeeklyHome(owner, contract)); }
    @Override public MyHomeModels.State getCurrentPeriodHome(UUID owner, MyHomeModels.CatalogContract contract) { return run(() -> delegate.getCurrentPeriodHome(owner, contract)); }
    @Override public MyHomeModels.Catalog getCatalog(UUID owner, MyHomeModels.CatalogContract contract) { return run(() -> delegate.getCatalog(owner, contract)); }
    @Override public Reply customize(MyHomeCommands.Customize command) { return run(() -> delegate.customize(command)); }
    private <T> T run(Supplier<T> action) {
        try { return transaction.execute(status -> action.get()); }
        catch (MyHomeStore.InactiveOwner inactive) { throw new MyHomeAccessUseCase.Denied(MyHomeAccessUseCase.Code.AUTH_ACCOUNT_DISABLED); }
        catch (MyHomeFailure failure) { throw failure; }
        catch (RuntimeException unavailable) { throw new MyHomeFailure(MyHomeFailure.Code.HOME_UNAVAILABLE, null, null); }
    }
}
