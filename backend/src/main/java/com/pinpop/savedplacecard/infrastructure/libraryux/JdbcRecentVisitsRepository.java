package com.pinpop.savedplacecard.infrastructure.libraryux;

import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.libraryux.RecentVisitsRepository;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Exact owner aggregate and latest ten in one read snapshot; no write or retry. */
public final class JdbcRecentVisitsRepository implements RecentVisitsRepository {
    static final String READ_SQL = """
        with retained as (
            select count(*) as total_visit_count from pinpop.user_place_visit_records where user_id = :owner
        ), recent as (
            select v.user_id, v.id, v.card_id, v.visited_at,
                case when c.place_origin = 'USER_CONFIRMED' then c.user_confirmed_name
                     else s.place_name end as display_name
            from pinpop.user_place_cards c
            cross join lateral (
                select user_id, id, card_id, visited_at from pinpop.user_place_visit_records
                where user_id = c.user_id and card_id = c.id
                order by visited_at desc, id desc limit 10
            ) v
            left join pinpop.provider_places p on p.id = c.provider_place_fk
            left join pinpop.provider_place_snapshots s on s.id = p.current_snapshot_id and s.provider_place_fk = p.id
            where c.user_id = :owner and c.storage_state = 'ACTIVE'
            order by v.visited_at desc, v.id desc limit 10
        )
        select exists(select 1 from pinpop.user_place_cards c where c.user_id=:owner and c.storage_state='ACTIVE' and c.place_origin='NAVER' and exists(select 1 from pinpop.user_place_visit_records v where v.user_id=c.user_id and v.card_id=c.id)) has_naver,retained.total_visit_count, recent.user_id, recent.id, recent.card_id,
            recent.display_name, recent.visited_at
        from retained left join recent on true
        order by recent.visited_at asc, recent.id asc
        """;
    private final JdbcClient jdbc;
    public JdbcRecentVisitsRepository(JdbcClient jdbc) { this.jdbc = Objects.requireNonNull(jdbc); }

