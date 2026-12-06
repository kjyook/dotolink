package com.pinpop.support.infrastructure;

import com.pinpop.support.application.port.out.SupportDeliveryStore.*;
import com.pinpop.support.application.port.out.SupportNotificationPort;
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

/** Joins bootstrap's transaction. Every lock is control -> parent -> outbox. */
public final class JdbcSupportDeliveryStore implements Session {
    private final JdbcClient jdbc;
    public JdbcSupportDeliveryStore(JdbcClient jdbc) { this.jdbc = jdbc; }
    @Override public Instant now() { return jdbc.sql("SELECT date_trunc('milliseconds',clock_timestamp())").query(OffsetDateTime.class).single().toInstant(); }
    @Override public Optional<Control> control() { return control(true); }
    @Override public Optional<Control> completionControl() { return control(false); }
    private Optional<Control> control(boolean skipLocked) {
        return jdbc.sql("SELECT lease_token,lease_until,cooldown_until FROM pinpop.support_delivery_control WHERE singleton_id=1 FOR UPDATE" + (skipLocked ? " SKIP LOCKED" : ""))
            .query((r,n) -> new Control(r.getObject("lease_token",UUID.class),at(r,"lease_until"),at(r,"cooldown_until"))).optional();
    }
    @Override public boolean takeControl(UUID token, Instant until) {
        return jdbc.sql("UPDATE pinpop.support_delivery_control SET lease_token=:token,lease_until=:until WHERE singleton_id=1 AND (lease_token=:token OR lease_until IS NULL OR lease_until<=clock_timestamp())")
            .param("token",token).param("until",time(until)).update()==1;
    }
    @Override public boolean renewControl(UUID token, Instant until) {
        return jdbc.sql("UPDATE pinpop.support_delivery_control SET lease_until=:until WHERE singleton_id=1 AND lease_token=:token AND lease_until>clock_timestamp()")
            .param("token",token).param("until",time(until)).update()==1;
    }
    @Override public void extendCooldown(Instant until) {
        jdbc.sql("UPDATE pinpop.support_delivery_control SET cooldown_until=greatest(cooldown_until,:until) WHERE singleton_id=1").param("until",time(until)).update();
    }
    @Override public List<Candidate> due(int maximum) {
        return jdbc.sql("""
            SELECT o.id,o.ticket_id FROM pinpop.support_notification_outbox o JOIN pinpop.support_tickets t ON t.id=o.ticket_id
            WHERE t.expires_at>clock_timestamp() AND ((o.state='PENDING' AND o.next_attempt_at<=clock_timestamp())
                OR (o.state='IN_FLIGHT' AND o.lease_until<=clock_timestamp()))
            ORDER BY coalesce(o.next_attempt_at,o.lease_until),o.id LIMIT :maximum
            """).param("maximum",Math.min(10,maximum)).query((r,n)->new Candidate(r.getObject("id",UUID.class),r.getObject("ticket_id",UUID.class))).list();
    }
    @Override public Optional<Row> lock(Candidate candidate) { return lock(candidate, true); }
    @Override public Optional<Row> completionRow(Candidate candidate) { return lock(candidate, false); }
    private Optional<Row> lock(Candidate candidate, boolean skipLocked) {
        var parent = jdbc.sql("""
            SELECT ticket_number,category,title,body,received_at,expires_at,diagnostics->>'platform' platform,
                diagnostics->>'appVersion' app,diagnostics->>'buildVersion' build
            FROM pinpop.support_tickets WHERE id=:ticket FOR UPDATE
            """ + (skipLocked ? " SKIP LOCKED" : "")).param("ticket",candidate.ticketId()).query((r,n)->new Parent(new SupportNotificationPort.Metadata(r.getString("ticket_number"),r.getString("category"),
                r.getString("platform"),r.getString("app"),r.getString("build"),at(r,"received_at"),r.getString("title"),r.getString("body")),at(r,"expires_at"))).optional();
        if (parent.isEmpty()) return Optional.empty();
        return jdbc.sql("""
            SELECT o.*,(SELECT count(*) FROM pinpop.support_audit_events a WHERE a.ticket_id=o.ticket_id AND a.action='RETRY_NOTIFICATION') requests
            FROM pinpop.support_notification_outbox o WHERE id=:event AND ticket_id=:ticket FOR UPDATE OF o
            """ + (skipLocked ? " SKIP LOCKED" : "")).param("event",candidate.eventId()).param("ticket",candidate.ticketId()).query((r,n)->new Row(candidate,parent.get().metadata(),parent.get().expires(),
                r.getString("state"),r.getInt("attempts"),r.getInt("manual_attempts"),r.getInt("requests"),at(r,"last_attempt_at"),at(r,"next_attempt_at"),
                r.getObject("lease_token",UUID.class),at(r,"lease_until"))).optional();
    }
    @Override public boolean claim(Row row, UUID global, UUID token, Instant until, boolean manual) {
        return jdbc.sql("""
            UPDATE pinpop.support_notification_outbox o SET state='IN_FLIGHT',attempts=attempts+1,manual_attempts=manual_attempts+:manual,
                last_attempt_at=date_trunc('milliseconds',clock_timestamp()),next_attempt_at=NULL,lease_token=:token,lease_until=:until,
                last_failure=CASE WHEN state='IN_FLIGHT' THEN 'LEASE_EXPIRED' ELSE last_failure END
            WHERE o.id=:event AND o.state=:state AND o.attempts=:attempts AND o.lease_token IS NOT DISTINCT FROM CAST(:oldToken AS uuid)
                AND EXISTS(SELECT 1 FROM pinpop.support_tickets t WHERE t.id=o.ticket_id AND t.expires_at>clock_timestamp())
                AND EXISTS(SELECT 1 FROM pinpop.support_delivery_control c WHERE singleton_id=1 AND c.lease_token=:global AND c.lease_until>clock_timestamp())
            """).param("manual",manual?1:0).param("token",token).param("until",time(until)).param("event",row.candidate().eventId()).param("state",row.state())
            .param("attempts",row.attempts()).param("oldToken",row.token()).param("global",global).update()==1;
    }
    @Override public boolean transition(Row row, UUID global, boolean liveLease, String state, SupportNotificationPort.Failure failure, Instant next, String message) {
        return jdbc.sql("""
            UPDATE pinpop.support_notification_outbox o SET state=:state,last_failure=:failure,next_attempt_at=:next,
                lease_token=NULL,lease_until=NULL,sent_at=CASE WHEN :state='SENT' THEN date_trunc('milliseconds',clock_timestamp()) ELSE NULL END,provider_message_id=:message
            WHERE o.id=:event AND o.state=:oldState AND o.attempts=:attempts AND o.lease_token IS NOT DISTINCT FROM CAST(:oldToken AS uuid)
                AND (:live=false OR o.lease_until>clock_timestamp())
                AND EXISTS(SELECT 1 FROM pinpop.support_tickets t WHERE t.id=o.ticket_id AND t.expires_at>clock_timestamp())
                AND EXISTS(SELECT 1 FROM pinpop.support_delivery_control c WHERE singleton_id=1 AND c.lease_token=:global AND c.lease_until>clock_timestamp())
            """).param("state",state).param("failure",failure==null?null:failure.name()).param("next",time(next)).param("message",message)
            .param("event",row.candidate().eventId()).param("oldState",row.state()).param("attempts",row.attempts()).param("oldToken",row.token())
            .param("live",liveLease).param("global",global).update()==1;
    }
    public boolean registered() {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM pinpop.support_delivery_control WHERE singleton_id=1 AND lease_token IS NOT NULL AND lease_until>clock_timestamp())").query(Boolean.class).single();
    }
    private record Parent(SupportNotificationPort.Metadata metadata, Instant expires) {}
    private static Instant at(ResultSet r,String name) throws SQLException { Timestamp t=r.getTimestamp(name);return t==null?null:t.toInstant(); }
    private static OffsetDateTime time(Instant t) { return t==null?null:t.atOffset(ZoneOffset.UTC); }
}
