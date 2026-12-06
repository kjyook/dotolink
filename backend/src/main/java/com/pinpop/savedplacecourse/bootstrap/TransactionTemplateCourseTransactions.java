package com.pinpop.savedplacecourse.bootstrap;

import java.util.Objects;
import java.util.function.Supplier;
import com.pinpop.savedplacecourse.application.port.out.CourseTransactions;
import com.pinpop.savedplacecourse.infrastructure.CourseDatabaseFailures;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Same existing pool/manager; local DB statement/lock bounds and rollback before response. */
public final class TransactionTemplateCourseTransactions implements CourseTransactions {
    private final TransactionTemplate writes, reads;
    private final JdbcClient jdbc;
    public TransactionTemplateCourseTransactions(JdbcTransactionManager manager, JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc);
        writes = new TransactionTemplate(manager);
        writes.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED); writes.setTimeout(5);
        reads = new TransactionTemplate(manager);
        reads.setReadOnly(true); reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ); reads.setTimeout(2);
    }
    @Override public <T> T write(Supplier<T> work) { return execute(writes, work, true); }
    @Override public <T> T read(Supplier<T> work) { return execute(reads, work, false); }
    private <T> T execute(TransactionTemplate template, Supplier<T> work, boolean mutation) {
        try {
            return Objects.requireNonNull(template.execute(status -> {
                jdbc.sql(mutation ? "set local statement_timeout='5s'" : "set local statement_timeout='2s'").update();
                if (mutation) jdbc.sql("set local lock_timeout='1s'").update();
                return work.get();
            }));
        } catch (RuntimeException failure) { throw CourseDatabaseFailures.translate(failure); }
    }
}
