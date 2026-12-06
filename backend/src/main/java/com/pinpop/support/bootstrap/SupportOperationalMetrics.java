package com.pinpop.support.bootstrap;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** A short-lived, identifier-free aggregate snapshot; no message, ticket or account labels. */
public final class SupportOperationalMetrics {
    private final JdbcClient jdbc;private final JdbcTransactionManager manager;private final TransactionTemplate tx;
    private volatile Snapshot cached=new Snapshot(0,Double.NaN,Double.NaN,Double.NaN,Double.NaN,Double.NaN);
    public SupportOperationalMetrics(JdbcClient jdbc,JdbcTransactionManager manager,MeterRegistry registry) {
        this.jdbc=jdbc;this.manager=manager;tx=new TransactionTemplate(manager);tx.setTimeout(3);
        if(registry!=null) {
            Gauge.builder("pinpop.support.unanswered",this,m->m.snapshot().unanswered()).register(registry);
            Gauge.builder("pinpop.support.unreviewed",this,m->m.snapshot().unreviewed()).register(registry);
            Gauge.builder("pinpop.support.delivery_failures",this,m->m.snapshot().deliveryFailures()).register(registry);
            Gauge.builder("pinpop.support.oldest_pending_seconds",this,m->m.snapshot().oldestPending()).register(registry);
            Gauge.builder("pinpop.support.cleanup_lag_seconds",this,m->m.snapshot().cleanupLag()).register(registry);
        }
    }
    private synchronized Snapshot snapshot() {
        long now=System.nanoTime();if(cached.at()!=0&&now-cached.at()<2_000_000_000L) return cached;
        try {
            cached=tx.execute(ignored->{
                SupportTransactionBudget.install(manager,jdbc);
                return jdbc.sql("""
                    WITH instant AS (SELECT clock_timestamp() n)
                    SELECT (SELECT count(*) FROM pinpop.support_tickets t WHERE t.expires_at>n AND NOT EXISTS(SELECT 1 FROM pinpop.support_replies r WHERE r.ticket_id=t.id)) AS unanswered,
                        (SELECT count(*) FROM pinpop.support_tickets WHERE expires_at>n AND reviewed_at IS NULL) AS unreviewed,
                        (SELECT count(*) FROM pinpop.support_notification_outbox o JOIN pinpop.support_tickets t ON t.id=o.ticket_id WHERE t.expires_at>n AND o.state='FAILED') AS delivery_failures,
                        (SELECT coalesce(greatest(0,extract(epoch FROM n-min(t.received_at))),0) FROM pinpop.support_tickets t JOIN pinpop.support_notification_outbox o ON o.ticket_id=t.id WHERE t.expires_at>n AND o.state IN ('PENDING','IN_FLIGHT')) AS oldest,
                        (SELECT coalesce(greatest(0,extract(epoch FROM n-min(expiry))),0) FROM (
                            SELECT expires_at AS expiry FROM pinpop.support_tickets UNION ALL SELECT expires_at FROM pinpop.support_mutation_receipts
                            UNION ALL SELECT expires_at FROM pinpop.announcement_audit_events UNION ALL SELECT expires_at FROM pinpop.auth_operator_capability_audit
                        ) expired WHERE expiry<=n) AS lag
                    FROM instant
                    """).query((r,i)->new Snapshot(now,r.getDouble("unanswered"),r.getDouble("unreviewed"),r.getDouble("oldest"),r.getDouble("lag"),r.getDouble("delivery_failures"))).single();
            });
        } catch(RuntimeException unavailable) { cached=new Snapshot(now,Double.NaN,Double.NaN,Double.NaN,Double.NaN,Double.NaN); }
        return cached;
    }
    private record Snapshot(long at,double unanswered,double unreviewed,double oldestPending,double cleanupLag,double deliveryFailures) {}
}
