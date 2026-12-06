package com.pinpop.savedplacecard.infrastructure.courseprojection;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.courseprojection.CoursePlaceProjectionRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Uses the existing connection/transaction and locks cards in PostgreSQL UUID order. */
public final class JdbcCoursePlaceProjectionRepository implements CoursePlaceProjectionRepository {
    private static final String SQL = """
        select card.id, card.storage_state, card.place_origin,
            case when card.place_origin='USER_CONFIRMED' then card.user_confirmed_name else snapshot.place_name end as name,
            card.user_confirmed_address, snapshot.road_address_name, snapshot.address_name,
            snapshot.category_name, snapshot.category_group_code, snapshot.category_group_name,
            case when card.place_origin in('KAKAO','NAVER') then representative.preview_url else null end as preview,
            representative.platform source_platform, representative.normalized_url source_url,
            card.data_epoch,card.neutral_place_id,card.revision,identity.status identity_status,identity.reward_group_id,
            o.id observation_id,o.name naver_name,o.provider_category_raw,o.library_category,o.category_policy_version,
            o.road_address,o.lot_address,o.longitude,o.latitude,o.coordinate_kind,o.website_url,o.observed_place_url,
            o.identity_scheme,o.map_action_evidence_kind,identity.public_place_id,o.public_observation_id,po.public_place_id as observation_public_place_id,p.key_version,p.normalized_title,p.address_kind,p.normalized_full_address,
            o.evidence_kind,encode(o.observation_digest,'hex') observation_digest,o.observed_at,rights.bindings::text,rights.binding_digest,%s as rights_covered
        from pinpop.user_place_cards card
        left join pinpop.provider_places place on place.id=card.provider_place_fk
        left join pinpop.provider_place_snapshots snapshot on snapshot.id=place.current_snapshot_id
            and snapshot.provider_place_fk=place.id
        left join pinpop.place_identities identity on identity.id=card.neutral_place_id and identity.owner_id=card.user_id and identity.data_epoch=card.data_epoch
        left join pinpop.place_observations o on o.id=card.neutral_observation_id and o.place_id=identity.id and o.owner_id=card.user_id and o.data_epoch=card.data_epoch
        left join pinpop.naver_public_place_observations po on po.id=o.public_observation_id
        left join pinpop.naver_public_places p on p.id=po.public_place_id
        left join pinpop.place_observation_rights rights on rights.id=o.rights_id and rights.owner_id=card.user_id and rights.data_epoch=card.data_epoch
        left join lateral (
            select source.preview_url, source.platform, source.normalized_url
            from pinpop.user_place_card_sources link
            join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
            where link.card_id=card.id and link.user_id=card.user_id
              and ((:tiktok and source.platform in ('INSTAGRAM','PINPOP_MAP','TIKTOK'))
                or (not :tiktok and source.platform not in ('TIKTOK','YOUTUBE')
                and (source.id=card.representative_source_id or (source.preview_url is not null and exists (
                  select 1 from pinpop.user_sources primary_source where primary_source.id=card.representative_source_id
                    and primary_source.user_id=card.user_id and primary_source.platform in ('TIKTOK','YOUTUBE'))))))
            order by (source.id=card.representative_source_id) desc, link.linked_at desc, source.id desc
            limit 1
        ) representative on true
        where card.user_id=:owner and card.id in (:ids)
        order by card.id
        """.formatted(com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.coverageSql("o","rights.bindings"));
    private static final String LEGACY_SQL = """
        select card.id, card.storage_state, card.place_origin,
            case when card.place_origin='USER_CONFIRMED' then card.user_confirmed_name else snapshot.place_name end as name,
            card.user_confirmed_address, snapshot.road_address_name, snapshot.address_name,
            snapshot.category_name, snapshot.category_group_code, snapshot.category_group_name,
            case when card.place_origin='KAKAO' then representative.preview_url else null end as preview
        from pinpop.user_place_cards card
        left join pinpop.provider_places place on place.id=card.provider_place_fk
        left join pinpop.provider_place_snapshots snapshot on snapshot.id=place.current_snapshot_id
            and snapshot.provider_place_fk=place.id
        left join lateral (
            select source.preview_url
            from pinpop.user_place_card_sources link
            join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
            where link.card_id=card.id and link.user_id=card.user_id and source.platform not in ('TIKTOK','YOUTUBE')
              and (source.id=card.representative_source_id or exists (
                  select 1 from pinpop.user_sources primary_source where primary_source.id=card.representative_source_id
                    and primary_source.user_id=card.user_id and primary_source.platform in ('TIKTOK','YOUTUBE')))
            order by (source.id=card.representative_source_id) desc, link.linked_at desc, source.id desc
            limit 1
        ) representative on true
        where card.user_id=:owner and card.id in (:ids)
        order by card.id
        """;
    private final JdbcClient jdbc;
    public JdbcCoursePlaceProjectionRepository(JdbcClient jdbc) { this.jdbc = Objects.requireNonNull(jdbc); }
    @Override public List<Card> read(UUID owner, List<UUID> ids, boolean lock) {
        return read(owner,ids,lock,false);
    }
    @Override public List<Card> read(UUID owner,List<UUID> ids,boolean lock,boolean neutral){
        return read(owner,ids,lock,neutral,false);
    }
    @Override public List<Card> read(UUID owner,List<UUID> ids,boolean lock,boolean neutral,boolean tiktok){
        if (ids.isEmpty()) return List.of();
        try {
            var statement = jdbc.sql((neutral?SQL:LEGACY_SQL) + (lock ? " for share of card" : ""))
                .param("owner", owner).param("ids", ids);
            if (neutral) statement = statement.param("tiktok", tiktok);
            return statement.query((row, n) ->
                    new Card(row.getObject("id", UUID.class), "ACTIVE".equals(row.getString("storage_state")),
                        row.getString("place_origin"), row.getString("name"), row.getString("user_confirmed_address"),
                        row.getString("road_address_name"), row.getString("address_name"), row.getString("category_name"),
                        row.getString("category_group_code"), row.getString("category_group_name"), row.getString("preview"),neutral?row.getObject("data_epoch",UUID.class):null,neutral?neutral(row,owner):null,tiktok?row.getString("source_platform"):null,tiktok?row.getString("source_url"):null))
                .list();
        } catch (DataAccessException failure) {
            boolean temporary = failure instanceof TransientDataAccessException;
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                    String state = sql.getSQLState();
                    temporary |= state.startsWith("08") || state.startsWith("40") || state.equals("57014") || state.equals("55P03");
                }
            }
            throw new Failure(temporary, failure);
        }
    }
    private static com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Card neutral(java.sql.ResultSet row,UUID owner)throws SQLException {
        if(!"NAVER".equals(row.getString("place_origin"))||row.getObject("observation_id")==null||row.getString("bindings")==null||row.getString("identity_status")==null)return null;
        com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.requireCoverage(row.getBoolean("rights_covered"));
        String scheme=com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.validatedIdentityScheme(row,row.getString("naver_name"),row.getString("road_address"),row.getString("lot_address"),row.getString("evidence_kind"));
        var observed=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Observation(row.getString("naver_name"),row.getString("provider_category_raw"),row.getString("library_category"),row.getString("category_policy_version"),row.getString("road_address"),row.getString("lot_address"),row.getBigDecimal("longitude"),row.getBigDecimal("latitude"),row.getString("coordinate_kind"),row.getString("website_url"),row.getString("observed_place_url"),row.getString("evidence_kind"),row.getString("observation_digest"),row.getTimestamp("observed_at").toInstant(),row.getString("map_action_evidence_kind")==null?row.getString("evidence_kind"):row.getString("map_action_evidence_kind"));
        return new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Card(row.getObject("neutral_place_id",UUID.class),row.getObject("id",UUID.class),row.getObject("data_epoch",UUID.class),row.getString("identity_status"),row.getObject("reward_group_id",UUID.class),row.getLong("revision"),row.getString("storage_state"),observed,com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights.parse(row.getString("bindings"),row.getBytes("binding_digest")),scheme);
    }

}
