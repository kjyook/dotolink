package com.pinpop.announcements.infrastructure;

import com.pinpop.announcements.application.port.out.AnnouncementStore;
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

public final class JdbcAnnouncementStore implements AnnouncementStore {
    private final JdbcClient jdbc;
    public JdbcAnnouncementStore(JdbcClient jdbc) { this.jdbc=jdbc; }
    @Override public Instant now() {
        try { return jdbc.sql("SELECT date_trunc('milliseconds',clock_timestamp())").query(OffsetDateTime.class).single().toInstant();
        } catch (AnnouncementStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new AnnouncementStore.PersistenceFailure(); }
    }
    @Override public Optional<Row> find(UUID id,boolean publishedOnly,boolean lock) {
        try {
        return jdbc.sql("SELECT * FROM pinpop.announcements WHERE id=:id"+(publishedOnly?" AND status='PUBLISHED'":"")+(lock?" FOR UPDATE":""))
            .param("id",id).query(this::row).optional();

        } catch (AnnouncementStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new AnnouncementStore.PersistenceFailure(); }
    }
    @Override public List<Row> list(boolean publishedOnly,Selection s) {
        try {
        var sql=new StringBuilder("SELECT * FROM pinpop.announcements WHERE true");
        if(publishedOnly) sql.append(" AND status='PUBLISHED'"); else if(s.status()!=null) sql.append(" AND status=:status");
        if(s.anchorAt()!=null) sql.append(publishedOnly?" AND (pinned,published_at,id)<(:pinned,:at,:id)":" AND (updated_at,id)<(:at,:id)");
        sql.append(publishedOnly?" ORDER BY pinned DESC,published_at DESC,id DESC":" ORDER BY updated_at DESC,id DESC").append(" LIMIT :size");
        var q=jdbc.sql(sql.toString()).param("size",s.size());
        if(!publishedOnly&&s.status()!=null) q.param("status",s.status());
        if(s.anchorAt()!=null) { q.param("at",time(s.anchorAt())).param("id",s.anchorId());if(publishedOnly) q.param("pinned",s.pinned()); }
        return q.query(this::row).list();

        } catch (AnnouncementStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new AnnouncementStore.PersistenceFailure(); }
    }
    @Override public void insert(Row r,UUID actor) {
        try {
        values(jdbc.sql("""
            INSERT INTO pinpop.announcements(id,category,title,body,pinned,status,revision,published_at,created_at,updated_at,created_by,updated_by)
            VALUES(:id,:category,:title,:body,:pinned,:status,:revision,:published,:created,:updated,:actor,:actor)
            """),r,actor).update();

        } catch (AnnouncementStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new AnnouncementStore.PersistenceFailure(); }
    }
    @Override public void update(Row r,UUID actor) {
        try {
        values(jdbc.sql("""
            UPDATE pinpop.announcements SET category=:category,title=:title,body=:body,pinned=:pinned,status=:status,
                revision=:revision,published_at=:published,created_at=:created,updated_at=:updated,updated_by=:actor WHERE id=:id
            """),r,actor).update();

        } catch (AnnouncementStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new AnnouncementStore.PersistenceFailure(); }
    }
    private JdbcClient.StatementSpec values(JdbcClient.StatementSpec q,Row r,UUID actor) {
        return q.param("id",r.id()).param("category",r.category()).param("title",r.title()).param("body",r.body()).param("pinned",r.pinned()).param("status",r.status())
            .param("revision",r.revision()).param("published",time(r.publishedAt())).param("created",time(r.createdAt())).param("updated",time(r.updatedAt())).param("actor",actor);
    }
    @Override public Optional<Receipt> receipt(UUID actor,String action,UUID target,String key) {
        try {
        return jdbc.sql("SELECT * FROM pinpop.support_mutation_receipts WHERE actor_user_id=:actor AND action=:action AND target_id IS NOT DISTINCT FROM CAST(:target AS uuid) AND idempotency_key=:key")
            .param("actor",actor).param("action",action).param("target",target).param("key",key).query((r,n)->new Receipt(actor,action,target,key,r.getBytes("request_fingerprint"),at(r,"issued_at"),at(r,"expires_at"),r.getObject("announcement_id",UUID.class),r.getLong("result_revision"))).optional();

        } catch (AnnouncementStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new AnnouncementStore.PersistenceFailure(); }
    }
    @Override public void receipt(Receipt r) {
        try {
        jdbc.sql("""
            INSERT INTO pinpop.support_mutation_receipts(id,actor_user_id,action,target_id,idempotency_key,request_fingerprint,issued_at,expires_at,announcement_id,response_status,result_revision)
            VALUES(:id,:actor,:action,:target,:key,:hash,:issued,:expires,:announcement,:status,:revision)
            """).param("id",UUID.randomUUID()).param("actor",r.actor()).param("action",r.action()).param("target",r.target()).param("key",r.key()).param("hash",r.fingerprint())
            .param("issued",time(r.issuedAt())).param("expires",time(r.expiresAt())).param("announcement",r.announcement()).param("status",r.action().equals("CREATE_ANNOUNCEMENT")?201:200).param("revision",r.revision()).update();

        } catch (AnnouncementStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new AnnouncementStore.PersistenceFailure(); }
    }
    @Override public void audit(UUID id,UUID actor,String action,long revision,Instant now) {
        try {
        jdbc.sql("INSERT INTO pinpop.announcement_audit_events(id,announcement_id,actor_user_id,action,revision,occurred_at,expires_at) VALUES(:id,:announcement,:actor,:action,:revision,:now,:expires)")
            .param("id",UUID.randomUUID()).param("announcement",id).param("actor",actor).param("action",action).param("revision",revision).param("now",time(now)).param("expires",time(now.plusSeconds(7776000))).update();

        } catch (AnnouncementStore.PersistenceFailure f) { throw f; } catch (RuntimeException f) { throw new AnnouncementStore.PersistenceFailure(); }
    }
    private Row row(ResultSet r,int n) throws SQLException { return new Row(r.getObject("id",UUID.class),r.getString("category"),r.getString("title"),r.getString("body"),r.getBoolean("pinned"),r.getString("status"),r.getLong("revision"),at(r,"published_at"),at(r,"created_at"),at(r,"updated_at")); }
    private static Instant at(ResultSet r,String name) throws SQLException { Timestamp t=r.getTimestamp(name);return t==null?null:t.toInstant(); }
    private static OffsetDateTime time(Instant t) { return t==null?null:t.atOffset(ZoneOffset.UTC); }
}
