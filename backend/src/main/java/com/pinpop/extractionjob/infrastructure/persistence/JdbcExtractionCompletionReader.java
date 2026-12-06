package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.domain.ExtractionCompletion;
import static com.pinpop.extractionjob.domain.ExtractionCompletion.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Completion rows are optional for old Jobs; visibility and rights are checked before projection. */
public final class JdbcExtractionCompletionReader implements ReadExtractionCompletionUseCase {
    private final JdbcClient jdbc;
    private final NaverResultAuthority authority;
    private org.springframework.jdbc.support.JdbcTransactionManager manager;
    public JdbcExtractionCompletionReader(JdbcClient jdbc,NaverResultAuthority authority){this.jdbc=jdbc;this.authority=authority;}
    public JdbcExtractionCompletionReader(JdbcClient jdbc,NaverResultAuthority authority,org.springframework.jdbc.support.JdbcTransactionManager manager){this(jdbc,authority);this.manager=java.util.Objects.requireNonNull(manager);}
    @Override public <T>T snapshot(java.util.function.Supplier<T> read){
        if(manager==null)throw new NaverResultAuthority.Unavailable();
        var tx=new org.springframework.transaction.support.TransactionTemplate(manager);
        tx.setReadOnly(true);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return tx.execute(status->read.get());
    }
    private void authorize(UUID owner,UUID epoch,UUID job,SocialSourceContract contract){
        if(!ExtractionCompletionReadiness.ready(jdbc))throw new NaverResultAuthority.Unavailable();
        if(!epoch.equals(authority.currentEpoch(owner,false)))throw new NaverResultAuthority.Unavailable();
        NaverStoredResultRights.require(jdbc,authority,owner,epoch,job,contract);
    }
    @Override public View read(UUID owner,UUID epoch,UUID job){return read(owner,epoch,job,false);}
    @Override public View read(UUID owner,UUID epoch,UUID job,boolean includeTikTok){
        return read(owner, epoch, job, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public View read(UUID owner,UUID epoch,UUID job, SocialSourceContract contract) {
        authorize(owner,epoch,job,contract);
        var rows=rows(owner,epoch,job,false,contract);
        if(rows.size()!=1)throw new NaverResultAuthority.Unavailable();
        var row=rows.getFirst();return new View(row.status(),row.revision(),project(row));
    }
    @Override public Actionable actionable(UUID owner,UUID epoch){return actionable(owner,epoch,false);}
    @Override public Actionable actionable(UUID owner,UUID epoch,boolean includeTikTok){
        return actionable(owner, epoch, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public Actionable actionable(UUID owner,UUID epoch, SocialSourceContract contract) {
        authorize(owner,epoch,null,contract);int count=0;Row first=null;ExtractionCompletion firstCompletion=null;
        for(var row:rows(owner,epoch,null,true,contract)){
            var completion=project(row);
            if(completion.outcome()!=Outcome.ACTION_REQUIRED)continue;
            count++;if(first==null){first=row;firstCompletion=completion;}
        }
        if(!epoch.equals(authority.currentEpoch(owner,false)))throw new NaverResultAuthority.Unavailable();
        return new Actionable(count,first==null?null:new ExtractionNotificationUseCase.Item(first.job(),first.notificationRevision(),ExtractionNotificationUseCase.Kind.valueOf(first.kind()),first.created(),first.occurred(),first.expires(),true),firstCompletion);
    }
    private List<Row> rows(UUID owner,UUID epoch,UUID job,boolean unread,SocialSourceContract contract){
        boolean installed=ExtractionCompletionReadiness.installed(jdbc);
        String completion=installed?"c.outcome,c.reason,c.saved_place_count,c.created_place_count,c.newly_linked_place_count,c.job_id is not null as hybrid"
            :"null::text as outcome,null::text as reason,0 as saved_place_count,0 as created_place_count,0 as newly_linked_place_count,false as hybrid";
        return jdbc.sql("""
            select j.id,j.revision,j.status,j.failure_code,j.expires_at,j.retention_revoked_at,j.tombstoned_at,
                j.expires_at>clock_timestamp() as live,r.job_id is not null as has_result,
                n.notification_revision,n.kind,n.created_at,n.occurred_at,
            """+completion+"""
             from pinpop.extraction_jobs j join pinpop.auth_users u on u.id=j.owner_id and u.status='ACTIVE'
             left join pinpop.extraction_job_results r on r.job_id=j.id and r.owner_id=j.owner_id and r.data_epoch=j.data_epoch
             left join pinpop.extraction_job_notifications n on n.job_id=j.id and n.owner_id=j.owner_id
            """+(installed?" left join pinpop.extraction_job_completions c on c.job_id=j.id and c.owner_id=j.owner_id and c.data_epoch=j.data_epoch ":"")+"""
             where j.owner_id=:owner and j.result_profile='NAVER_V1' and j.data_epoch=:epoch
                and (cast(:job as uuid) is null or j.id=:job)
                and coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') in (:source_platforms)
            """+(unread?" and j.dismissed_at is null and j.tombstoned_at is null and j.retention_revoked_at is null and j.expires_at>clock_timestamp() and n.expires_at>clock_timestamp() and n.read_revision<n.notification_revision":"")+
            " order by n.occurred_at desc,j.id desc")
            .param("owner",owner).param("epoch",epoch).param("job",job).param("source_platforms", contract.jobPlatforms()).query((r,n)->new Row(r.getObject("id",UUID.class),r.getLong("revision"),r.getString("status"),r.getString("failure_code"),r.getBoolean("live")&&r.getObject("retention_revoked_at")==null&&r.getObject("tombstoned_at")==null,
                r.getBoolean("has_result"),r.getBoolean("hybrid"),r.getString("outcome"),r.getString("reason"),r.getInt("saved_place_count"),r.getInt("created_place_count"),r.getInt("newly_linked_place_count"),
                r.getLong("notification_revision"),r.getString("kind"),instant(r,"created_at"),instant(r,"occurred_at"),instant(r,"expires_at"))).list();
    }
    private static Instant instant(java.sql.ResultSet r,String key)throws java.sql.SQLException {var t=r.getTimestamp(key);return t==null?null:t.toInstant();}
    private static ExtractionCompletion project(Row row){
        Mode mode=row.hybrid()?Mode.HYBRID:Mode.MANUAL;
        if(!row.live())return ExtractionCompletion.unavailable(mode);
        if(Set.of("QUEUED","PROCESSING").contains(Objects.toString(row.status(),"")))return ExtractionCompletion.pending(mode);
        if(row.hybrid() && row.outcome()!=null && !"PENDING".equals(row.outcome())){
            if("AUTO_SAVED".equals(row.outcome()) && (!"READY".equals(row.status())||!row.hasResult()))throw new NaverResultAuthority.Unavailable();
            return new ExtractionCompletion(mode,Outcome.valueOf(row.outcome()),row.reason()==null?null:Reason.valueOf(row.reason()),row.saved(),row.createdCount(),row.linked());
        }
        if(row.hybrid())throw new NaverResultAuthority.Unavailable();
        if("READY".equals(row.status())&&row.hasResult())return ExtractionCompletion.action(mode,Reason.MANUAL_SELECTION);
        if("NO_CANDIDATE".equals(row.status()))return ExtractionCompletion.action(mode,Reason.NO_CANDIDATE);
        if("FAILED".equals(row.status())&&row.hasResult()&&Set.of("PLACE_PROVIDER_UNAVAILABLE","PROCESSING_DEADLINE_EXCEEDED").contains(Objects.toString(row.failure(),"")))return ExtractionCompletion.action(mode,Reason.RECOVERY_REQUIRED);
        return ExtractionCompletion.unavailable(mode);
    }
    private record Row(UUID job,long revision,String status,String failure,boolean live,boolean hasResult,boolean hybrid,String outcome,String reason,int saved,int createdCount,int linked,long notificationRevision,String kind,Instant created,Instant occurred,Instant expires) { }
}
