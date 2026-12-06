package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.application.port.out.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import static com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.*;

/** Profile/epoch is selected before pagination and cursor authentication. No result decryption or provider dispatch. */
public final class JdbcNaverExtractionNotificationService implements NaverExtractionNotificationUseCase {
    private final JdbcClient jdbc;private final JdbcExtractionNotificationService template;private final NaverResultAuthority authority;
    public JdbcNaverExtractionNotificationService(JdbcClient jdbc,JdbcExtractionNotificationService template,NaverResultAuthority authority){this.jdbc=jdbc;this.template=template;this.authority=authority;}
    private UUID epoch(UUID owner){UUID epoch=authority.currentEpoch(owner,false);authority.requireMetadata(owner,epoch);return epoch;}
    private UUID visibleEpoch(UUID owner, SocialSourceContract contract){UUID epoch=epoch(owner);NaverStoredResultRights.require(jdbc,authority,owner,epoch,null,contract);return epoch;}
    public Scoped<Page> list(UUID owner,int limit,String cursor){return list(owner, limit, cursor, false);}
    @Override public Scoped<Page> list(UUID owner,int limit,String cursor, boolean includeTikTok){
        return list(owner, limit, cursor, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public Scoped<Page> list(UUID owner,int limit,String cursor, SocialSourceContract contract) {try{UUID epoch=visibleEpoch(owner,contract);var page=template.forNaver(epoch,contract).list(owner,limit,cursor);current(owner,epoch);return new Scoped<>(epoch,page);}catch(RuntimeException denied){return new Scoped<>(null,new Page(List.of(),null,Reason.PLACE_CAPABILITY_UNAVAILABLE));}}
    public Scoped<Summary> summary(UUID owner){return summary(owner, false);}
    @Override public Scoped<Summary> summary(UUID owner, boolean includeTikTok){
        return summary(owner, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public Scoped<Summary> summary(UUID owner, SocialSourceContract contract) {try{UUID epoch=visibleEpoch(owner,contract);var result=template.forNaver(epoch,contract).summary(owner);current(owner,epoch);return new Scoped<>(epoch,result);}catch(RuntimeException denied){return new Scoped<>(null,new Summary(0,0,0,0,null,Reason.PLACE_CAPABILITY_UNAVAILABLE));}}
    public Scoped<Resolution> resolve(UUID owner,String resumeId){return resolve(owner, resumeId, SocialSourceContract.LEGACY);}
    @Override public Scoped<Resolution> resolve(UUID owner, String resumeId, SocialSourceContract contract) {try{UUID epoch=epoch(owner);var result=template.forNaver(epoch,contract).resolve(owner,resumeId);if(result.failure()==null){Reason reason=locator(owner,epoch,result.jobId(),contract);if(reason!=Reason.OK)return new Scoped<>(null,new Resolution(null,reason));NaverStoredResultRights.require(jdbc,authority,owner,epoch,result.jobId(),contract);}current(owner,epoch);return new Scoped<>(epoch,result);}catch(RuntimeException denied){return new Scoped<>(null,new Resolution(null,Reason.PLACE_CAPABILITY_UNAVAILABLE));}}
    public Reason markRead(UUID owner,UUID job,long revision){return markRead(owner,job,revision,false);}
    @Override public Reason markRead(UUID owner,UUID job,long revision, boolean includeTikTok){
        return markRead(owner, job, revision, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public Reason markRead(UUID owner,UUID job,long revision, SocialSourceContract contract) {
        try{UUID epoch=epoch(owner);return template.forNaver(epoch,contract).markRead(owner,job,revision,()->{
            try{
                NaverJobEpochFence.shared(jdbc);
                if(!epoch.equals(authority.currentEpoch(owner,false)))return Reason.PLACE_DATA_EPOCH_EXPIRED;
                Reason reason=locator(owner,epoch,job,contract);if(reason!=Reason.OK)return reason;
                NaverStoredResultRights.require(jdbc,authority,owner,epoch,job,contract);return Reason.OK;
            }catch(RuntimeException denied){return Reason.PLACE_CAPABILITY_UNAVAILABLE;}
        });}catch(RuntimeException denied){return Reason.PLACE_CAPABILITY_UNAVAILABLE;}
    }
    private Reason locator(UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        if (NaverJobRetirements.contains(jdbc, owner, epoch, job, contract)) return Reason.PLACE_DATA_EPOCH_EXPIRED;
        return jdbc.sql("""
                select j.data_epoch from pinpop.extraction_jobs j
                where j.id=:job and j.owner_id=:owner and j.result_profile='NAVER_V1'
                  and coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') in (:source_platforms)
                """).param("job", job).param("owner", owner).param("source_platforms", contract.jobPlatforms())
                .query(UUID.class).optional().map(value -> epoch.equals(value) ? Reason.OK : Reason.PLACE_DATA_EPOCH_EXPIRED)
                .orElse(Reason.NOT_FOUND);
    }
    private void current(UUID owner,UUID expected){if(!expected.equals(authority.currentEpoch(owner,false)))throw new IllegalStateException("notification epoch changed");}
}
