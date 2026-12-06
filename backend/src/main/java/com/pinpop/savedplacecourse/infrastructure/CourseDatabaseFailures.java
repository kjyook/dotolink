package com.pinpop.savedplacecourse.infrastructure;

import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import com.pinpop.savedplacecourse.application.port.out.CourseTransactions.Failure;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.TransactionSystemException;

/** Sanitized typed failure; no retry loop and no driver message reaches an HTTP problem. */
public final class CourseDatabaseFailures {
    private CourseDatabaseFailures() { }
    public static RuntimeException translate(RuntimeException failure) {
        if (failure instanceof Failure) return failure;
        boolean database = false, temporary = false;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            database |= cause instanceof DataAccessException || cause instanceof TransactionException || cause instanceof SQLException;
            temporary |= cause instanceof TransientDataAccessException || cause instanceof CannotCreateTransactionException
                    || cause instanceof TransactionTimedOutException || cause instanceof TransactionSystemException
                    || cause instanceof DataAccessResourceFailureException || cause instanceof RecoverableDataAccessException;
            if (cause instanceof SQLException sql) {
                Set<SQLException> sqlSeen = Collections.newSetFromMap(new IdentityHashMap<>());
                for (SQLException next = sql; next != null && sqlSeen.add(next); next = next.getNextException()) {
                    String state = next.getSQLState();
                    temporary |= state != null && (state.startsWith("08") || state.startsWith("40")
                            || state.equals("55P03") || state.equals("57014") || state.startsWith("57P") || state.equals("53300"));
                }
            }
        }
        return database ? new Failure(temporary ? Failure.Kind.TEMPORARILY_UNAVAILABLE : Failure.Kind.INTERNAL, failure) : failure;
    }
}
