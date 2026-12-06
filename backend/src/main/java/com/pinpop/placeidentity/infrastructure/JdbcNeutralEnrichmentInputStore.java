package com.pinpop.placeidentity.infrastructure;

import com.pinpop.placeidentity.application.port.out.NeutralEnrichmentInputStore;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads only the original/current identity projections; never loads provider documents or URLs. */
public final class JdbcNeutralEnrichmentInputStore implements NeutralEnrichmentInputStore {
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final JdbcClient jdbc;
    public JdbcNeutralEnrichmentInputStore(JdbcClient jdbc) { this.jdbc=Objects.requireNonNull(jdbc); }
    @Override public Inspection inspect(UUID owner,UUID epoch,UUID binding,UUID input,boolean lock) {
        if(lock) {
            if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("input authority requires caller transaction");
            jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query((r,n)->true).single();
        }
        boolean active="ACTIVE".equals(jdbc.sql("select status from pinpop.auth_users where id=:owner"+(lock?" for no key update":""))
            .param("owner",owner).query(String.class).optional().orElse(null));
        if(!active) return new Inspection(false,false,false,null,null,databaseNow());
        boolean currentEpoch=jdbc.sql("select exists(select 1 from pinpop.place_runtime_state where singleton and epoch=:epoch and contract_profile='NAVER_V1')")
            .param("epoch",epoch).query(Boolean.class).single();
        if(!currentEpoch) return new Inspection(true,false,false,null,null,databaseNow());
        if(lock) jdbc.sql("select id from pinpop.place_identities where id=:binding and owner_id=:owner and data_epoch=:epoch for update")
            .param("binding",binding).param("owner",owner).param("epoch",epoch).query(UUID.class).optional();
        boolean purged=jdbc.sql("select exists(select 1 from pinpop.place_rights_purge_tombstones where owner_id=:owner and data_epoch=:epoch and revalidated_at is null)")
            .param("owner",owner).param("epoch",epoch).query(Boolean.class).single();
        if(purged) return new Inspection(true,true,true,null,null,databaseNow());
        var original=projection(owner,epoch,binding,input);
        var currentId=jdbc.sql("select neutral_observation_id from pinpop.user_place_cards where user_id=:owner and data_epoch=:epoch and neutral_place_id=:binding and place_origin='NAVER' and storage_state='ACTIVE'")
            .param("owner",owner).param("epoch",epoch).param("binding",binding).query(UUID.class).optional();
        var current=currentId.isEmpty()?null:projection(owner,epoch,binding,currentId.get());
        // Evaluate expiry only after the identity lock and both rights projections have completed.
        return new Inspection(true,true,false,original,current,databaseNow());
    }
    @Override public Map<UUID,Inspection> inspectBatch(UUID owner,UUID epoch,Map<UUID,UUID> inputs) {
        inputs=Map.copyOf(inputs);if(inputs.size()>50)throw new IllegalArgumentException("input batch cap");if(inputs.isEmpty())return Map.of();
        var state=jdbc.sql("""
            select exists(select 1 from pinpop.auth_users where id=:owner and status='ACTIVE') active,
              exists(select 1 from pinpop.place_runtime_state where singleton and epoch=:epoch and contract_profile='NAVER_V1') current_epoch,
              exists(select 1 from pinpop.place_rights_purge_tombstones where owner_id=:owner and data_epoch=:epoch and revalidated_at is null) purged,
              date_trunc('second',clock_timestamp()) now
            """).param("owner",owner).param("epoch",epoch).query((r,n)->new Inspection(r.getBoolean(1),r.getBoolean(2),r.getBoolean(3),null,null,r.getObject(4,OffsetDateTime.class).toInstant())).single();
        var result=new LinkedHashMap<UUID,Inspection>();
        if(!state.ownerActive()||!state.currentEpoch()||state.rightsPurged()){inputs.keySet().forEach(id->result.put(id,state));return Map.copyOf(result);}
        var current=new HashMap<UUID,UUID>();
        jdbc.sql("select neutral_place_id,neutral_observation_id from pinpop.user_place_cards where user_id=:owner and data_epoch=:epoch and neutral_place_id in (:bindings) and place_origin='NAVER' and storage_state='ACTIVE'")
            .param("owner",owner).param("epoch",epoch).param("bindings",inputs.keySet()).query((r,n)->{current.put(r.getObject(1,UUID.class),r.getObject(2,UUID.class));return true;}).list();
        var observations=new HashSet<>(inputs.values());observations.addAll(current.values());
        record Owned(UUID binding,Projection projection){}
        var projected=jdbc.sql("""
            select o.id,o.name,o.road_address,o.lot_address,o.library_category,o.evidence_kind,r.bindings::text,r.binding_digest,%s covered,o.place_id,o.observed_at,i.public_place_id,o.identity_scheme
            from pinpop.place_observations o join pinpop.place_observation_rights r on r.id=o.rights_id and r.owner_id=o.owner_id and r.data_epoch=o.data_epoch
            join pinpop.place_identities i on i.id=o.place_id and i.owner_id=o.owner_id and i.data_epoch=o.data_epoch
            where o.owner_id=:owner and o.data_epoch=:epoch and o.place_id in (:bindings) and o.id in (:observations)
            """.formatted(coverage())).param("owner",owner).param("epoch",epoch).param("bindings",inputs.keySet()).param("observations",observations)
            .query((row,n)->{
                Projection value;
                try {value=projection(row,n);}catch(RightsUnavailable invalid){
                    value=new Projection(row.getObject(1,UUID.class),row.getString(2),row.getString(3),row.getString(4),row.getString(5),row.getString(6),List.of(),false);
                }
                return new Owned(row.getObject(10,UUID.class),value);
            }).list();
        var byBinding=new HashMap<UUID,Map<UUID,Projection>>();
        projected.forEach(row->byBinding.computeIfAbsent(row.binding(),id->new HashMap<>()).put(row.projection().id(),row.projection()));
        Instant evaluatedAt=databaseNow();
        inputs.forEach((binding,input)->{
            var values=byBinding.getOrDefault(binding,Map.of());
            result.put(binding,new Inspection(true,true,false,values.get(input),current.containsKey(binding)?values.get(current.get(binding)):null,evaluatedAt));
        });
        return Map.copyOf(result);
    }
    private Instant databaseNow(){
        return jdbc.sql("select date_trunc('second',clock_timestamp())").query(OffsetDateTime.class).single().toInstant();
    }
    private Projection projection(UUID owner,UUID epoch,UUID binding,UUID observation) {
        return jdbc.sql("""
            select o.id,o.name,o.road_address,o.lot_address,o.library_category,o.evidence_kind,
              r.bindings::text,r.binding_digest,%s as covered,o.observed_at,i.public_place_id,o.identity_scheme
            from pinpop.place_observations o join pinpop.place_observation_rights r
              on r.id=o.rights_id and r.owner_id=o.owner_id and r.data_epoch=o.data_epoch
            join pinpop.place_identities i on i.id=o.place_id and i.owner_id=o.owner_id and i.data_epoch=o.data_epoch
            where o.owner_id=:owner and o.data_epoch=:epoch and o.place_id=:binding and o.id=:observation
            """.formatted(coverage())).param("owner",owner).param("epoch",epoch).param("binding",binding).param("observation",observation)
            .query(this::projection).optional().orElse(null);
    }
    private Projection projection(ResultSet row,int ignored) throws SQLException {
        return new Projection(row.getObject(1,UUID.class),row.getString(2),row.getString(3),row.getString(4),row.getString(5),row.getString(6),
            rights(row.getString(7),row.getBytes(8)),row.getBoolean(9),row.getObject("observed_at",OffsetDateTime.class).toInstant(),row.getObject("public_place_id",UUID.class),row.getString("identity_scheme"));
    }
    private static List<Right> rights(String text,byte[] digest) {
        try {
            if(text==null || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384) throw new RightsUnavailable();
            JsonNode array=JSON.readTree(text); if(!array.isArray() || array.isEmpty() || array.size()>3) throw new RightsUnavailable();
            var result=new ArrayList<Right>();
            for(var value:array) {
                if(!value.isObject() || value.size()!=6) throw new RightsUnavailable();
                var fields=value.get("effectiveFieldAllowlist"); if(fields==null || !fields.isArray() || fields.isEmpty() || fields.size()>32) throw new RightsUnavailable();
                var allowed=new ArrayList<String>(); for(var f:fields) { if(!f.isString()) throw new RightsUnavailable(); allowed.add(f.stringValue()); }
                result.add(new Right(text(value,"source"),text(value,"rightsProfileId"),text(value,"rightsProfileDigest"),allowed,
                    Instant.parse(text(value,"validUntil")),Instant.parse(text(value,"retentionDeadline"))));
            }
            byte[] actual=MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(result));
            if(digest==null || !MessageDigest.isEqual(actual,digest)) throw new RightsUnavailable();
            return List.copyOf(result);
        } catch(RuntimeException | java.security.NoSuchAlgorithmException invalid) { throw new RightsUnavailable(); }
    }
    private static String text(JsonNode node,String key) { var value=node.get(key); if(value==null || !value.isString()) throw new RightsUnavailable(); return value.stringValue(); }
    private static String coverage() {
        String fields="jsonb_build_array('name','libraryCategory','categoryPolicyVersion','observationDigest','identityKey','rewardKey','selectionBinding')";
        for(var pair:List.of(new String[]{"road_address","roadAddress"},new String[]{"lot_address","lotAddress"},new String[]{"provider_category_raw","providerCategoryRaw"},new String[]{"website_url","websiteUrl"}))
            fields+=" || case when o."+pair[0]+" is null then '[]'::jsonb else jsonb_build_array('"+pair[1]+"') end";
        fields+=" || case when o.observed_place_url is null or coalesce(o.map_action_evidence_kind,o.evidence_kind) <> o.evidence_kind then '[]'::jsonb else jsonb_build_array('observedPlaceUrl','externalAlias') end";
        fields+=" || case when o.coordinate_kind='NAVER_POI' then jsonb_build_array('coordinate') else '[]'::jsonb end";
        String supplemental="(o.map_action_evidence_kind is distinct from 'SERP_ADDRESS_BLOCK' or o.evidence_kind='SERP_ADDRESS_BLOCK' or coalesce(r.bindings @> '[{\"source\":\"NAVER_SERP_DISCOVERY\",\"effectiveFieldAllowlist\":[\"name\",\"roadAddress\",\"lotAddress\",\"observedPlaceUrl\",\"externalAlias\"]}]'::jsonb,false))";
        return "("+supplemental+" and coalesce(r.bindings @> jsonb_build_array(jsonb_build_object('source',case when o.evidence_kind='NAVER_LOCAL' then 'NAVER_LOCAL' else 'NAVER_SERP_DISCOVERY' end,'effectiveFieldAllowlist',"+fields+")),false) and (o.coordinate_kind is distinct from 'ADDRESS_GEOCODE' or coalesce(r.bindings @> '[{\"source\":\"NAVER_GEOCODE\",\"effectiveFieldAllowlist\":[\"coordinate\"]}]'::jsonb,false)))";
    }
}
