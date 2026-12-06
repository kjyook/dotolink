package com.pinpop.recommendation.bootstrap;
import com.pinpop.recommendation.application.port.out.RecommendationTransactions;
import java.util.function.Supplier;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
public final class RecommendationTransactionsAdapter implements RecommendationTransactions {
    private final TransactionTemplate read,write;
    public RecommendationTransactionsAdapter(JdbcTransactionManager manager){
        read=new TransactionTemplate(manager);read.setReadOnly(true);read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);read.setTimeout(3);
        write=new TransactionTemplate(manager);write.setTimeout(3);
    }
    @Override public <T>T read(Supplier<T> action){return read.execute(status->action.get());}
    @Override public <T>T write(Supplier<T> action){return write.execute(status->action.get());}
}
