package com.pinpop.support.infrastructure;

import com.pinpop.support.application.port.out.SupportStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Plain JDBC adapter. All statements join the bootstrap-owned transaction and one Auth pool. */
public final class JdbcSupportStore implements SupportStore {
    private final JdbcClient jdbc;
    public JdbcSupportStore(JdbcClient jdbc) { this.jdbc=jdbc; }
    private static final String TICKET="""
        SELECT t.*, t.diagnostics->>'platform' AS d_platform,t.diagnostics->>'appVersion' AS d_app,
            t.diagnostics->>'buildVersion' AS d_build,(t.diagnostics->>'osMajor')::integer AS d_os,t.diagnostics->>'screen' AS d_screen,
            r.body AS reply_body,r.published_at AS replied_at,r.actor_user_id AS reply_actor,
            o.state AS delivery_state,o.attempts,o.manual_attempts,o.last_failure,o.next_attempt_at,o.sent_at
        FROM pinpop.support_tickets t
        LEFT JOIN pinpop.support_replies r ON r.ticket_id=t.id
        JOIN pinpop.support_notification_outbox o ON o.ticket_id=t.id
        """;
    @Override public Instant now() {
        try { return jdbc.sql("SELECT date_trunc('milliseconds',clock_timestamp())").query(OffsetDateTime.class).single().toInstant();
        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public Optional<UUID> owner(UUID id) {
        try { return jdbc.sql("SELECT owner_user_id FROM pinpop.support_tickets WHERE id=:id").param("id",id).query(UUID.class).optional();
        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public Optional<Ticket> ticket(UUID id,UUID owner,boolean lock) {
        try {
        var q=jdbc.sql(TICKET+" WHERE t.id=:id"+(owner==null?"":" AND t.owner_user_id=:owner")+(lock?" FOR UPDATE OF t":"")).param("id",id);
        if(owner!=null) q.param("owner",owner); return q.query(this::ticketRow).optional();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public List<Ticket> tickets(UUID owner,Selection s) {
        try {
        var sql=new StringBuilder(TICKET).append(" WHERE t.expires_at>clock_timestamp()");
        if(owner!=null) sql.append(" AND t.owner_user_id=:owner");
        if(s.anchorAt()!=null) sql.append(" AND (t.received_at,t.id)<(:anchorAt,:anchorId)");
        if(s.category()!=null) sql.append(" AND t.category=:category");
        if(s.reviewState()!=null) sql.append(s.reviewState().equals("REVIEWED")?" AND t.reviewed_at IS NOT NULL":" AND t.reviewed_at IS NULL");
        if(s.replyState()!=null) sql.append(s.replyState().equals("REPLIED")?" AND r.ticket_id IS NOT NULL":" AND r.ticket_id IS NULL");
        if(s.number()!=null) sql.append(" AND t.ticket_number=:number");
        sql.append(" ORDER BY t.received_at DESC,t.id DESC LIMIT :size");
        var q=jdbc.sql(sql.toString()).param("size",s.size());
        if(owner!=null) q.param("owner",owner);
        if(s.anchorAt()!=null) q.param("anchorAt",time(s.anchorAt())).param("anchorId",s.anchorId());
        if(s.category()!=null) q.param("category",s.category()); if(s.number()!=null) q.param("number",s.number());
        return q.query(this::ticketRow).list();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public Optional<Receipt> receipt(UUID actor,String action,UUID target,String key) {
        try {
        return jdbc.sql("""
            SELECT * FROM pinpop.support_mutation_receipts
            WHERE actor_user_id=:actor AND action=:action AND target_id IS NOT DISTINCT FROM CAST(:target AS uuid) AND idempotency_key=:key
            """).param("actor",actor).param("action",action).param("target",target).param("key",key).query((r,n)->new Receipt(actor,action,target,key,
            r.getBytes("request_fingerprint"),at(r,"issued_at"),at(r,"expires_at"),r.getObject("ticket_id",UUID.class),r.getInt("response_status"),
            at(r,"result_timestamp"),r.getObject("result_event_id",UUID.class),r.getObject("result_attempt_number",Integer.class))).optional();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public void receipt(Receipt r) {
        try {
        jdbc.sql("""
            INSERT INTO pinpop.support_mutation_receipts(id,actor_user_id,action,target_id,idempotency_key,request_fingerprint,issued_at,expires_at,
                ticket_id,response_status,result_timestamp,result_event_id,result_attempt_number)
            VALUES(:id,:actor,:action,:target,:key,:hash,:issued,:expires,:ticket,:status,:at,:event,:attempt)
            """).param("id",UUID.randomUUID()).param("actor",r.actor()).param("action",r.action()).param("target",r.target()).param("key",r.key())
            .param("hash",r.fingerprint()).param("issued",time(r.issuedAt())).param("expires",time(r.expiresAt())).param("ticket",r.ticketId())
            .param("status",r.status()).param("at",time(r.timestamp())).param("event",r.eventId()).param("attempt",r.attemptNumber()).update();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public boolean maintenanceReady(Instant now) {
        try {
        return jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM pinpop.support_delivery_control WHERE singleton_id=1
                AND maintenance_heartbeat_at BETWEEN :recent AND :now AND last_successful_sweep_at BETWEEN :recent AND :now)
            AND NOT EXISTS(SELECT 1 FROM pinpop.support_tickets WHERE expires_at<:overdue)
            AND NOT EXISTS(SELECT 1 FROM pinpop.support_mutation_receipts WHERE expires_at<:overdue)
            AND NOT EXISTS(SELECT 1 FROM pinpop.announcement_audit_events WHERE expires_at<:overdue)
            AND NOT EXISTS(SELECT 1 FROM pinpop.auth_operator_capability_audit WHERE expires_at<:overdue)
            """).param("recent",time(now.minusSeconds(300))).param("now",time(now)).param("overdue",time(now.minusSeconds(86400))).query(Boolean.class).single();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public long acceptedSince(UUID owner,Instant since) {
        try {
        return jdbc.sql("SELECT count(*) FROM pinpop.support_tickets WHERE owner_user_id=:owner AND received_at>=:since")
            .param("owner",owner).param("since",time(since)).query(Long.class).single();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public boolean insertTicket(UUID id,String number,UUID owner,String category,String title,String body,Diagnostics d,Instant now) {
        try {
        // A random-number collision must not poison the surrounding transaction.
        return jdbc.sql("""
            INSERT INTO pinpop.support_tickets(id,ticket_number,owner_user_id,category,title,body,diagnostics,received_at,expires_at)
            VALUES(:id,:number,:owner,:category,:title,:body,
                CASE WHEN CAST(:platform AS text) IS NULL THEN NULL ELSE jsonb_build_object('platform',CAST(:platform AS text),
                    'appVersion',CAST(:app AS text),'buildVersion',CAST(:build AS text),'osMajor',CAST(:os AS integer),'screen',CAST(:screen AS text)) END,
                :now,:expires) ON CONFLICT(ticket_number) DO NOTHING
            """).param("id",id).param("number",number).param("owner",owner).param("category",category).param("title",title).param("body",body)
            .param("platform",d==null?null:d.platform()).param("app",d==null?null:d.appVersion()).param("build",d==null?null:d.buildVersion())
            .param("os",d==null?null:d.osMajor()).param("screen",d==null?null:d.screen()).param("now",time(now)).param("expires",time(now.plusSeconds(7776000))).update()==1;

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public void insertOutbox(UUID eventId,UUID ticket,Instant now) {
        try {
        jdbc.sql("INSERT INTO pinpop.support_notification_outbox(id,ticket_id,next_attempt_at) VALUES(:id,:ticket,:now)")
            .param("id",eventId).param("ticket",ticket).param("now",time(now)).update();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public void insertReply(UUID ticket,UUID actor,String body,Instant now) {
        try {
        jdbc.sql("INSERT INTO pinpop.support_replies(ticket_id,actor_user_id,body,published_at) VALUES(:ticket,:actor,:body,:now)")
            .param("ticket",ticket).param("actor",actor).param("body",body).param("now",time(now)).update();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public void acknowledge(UUID ticket,UUID actor,Instant now) {
        try {
        jdbc.sql("UPDATE pinpop.support_tickets SET reviewed_at=:now,reviewed_by=:actor WHERE id=:ticket AND reviewed_at IS NULL")
            .param("ticket",ticket).param("actor",actor).param("now",time(now)).update();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public void audit(UUID ticket,UUID actor,String action,Instant now) {
        try {
        jdbc.sql("INSERT INTO pinpop.support_audit_events(id,ticket_id,actor_user_id,action,occurred_at) VALUES(:id,:ticket,:actor,:action,:now)")
            .param("id",UUID.randomUUID()).param("ticket",ticket).param("actor",actor).param("action",action).param("now",time(now)).update();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public Outbox lockOutbox(UUID ticket) {
        try {
        return jdbc.sql("""
            SELECT o.*,c.cooldown_until,(SELECT count(*) FROM pinpop.support_audit_events a WHERE a.ticket_id=o.ticket_id AND a.action='RETRY_NOTIFICATION') AS requests
            FROM pinpop.support_notification_outbox o CROSS JOIN pinpop.support_delivery_control c
            WHERE o.ticket_id=:ticket AND c.singleton_id=1 FOR UPDATE OF o
            """).param("ticket",ticket).query((r,n)->new Outbox(r.getObject("id",UUID.class),r.getString("state"),r.getInt("attempts"),r.getInt("manual_attempts"),
            at(r,"last_attempt_at"),at(r,"cooldown_until"),r.getInt("requests"))).single();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public void enqueueRetry(UUID ticket,Instant now) {
        try {
        // Claim counters count real outbound attempts, not an operator's enqueue request.
        jdbc.sql("UPDATE pinpop.support_notification_outbox SET state='PENDING',next_attempt_at=:now WHERE ticket_id=:ticket AND state='FAILED'")
            .param("ticket",ticket).param("now",time(now)).update();

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    @Override public Swept sweep() {
        try {
        // The capability-audit grant is SELECT+DELETE, so it cannot use SELECT FOR UPDATE.
        // A SKIP LOCKED singleton lane serializes all sweeps before any child/parent locks.
        if(jdbc.sql("SELECT singleton_id FROM pinpop.support_delivery_control WHERE singleton_id=1 FOR UPDATE SKIP LOCKED").query(Integer.class).optional().isEmpty()) throw new PersistenceFailure();
        int tickets=deleteExpired("support_tickets","expires_at"), receipts=deleteExpired("support_mutation_receipts","expires_at");
        int announcements=deleteExpired("announcement_audit_events","expires_at"),capabilities=deleteCapabilityAudits();
        Instant now=now(); int changed=jdbc.sql("UPDATE pinpop.support_delivery_control SET maintenance_heartbeat_at=:now,last_successful_sweep_at=:now WHERE singleton_id=1")
            .param("now",time(now)).update();
        if(changed!=1) throw new IllegalStateException("support maintenance control unavailable");
        return new Swept(tickets,receipts,announcements,capabilities,now);

        } catch (SupportStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new SupportStore.PersistenceFailure(); }
    }
    private int deleteCapabilityAudits() {
        return jdbc.sql("WITH expired AS (SELECT id FROM pinpop.auth_operator_capability_audit WHERE expires_at<=clock_timestamp() ORDER BY expires_at,id LIMIT 100) DELETE FROM pinpop.auth_operator_capability_audit a USING expired e WHERE a.id=e.id").update();
    }
    private int deleteExpired(String table,String expiry) {
        // Both identifiers are private fixed call-site constants, never request input. Delete parent tickets only.
        return jdbc.sql("WITH expired AS (SELECT id FROM pinpop."+table+" WHERE "+expiry+"<=clock_timestamp() ORDER BY "+expiry+",id LIMIT 100 FOR UPDATE SKIP LOCKED) "
            +"DELETE FROM pinpop."+table+" t USING expired e WHERE t.id=e.id").update();
    }
    private Ticket ticketRow(ResultSet r,int n) throws SQLException {
        var d=r.getString("d_platform")==null?null:new Diagnostics(r.getString("d_platform"),r.getString("d_app"),r.getString("d_build"),r.getObject("d_os",Integer.class),r.getString("d_screen"));
        return new Ticket(r.getObject("id",UUID.class),r.getString("ticket_number"),r.getObject("owner_user_id",UUID.class),r.getString("category"),r.getString("title"),r.getString("body"),d,
            at(r,"received_at"),at(r,"expires_at"),at(r,"reviewed_at"),r.getObject("reviewed_by",UUID.class),r.getString("reply_body"),at(r,"replied_at"),r.getObject("reply_actor",UUID.class),
            r.getString("delivery_state"),r.getInt("attempts"),r.getInt("manual_attempts"),r.getString("last_failure"),at(r,"next_attempt_at"),at(r,"sent_at"));
    }
    private static Instant at(ResultSet r,String name) throws SQLException { Timestamp t=r.getTimestamp(name); return t==null?null:t.toInstant(); }
    private static OffsetDateTime time(Instant t) { return t==null?null:t.atOffset(ZoneOffset.UTC); }
}
