package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads only source-owned shared snapshots; recommendation never uses this adapter. */
public final class JdbcSharedRecommendationStore implements SharedRecommendationStore {
    private final JdbcClient jdbc;
    private final JdbcSharedEnrichmentStore shared;
    private final SharedEnrichmentJsonCodec json=new SharedEnrichmentJsonCodec();
    public JdbcSharedRecommendationStore(JdbcClient jdbc,JdbcSharedEnrichmentStore shared){this.jdbc=jdbc;this.shared=shared;}
    public boolean ready(){return jdbc.sql("""
        select exists(select 1 from public.flyway_schema_history where version='45'
          and script='V45__support_shared_recommendation_inputs.sql' and checksum is not null and success)
        and exists(select 1 from pg_attribute where attrelid=to_regclass('pinpop.recommendation_places')
          and attname='permitted_until' and not attnotnull and not attisdropped)
        """).query(Boolean.class).single();}
    public UUID epoch(){return jdbc.sql("select epoch from pinpop.place_runtime_state where singleton and contract_profile='NAVER_V1'").query(UUID.class).single();}
    public List<UUID> page(UUID after,int limit){
        return jdbc.sql("""
            select public_place_id from pinpop.shared_place_enrichment_roots
            where service_data_epoch=:epoch and algorithm_version=:algorithm
              and (cast(:after as uuid) is null or public_place_id>:after)
            order by public_place_id limit :limit
            """).param("epoch",epoch()).param("algorithm",SharedEnrichmentPolicy.ALGORITHM)
            .param("after",after,java.sql.Types.OTHER).param("limit",limit).query(UUID.class).list();
    }
    public Optional<Authorization> authorization(UUID id){
        return jdbc.sql("""
            select j.root_id,r.service_data_epoch,j.public_place_id,j.incarnation_id,j.generation,
              u.source_profile::text,u.fields,u.purpose,u.used_at,u.display_until,u.revoked_at,j.execution_profile
            from pinpop.shared_place_enrichment_source_uses u join pinpop.shared_place_enrichment_jobs j on j.id=u.job_id
            join pinpop.shared_place_enrichment_roots r on r.id=j.root_id
            where u.id=:id
            """).param("id",id).query((r,n)->{
                UUID currentEpoch=epoch();if(!currentEpoch.equals(r.getObject(2,UUID.class)))return null;
                var root=shared.root(currentEpoch,r.getObject(3,UUID.class),false).orElse(null);
                if(root==null||!root.id().equals(r.getObject(1,UUID.class))||!root.incarnation().equals(r.getObject(4,UUID.class)))return null;
                return new Authorization(root,r.getLong(5),sourceUse(r));
            }).optional();
    }
    private record SourceUseRow(UUID id, UUID rootId, UUID publicPlaceId, UUID incarnation, long generation,
                                SharedEnrichmentPolicy.Use use) { }

    @Override
    public Map<UUID,Authorization> authorizations(UUID epoch, Set<UUID> sourceUses) {
        if (sourceUses.isEmpty()) return Map.of();
        var rows = jdbc.sql("""
                select j.root_id,r.service_data_epoch,j.public_place_id,j.incarnation_id,j.generation,
                  u.source_profile::text,u.fields,u.purpose,u.used_at,u.display_until,u.revoked_at,j.execution_profile,u.id
                from pinpop.shared_place_enrichment_source_uses u
                join pinpop.shared_place_enrichment_jobs j on j.id=u.job_id
                join pinpop.shared_place_enrichment_roots r on r.id=j.root_id
                where r.service_data_epoch=:epoch and u.id in (:ids)
                """).param("epoch", epoch).param("ids", sourceUses)
                .query((r,n) -> new SourceUseRow(r.getObject(13,UUID.class), r.getObject(1,UUID.class),
                        r.getObject(3,UUID.class), r.getObject(4,UUID.class), r.getLong(5), sourceUse(r))).list();
        var roots = shared.roots(epoch, rows.stream().map(SourceUseRow::publicPlaceId).distinct().toList());
        var result = new HashMap<UUID,Authorization>();
        for (var row : rows) {
            var root = roots.get(row.publicPlaceId());
            if (root != null && root.id().equals(row.rootId()) && root.incarnation().equals(row.incarnation())) {
                result.put(row.id(), new Authorization(root, row.generation(), row.use()));
            }
        }
        return result;
    }
    private SharedEnrichmentPolicy.Use sourceUse(ResultSet row) throws SQLException {
        var displayUntil = row.getObject(10, OffsetDateTime.class);
        return new SharedEnrichmentPolicy.Use(json.readProfiles("[" + row.getString(6) + "]").getFirst(),
                Set.copyOf(Arrays.asList((String[]) row.getArray(7).getArray())),
                "IMAGE".equals(row.getString(8)), row.getObject(9, OffsetDateTime.class).toInstant(),
                displayUntil == null ? null : displayUntil.toInstant(), row.getObject(11) != null,
                SharedJointExecution.joint(row.getString(12)));
    }
    public Optional<Snapshot> current(UUID publicId,boolean lock){
        var root=shared.root(epoch(),publicId,lock);
        return root.isEmpty()||root.get().snapshot()==null?Optional.empty():snapshot(root.get().snapshot());
    }
    public Optional<Snapshot> snapshot(UUID id){
        var metadata=jdbc.sql("select root_id,incarnation_id,researched_at,graph::text,job_id from pinpop.shared_place_enrichment_snapshots where id=:id")
            .param("id",id).query((r,n)->new Object[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,OffsetDateTime.class).toInstant(),r.getString(4),r.getObject(5,UUID.class)}).optional();
        if(metadata.isEmpty())return Optional.empty();var row=metadata.get();
        var publicId=jdbc.sql("select public_place_id from pinpop.shared_place_enrichment_roots where id=:root and incarnation_id=:incarnation and service_data_epoch=:epoch")
            .param("root",row[0]).param("incarnation",row[1]).param("epoch",epoch()).query(UUID.class).optional();
        if(publicId.isEmpty())return Optional.empty();var root=shared.root(epoch(),publicId.get(),false).orElseThrow();
        long generation=jdbc.sql("select generation from pinpop.shared_place_enrichment_jobs where id=:id").param("id",row[4]).query(Long.class).single();
        var uses=new HashMap<UUID,SharedEnrichmentPolicy.Use>();
        jdbc.sql("""
            select u.id,u.source_profile::text,u.fields,u.purpose,u.used_at,u.display_until,u.revoked_at,j.execution_profile
            from pinpop.shared_place_enrichment_source_uses u join pinpop.shared_place_enrichment_jobs j on j.id=u.job_id
            where u.id in (select unnest(source_use_ids) from pinpop.shared_place_enrichment_snapshots where id=:snapshot)
            """).param("snapshot",id).query((r,n)->{
                uses.put(r.getObject(1,UUID.class),new SharedEnrichmentPolicy.Use(json.readProfiles("["+r.getString(2)+"]").getFirst(),
                    Set.copyOf(Arrays.asList((String[])r.getArray(3).getArray())),"IMAGE".equals(r.getString(4)),r.getObject(5,OffsetDateTime.class).toInstant(),
                    r.getObject(6,OffsetDateTime.class)==null?null:r.getObject(6,OffsetDateTime.class).toInstant(),r.getObject(7)!=null,SharedJointExecution.joint(r.getString(8))));return true;
            }).list();
        return Optional.of(new Snapshot(id,generation,root,json.readGraph((String)row[3]),(Instant)row[2],Map.copyOf(uses)));
    }
}
