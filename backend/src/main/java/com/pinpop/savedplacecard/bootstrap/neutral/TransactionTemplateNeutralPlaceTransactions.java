package com.pinpop.savedplacecard.bootstrap.neutral;

import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import java.util.function.Supplier;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

public final class TransactionTemplateNeutralPlaceTransactions implements NeutralPlaceTransactions {
    private final PlatformTransactionManager manager;
    public TransactionTemplateNeutralPlaceTransactions(PlatformTransactionManager manager){this.manager=java.util.Objects.requireNonNull(manager);}
    @Override public <T>T write(long deadline,Supplier<T> work){return execute(deadline,work,false);}
    @Override public <T>T read(long deadline,Supplier<T> work){return execute(deadline,work,true);}
    private <T>T execute(long deadline,Supplier<T> work,boolean readOnly) {
        long remaining=deadline-System.nanoTime();if(remaining<=0)throw new NeutralPlacePersistenceStore.Rejected(NeutralPlacePersistenceStore.Code.UNAVAILABLE);
        var transaction=new TransactionTemplate(manager);transaction.setTimeout((int)Math.max(1,Math.min(readOnly?2:8,(remaining+999_999_999L)/1_000_000_000L)));
        transaction.setReadOnly(readOnly);if(readOnly)transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return java.util.Objects.requireNonNull(transaction.execute(status->{
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){@Override public void beforeCommit(boolean ignored){if(Thread.currentThread().isInterrupted()||deadline-System.nanoTime()<=0)throw new NeutralPlacePersistenceStore.Rejected(NeutralPlacePersistenceStore.Code.UNAVAILABLE);}});
            var result=work.get();if(deadline-System.nanoTime()<=0)throw new NeutralPlacePersistenceStore.Rejected(NeutralPlacePersistenceStore.Code.UNAVAILABLE);return result;}));
    }
}
