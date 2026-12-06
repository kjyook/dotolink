package com.pinpop.savedplacecard.infrastructure.neutral;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
/** Three owner-scoped statements regardless of batch size. No per-card graph read. */
public final class JdbcNeutralImageOwnerStore implements NeutralImageOwnerStore {
    private final JdbcClient jdbc;
    public JdbcNeutralImageOwnerStore(JdbcClient jdbc){this.jdbc=jdbc;}
    @Override public Map<UUID,UUID> publicIds(UUID owner,UUID epoch,List<UUID> cards){
        if(cards.isEmpty())return Map.of();
        var result=new LinkedHashMap<UUID,UUID>();
        jdbc.sql("""
            select c.id,i.public_place_id from pinpop.user_place_cards c join pinpop.place_identities i
              on i.id=c.neutral_place_id and i.owner_id=c.user_id and i.data_epoch=c.data_epoch
            join pinpop.place_observations o on o.id=c.neutral_observation_id and o.place_id=i.id and o.owner_id=c.user_id and o.data_epoch=c.data_epoch
            where c.id in (:cards) and c.user_id=:owner and c.data_epoch=:epoch and c.storage_state='ACTIVE'
              and c.place_origin='NAVER' and o.identity_scheme='NAVER_LOCAL_PUBLIC_V1' and o.evidence_kind='NAVER_LOCAL' and i.public_place_id is not null
            """).param("cards",cards).param("owner",owner).param("epoch",epoch)
            .query((row,n)->{result.put(row.getObject(1,UUID.class),row.getObject(2,UUID.class));return true;}).list();
        return Map.copyOf(result);
    }
    @Override public boolean admitSharedRefresh(UUID owner,UUID epoch,UUID request){
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("refresh transaction required");
        jdbc.sql("SELECT pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query().singleRow();
        if(!"ACTIVE".equals(jdbc.sql("SELECT status FROM pinpop.auth_users WHERE id=:owner FOR NO KEY UPDATE").param("owner",owner).query(String.class).optional().orElse(null)))return false;
        boolean acquired=jdbc.sql("select pg_try_advisory_xact_lock(hashtextextended(:key,0))").param("key","pinpop.shared-refresh:"+owner).query(Boolean.class).single();
        if(!acquired)return false;
        return jdbc.sql("""
            select exists(select 1 from pinpop.private_shared_enrichment_receipts where owner_id=:owner and data_epoch=:epoch and request_id=:request and expires_at>clock_timestamp())
              or (select count(*)<6 from pinpop.private_shared_enrichment_receipts where owner_id=:owner and data_epoch=:epoch
                and request_kind in ('REFRESH','QUOTA_REFRESH') and created_at>date_trunc('second',clock_timestamp())-interval '60 seconds')
            """).param("owner",owner).param("epoch",epoch).param("request",request).query(Boolean.class).single();
    }
    @Override public List<Card> ownedActive(UUID owner,List<UUID> cards){
        return jdbc.sql("select id,place_origin,cast(to_jsonb(c)->>'data_epoch' as uuid) epoch,cast(to_jsonb(c)->>'neutral_place_id' as uuid) binding from pinpop.user_place_cards c where user_id=:owner and storage_state='ACTIVE' and id in (:cards)")
            .param("owner",owner).param("cards",cards).query((rs,i)->new Card(rs.getObject("id",UUID.class),rs.getString("place_origin"),rs.getObject("epoch",UUID.class),rs.getObject("binding",UUID.class))).list();
    }
    @Override public List<NeutralPlacePersistenceStore.Right> rights(UUID owner,UUID epoch,List<UUID> cards){
        if(cards.isEmpty())return List.of();
        NeutralStoredRights.verifyScope(jdbc.sql(NeutralStoredRights.scopeCommitmentsSql("select id,user_id,data_epoch,neutral_observation_id from pinpop.user_place_cards where user_id=:owner and id in (:cards) and place_origin='NAVER'"))
            .param("owner",owner).param("cards",cards));
        String sql="""
            select r.bindings::text,r.binding_digest,%s covered,%s linked_covered,%s linked_bindings,
                i.id is not null and c.data_epoch=:epoch valid_identity
            from pinpop.user_place_cards c
            left join pinpop.place_identities i on i.id=c.neutral_place_id and i.owner_id=c.user_id and i.data_epoch=c.data_epoch
            left join pinpop.place_observations o on o.id=c.neutral_observation_id and o.place_id=i.id and o.owner_id=c.user_id and o.data_epoch=c.data_epoch
            left join pinpop.place_observation_rights r on r.id=o.rights_id and r.owner_id=c.user_id and r.data_epoch=c.data_epoch
            where c.user_id=:owner and c.id in (:cards) and c.place_origin='NAVER' and c.storage_state='ACTIVE'
            """.formatted(NeutralStoredRights.coverageSql("o","r.bindings"),NeutralStoredRights.linkedCoverageSql("c"),NeutralStoredRights.linkedBindingsSql("c")+"::text");
        var rows=jdbc.sql(sql).param("owner",owner).param("epoch",epoch).param("cards",cards).query((rs,i)->{
            NeutralStoredRights.requireCoverage(rs.getBoolean("covered")&&rs.getBoolean("linked_covered")&&rs.getBoolean("valid_identity"));
            var rights=new ArrayList<>(NeutralStoredRights.parse(rs.getString(1),rs.getBytes(2)));
            // Each linked commitment was checked above. Parse groups separately, without an arbitrary link-count limit.
            var linked=NeutralStoredRights.JSON.readTree(rs.getString("linked_bindings"));
            for(var value:linked)rights.addAll(NeutralStoredRights.parse("["+value.toString()+"]"));
            if(rights.isEmpty())throw new NeutralPlacePersistenceStore.RightsUnavailable();
            return rights;
        }).list();
        if(rows.size()!=cards.size())throw new NeutralPlacePersistenceStore.RightsUnavailable();
        record Key(String source,String id,String digest,java.time.Instant valid,java.time.Instant retention){}
        var groups=new LinkedHashMap<Key,TreeSet<String>>();
        rows.stream().flatMap(Collection::stream).forEach(r->groups.computeIfAbsent(new Key(r.source(),r.rightsProfileId(),r.rightsProfileDigest(),r.validUntil(),r.retentionDeadline()),k->new TreeSet<>()).addAll(r.effectiveFieldAllowlist()));
        if(groups.size()>3||groups.keySet().stream().map(Key::source).distinct().count()!=groups.size())throw new NeutralPlacePersistenceStore.RightsUnavailable();
        return groups.entrySet().stream().map(e->new NeutralPlacePersistenceStore.Right(e.getKey().source(),e.getKey().id(),e.getKey().digest(),List.copyOf(e.getValue()),e.getKey().valid(),e.getKey().retention())).toList();
    }
}