    @Override public Snapshot read(UUID ownerId) {
        return jdbc.sql(READ_SQL).param("owner", Objects.requireNonNull(ownerId)).query(rows -> {
            long count = -1;
            var visits = new ArrayList<Visit>();boolean naver=false;
            while (rows.next()) {
                naver=rows.getBoolean("has_naver");
                long current = rows.getLong("total_visit_count");
                if (rows.wasNull() || count != -1 && count != current) {
                    throw new IllegalStateException("invalid recent visit count projection");
                }
                count = current;
                UUID id = rows.getObject("id", UUID.class);
                if (id != null) visits.add(new Visit(rows.getObject("user_id", UUID.class), id,
                        rows.getObject("card_id", UUID.class), rows.getString("display_name"),
                        rows.getTimestamp("visited_at").toInstant()));
            }
            if (count < 0) throw new IllegalStateException("missing recent visit count");
            return new Snapshot(count,visits,null,naver,false,false,java.util.List.of());
        });
    }
    private static final String NEUTRAL_SQL="""
        with runtime as(select epoch from pinpop.place_runtime_state where singleton),
        scoped as(
          select c.id,c.user_id,c.place_origin,c.storage_state,c.data_epoch,c.user_confirmed_name,o.name,i.id owner_binding_id,i.public_place_id,o.identity_scheme,o.public_observation_id,po.public_place_id observation_public_place_id,pub.key_version,pub.normalized_title,pub.address_kind,pub.normalized_full_address,o.road_address,o.lot_address,o.evidence_kind,o.id observation_id,rights.bindings,(%s and %s) rights_covered,(coalesce(rights.bindings,'[]'::jsonb) || %s) scope_bindings
          from pinpop.user_place_cards c
          left join pinpop.place_identities i on i.id=c.neutral_place_id and i.owner_id=c.user_id and i.data_epoch=c.data_epoch
          left join pinpop.place_observations o on o.id=c.neutral_observation_id and o.owner_id=c.user_id and o.place_id=i.id and o.data_epoch=c.data_epoch
          left join pinpop.naver_public_place_observations po on po.id=o.public_observation_id
          left join pinpop.naver_public_places pub on pub.id=po.public_place_id
          left join pinpop.place_observation_rights rights on rights.id=o.rights_id and rights.owner_id=c.user_id and rights.data_epoch=c.data_epoch
          where c.user_id=:owner and c.storage_state='ACTIVE' and exists(select 1 from pinpop.user_place_visit_records v where v.user_id=c.user_id and v.card_id=c.id)
        ), rights_groups as(
          select binding->>'source' source,binding->>'rightsProfileId' profile,binding->>'rightsProfileDigest' digest,binding->>'validUntil' valid,binding->>'retentionDeadline' retention,jsonb_agg(distinct field order by field) fields
          from scoped c cross join lateral jsonb_array_elements(c.scope_bindings) binding cross join lateral jsonb_array_elements(binding->'effectiveFieldAllowlist') field
          where c.place_origin='NAVER' group by 1,2,3,4,5 order by 1,2,3,4,5 limit 5
        ), authority as(
          select runtime.epoch,exists(select 1 from scoped where place_origin='NAVER') has_naver,
                 exists(select 1 from scoped where place_origin='NAVER' and (identity_scheme is not null or public_place_id is not null)) has_public,
            exists(select 1 from scoped where place_origin='KAKAO' or place_origin='NAVER' and data_epoch<>runtime.epoch) old_epoch,
            exists(select 1 from scoped where place_origin='NAVER' and (observation_id is null or bindings is null or bindings='[]'::jsonb or not rights_covered)) missing_projection,
            (select jsonb_agg(jsonb_build_object('source',source,'rightsProfileId',profile,'rightsProfileDigest',digest,'validUntil',valid,'retentionDeadline',retention,'effectiveFieldAllowlist',fields) order by source,profile,digest,valid,retention)::text from rights_groups) rights
          from runtime
        ), recent as(
          select v.user_id,v.id,v.card_id,v.visited_at,case when c.place_origin='USER_CONFIRMED' then c.user_confirmed_name else c.name end display_name,c.place_origin,c.name,c.owner_binding_id,c.public_place_id,c.identity_scheme,c.public_observation_id,c.observation_public_place_id,c.key_version,c.normalized_title,c.address_kind,c.normalized_full_address,c.road_address,c.lot_address,c.evidence_kind
          from scoped c cross join lateral(select v.user_id,v.id,v.card_id,v.visited_at from pinpop.user_place_visit_records v where v.user_id=c.user_id and v.card_id=c.id order by v.visited_at desc,v.id desc limit 10) v
          order by v.visited_at desc,v.id desc limit 10
        ), retained as(select count(*) total_visit_count from pinpop.user_place_visit_records where user_id=:owner)
        select authority.*,retained.total_visit_count,recent.user_id,recent.id,recent.card_id,recent.display_name,recent.visited_at,recent.place_origin,recent.name,recent.owner_binding_id,recent.public_place_id,recent.identity_scheme,recent.public_observation_id,recent.observation_public_place_id,recent.key_version,recent.normalized_title,recent.address_kind,recent.normalized_full_address,recent.road_address,recent.lot_address,recent.evidence_kind from authority cross join retained left join recent on true order by recent.visited_at asc,recent.id asc
        """.formatted(com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.coverageSql("o","rights.bindings"),com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.linkedCoverageSql("c"),com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.linkedBindingsSql("c"));
    @Override public Snapshot read(UUID owner,boolean neutral){
        if(!neutral)return read(owner);
        com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.verifyScope(jdbc.sql(com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.scopeCommitmentsSql("select c.id,c.user_id,c.data_epoch,c.neutral_observation_id from pinpop.user_place_cards c where c.user_id=:owner and c.storage_state='ACTIVE' and c.place_origin='NAVER' and exists(select 1 from pinpop.user_place_visit_records v where v.user_id=c.user_id and v.card_id=c.id)")).param("owner",Objects.requireNonNull(owner)));
        return jdbc.sql(NEUTRAL_SQL).param("owner",Objects.requireNonNull(owner)).query(rows->{long count=-1;UUID epoch=null;boolean naver=false,expired=false,missing=false,publicIdentity=false;java.util.List<com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right> rights=java.util.List.of();var visits=new ArrayList<Visit>();
            while(rows.next()){
                long current=rows.getLong("total_visit_count");if(rows.wasNull()||count!=-1&&count!=current)throw new IllegalStateException("invalid recent count");count=current;epoch=rows.getObject("epoch",UUID.class);naver=rows.getBoolean("has_naver");publicIdentity=rows.getBoolean("has_public");expired=rows.getBoolean("old_epoch");missing|=rows.getBoolean("missing_projection");
                try{rights=com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.parseScope(rows.getString("rights"));}catch(RuntimeException invalid){missing=true;}
                UUID id=rows.getObject("id",UUID.class);if(id!=null){UUID place=null;String scheme=null;if("NAVER".equals(rows.getString("place_origin"))){
                    scheme=com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.validatedIdentityScheme(rows,rows.getString("name"),rows.getString("road_address"),rows.getString("lot_address"),rows.getString("evidence_kind"));
                    place=scheme==null?rows.getObject("owner_binding_id",UUID.class):com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(rows.getString("name"),rows.getString("road_address"),rows.getString("lot_address")).publicId().value();if(scheme==null)scheme="OWNER_PRIVATE_V1";}
                    visits.add(new Visit(rows.getObject("user_id",UUID.class),id,rows.getObject("card_id",UUID.class),rows.getString("display_name"),rows.getTimestamp("visited_at").toInstant(),place,scheme));}
            }
            if(count<0||epoch==null)throw new IllegalStateException("recent epoch unavailable");return new Snapshot(count,visits,epoch,naver,expired,missing,rights,publicIdentity);
        });
    }
}
