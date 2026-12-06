package com.pinpop.community.bootstrap;

import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.out.CommunityTransactions;
import java.util.function.Supplier;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Independent short READ COMMITTED transactions; unexpected failures become TEMPORARILY_UNAVAILABLE. */
final class CommunityJdbcTransactions implements CommunityTransactions {
    private final TransactionTemplate write;
    private final TransactionTemplate read;

    CommunityJdbcTransactions(JdbcTransactionManager manager, int timeoutSeconds) {
        write = template(manager, timeoutSeconds, false);
        read = template(manager, timeoutSeconds, true);
    }

    @Override public <T> T write(Supplier<T> work) { return run(write, work); }

    @Override public <T> T read(Supplier<T> work) { return run(read, work); }

    private static <T> T run(TransactionTemplate template, Supplier<T> work) {
        try { return template.execute(status -> work.get()); }
        catch (CommunityFailure expected) { throw expected; }
        catch (RuntimeException unavailable) { throw new CommunityFailure(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE); }
    }

    private static TransactionTemplate template(JdbcTransactionManager manager, int timeoutSeconds, boolean readOnly) {
        var template = new TransactionTemplate(manager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setTimeout(timeoutSeconds);
        template.setReadOnly(readOnly);
        return template;
    }
}
