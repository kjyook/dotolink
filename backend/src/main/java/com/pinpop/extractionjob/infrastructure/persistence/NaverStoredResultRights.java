package com.pinpop.extractionjob.infrastructure.persistence;
import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extractionjob.application.port.out.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;
/** Whole selected reader scope is authorized before pagination/count/projection; no decryption. */
final class NaverStoredResultRights {
    private static final JsonMapper JSON=JsonMapper.builder().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION).enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private NaverStoredResultRights() { }
    static void require(JdbcClient jdbc,NaverResultAuthority authority,UUID owner,UUID epoch,UUID job){
        require(jdbc, authority, owner, epoch, job, false);
    }
    static void require(JdbcClient jdbc, NaverResultAuthority authority, UUID owner, UUID epoch, UUID job, boolean includeTikTok) {
        require(jdbc, authority, owner, epoch, job, SocialSourceContract.tiktok(includeTikTok));
    }

    static void require(JdbcClient jdbc, NaverResultAuthority authority, UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        authority.requireMetadata(owner,epoch);
        for(var row:jdbc.sql("""
            select j.status,r.job_id,rights.bindings::text as bindings,rights.binding_digest
            from pinpop.extraction_jobs j
            left join pinpop.extraction_job_results r on r.job_id=j.id and r.owner_id=j.owner_id and r.data_epoch=j.data_epoch and r.result_profile='NAVER_V1'
            left join pinpop.place_observation_rights rights on rights.id=r.neutral_rights_id and rights.owner_id=r.owner_id and rights.data_epoch=r.data_epoch
            where j.owner_id=:owner and j.result_profile='NAVER_V1' and j.data_epoch=:epoch
                and coalesce(to_jsonb(j)->>'source_platform', 'INSTAGRAM') in (:source_platforms)
                and (cast(:job as uuid) is null or j.id=:job)
                and (cast(:job as uuid) is not null or j.dismissed_at is null) and j.tombstoned_at is null
                and j.retention_revoked_at is null and j.expires_at>clock_timestamp()
            """).param("owner",owner).param("epoch",epoch).param("job",job).param("source_platforms", contract.jobPlatforms())
                .query((rs,n)->new StoredRights(rs.getString("status"),rs.getObject("job_id",UUID.class),rs.getString("bindings"),rs.getBytes("binding_digest"))).list()){
            if(row.result()==null){if("READY".equals(row.status()))throw new NaverResultAuthority.Unavailable();continue;}
            if(row.bindings()==null)throw new NaverResultAuthority.Unavailable();String bindings=row.bindings();
            List<ExtractionJobWorkerStore.Right> rights;
            try {rights=List.of(JSON.readValue(bindings,ExtractionJobWorkerStore.Right[].class));
                if(row.digest()==null||!java.security.MessageDigest.isEqual(row.digest(),digest(JSON.writeValueAsBytes(rights)))||rights.isEmpty()||rights.size()>3||rights.stream().map(ExtractionJobWorkerStore.Right::source).distinct().count()!=rights.size())throw new IllegalArgumentException("invalid Naver rights");
            }catch(RuntimeException invalid){throw new NaverResultAuthority.Unavailable();}
            authority.require(owner,epoch,rights,false);
        }
    }
    private static byte[] digest(byte[] bytes){try{return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private record StoredRights(String status,UUID result,String bindings,byte[] digest) { }
}
