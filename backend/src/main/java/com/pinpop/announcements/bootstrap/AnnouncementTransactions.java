package com.pinpop.announcements.bootstrap;
import com.pinpop.announcements.application.port.in.AnnouncementUseCases;
import com.pinpop.announcements.application.port.in.AnnouncementUseCases.*;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
public final class AnnouncementTransactions implements AnnouncementUseCases {
    private final AnnouncementUseCases delegate;private final TransactionTemplate tx;private final JdbcClient jdbc;private final JdbcTransactionManager manager;private final MeterRegistry metrics;
    public AnnouncementTransactions(AnnouncementUseCases delegate,JdbcTransactionManager manager,JdbcClient jdbc,MeterRegistry metrics) { this.delegate=delegate;this.jdbc=jdbc;this.manager=manager;this.metrics=metrics;tx=new TransactionTemplate(manager);tx.setTimeout(3); }
    private <T> T call(String action,Supplier<T> operation) {
        long start=System.nanoTime();String outcome="success";
        try { return tx.execute(ignored->{AnnouncementTransactionBudget.install(manager,jdbc);var result=operation.get();if(System.nanoTime()-start>5_000_000_000L) throw new Failure(Code.TEMPORARILY_UNAVAILABLE);return result;}); }
        catch(Failure f) { outcome=f.code().name();throw f; }
        catch(AuthSessionException f) { outcome="authentication";throw f; }
        catch(RuntimeException f) { outcome="unavailable";throw new Failure(Code.TEMPORARILY_UNAVAILABLE); }
        finally { if(metrics!=null) metrics.counter("pinpop.announcements.requests","action",action,"outcome",outcome).increment(); }
    }
    public Page<Summary> published(Query q) { return call("list",()->delegate.published(q)); }
    public Detail published(UUID id) { return call("detail",()->delegate.published(id)); }
    public Page<OperatorAnnouncement> operatorList(Actor a,Query q) { return call("operator_list",()->delegate.operatorList(a,q)); }
    public Mutation create(Actor a,Write r,Key k) { return call("create",()->delegate.create(a,r,k)); }
    public Mutation update(Actor a,UUID id,Update r,Key k) { return call("update",()->delegate.update(a,id,r,k)); }
}
