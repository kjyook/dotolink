package com.pinpop.support.bootstrap;

import com.pinpop.support.application.port.in.SupportUseCases;
import com.pinpop.support.application.port.in.SupportUseCases.*;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Transaction and observability mechanisms remain outside the JDK-only use case. */
public final class SupportTransactions implements SupportUseCases {
    private final SupportUseCases delegate;private final TransactionTemplate tx;private final JdbcClient jdbc;private final JdbcTransactionManager manager;private final MeterRegistry metrics;
    public SupportTransactions(SupportUseCases delegate,JdbcTransactionManager manager,JdbcClient jdbc,MeterRegistry metrics) {
        this.delegate=delegate;this.jdbc=jdbc;this.manager=manager;this.metrics=metrics;this.tx=new TransactionTemplate(manager);this.tx.setTimeout(3);
    }
    private <T> T call(String action,Supplier<T> operation) {
        long start=System.nanoTime();String outcome="success";
        try {
            return tx.execute(ignored->{
                SupportTransactionBudget.install(manager,jdbc);
                T result=operation.get();if(System.nanoTime()-start>5_000_000_000L) throw new Failure(Code.TEMPORARILY_UNAVAILABLE);return result;
            });
        } catch(Failure f) { outcome=f.code().name();throw f; }
        catch(AuthSessionException f) { outcome="authentication";throw f; }
        catch(RuntimeException f) { outcome="unavailable";throw new Failure(Code.TEMPORARILY_UNAVAILABLE); }
        finally { if(metrics!=null) metrics.counter("pinpop.support.requests","action",action,"outcome",outcome).increment(); }
    }
    @Override public TicketReceipt create(Actor a,Create r,Key k) { return call("create",()->delegate.create(a,r,k)); }
    @Override public Page<TicketSummary> ownerTickets(Actor a,Query q) { return call("owner_list",()->delegate.ownerTickets(a,q)); }
    @Override public TicketDetail ownerTicket(Actor a,UUID id) { return call("owner_detail",()->delegate.ownerTicket(a,id)); }
    @Override public List<String> operatorCapabilities(Actor a) { return call("capabilities",()->delegate.operatorCapabilities(a)); }
    @Override public Page<OperatorTicketSummary> operatorTickets(Actor a,Query q) { return call("operator_list",()->delegate.operatorTickets(a,q)); }
    @Override public OperatorTicketDetail operatorTicket(Actor a,UUID id) { return call("operator_detail",()->delegate.operatorTicket(a,id)); }
    @Override public Reply publishReply(Actor a,UUID id,ReplyWrite r,Key k) { return call("reply",()->delegate.publishReply(a,id,r,k)); }
    @Override public Acknowledgement acknowledge(Actor a,UUID id,Key k) { return call("acknowledge",()->delegate.acknowledge(a,id,k)); }
    @Override public NotificationRetry retryNotification(Actor a,UUID id,Key k) { return call("retry",()->delegate.retryNotification(a,id,k)); }
}
