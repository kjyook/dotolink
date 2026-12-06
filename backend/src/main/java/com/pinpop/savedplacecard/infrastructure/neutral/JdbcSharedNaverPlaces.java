package com.pinpop.savedplacecard.infrastructure.neutral;

import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.*;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Immutable Local-only shared snapshots on the existing owner-locked transaction/connection. */
final class JdbcSharedNaverPlaces {
    private final JdbcClient jdbc;
    JdbcSharedNaverPlaces(JdbcClient jdbc){this.jdbc=jdbc;}
    void lock(List<NaverPublicPlaceIdentity.Tuple> tuples) {
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw rejected(Code.UNAVAILABLE);
        var sorted=new TreeMap<String,NaverPublicPlaceIdentity.Tuple>();
        for(var tuple:tuples){var old=sorted.putIfAbsent(tuple.publicId().value().toString(),tuple);if(old!=null&&!old.equals(tuple))throw rejected(Code.IDENTITY_CONFLICT);}
        for(var tuple:sorted.values()) {
            jdbc.sql("""
                insert into pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address)
                values(:id,:version,:title,:kind,:address) on conflict do nothing
                """).param("id",tuple.publicId().value()).param("version",NaverPublicPlaceIdentity.KEY_VERSION).param("title",tuple.title())
                .param("kind",tuple.addressKind().name()).param("address",tuple.fullAddress()).update();
            boolean same=jdbc.sql("""
                select key_version=:version and normalized_title=:title and address_kind=:kind and normalized_full_address=:address
                from pinpop.naver_public_places where id=:id for update
                """).param("id",tuple.publicId().value()).param("version",NaverPublicPlaceIdentity.KEY_VERSION).param("title",tuple.title())
                .param("kind",tuple.addressKind().name()).param("address",tuple.fullAddress()).query(Boolean.class).optional().orElse(false);
            if(!same)throw rejected(Code.IDENTITY_CONFLICT);
        }
    }
    Optional<SharedObservation> current(NaverPublicPlaceIdentity.PublicPlaceId id) {
        return jdbc.sql("""
            select o.* from pinpop.naver_public_places p join pinpop.naver_public_place_observations o
              on o.id=p.current_observation_id and o.public_place_id=p.id and o.observed_at=p.current_observed_at where p.id=:id
            """).param("id",id.value()).query((rs,index)->new SharedObservation(rs.getObject("id",UUID.class),
                new Observation(rs.getString("name"),rs.getString("provider_category_raw"),rs.getString("library_category"),rs.getString("category_policy_version"),
                    rs.getString("road_address"),rs.getString("lot_address"),rs.getBigDecimal("longitude"),rs.getBigDecimal("latitude"),rs.getString("coordinate_kind"),
                    rs.getString("website_url"),rs.getString("observed_place_url"),"NAVER_LOCAL",HexFormat.of().formatHex(rs.getBytes("observation_digest")),rs.getTimestamp("observed_at").toInstant()),
                new Right("NAVER_LOCAL",rs.getString("rights_profile_id"),HexFormat.of().formatHex(rs.getBytes("rights_profile_digest")),
                    List.of((String[])rs.getArray("effective_field_allowlist").getArray()),rs.getTimestamp("valid_until").toInstant(),rs.getTimestamp("retention_deadline").toInstant()))).optional();
    }
    UUID share(NaverPublicPlaceIdentity.Tuple tuple,Observation observation,Right right) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()||!"NAVER_LOCAL".equals(observation.evidenceKind())||!"NAVER_LOCAL".equals(right.source())
                ||observation.coordinateKind()!=null&&!"NAVER_POI".equals(observation.coordinateKind())
                ||!tuple.equals(NaverPublicPlaceIdentity.fromProjection(observation.name(),observation.roadAddress(),observation.lotAddress())))throw rejected(Code.IDENTITY_CONFLICT);
        UUID observationId=UUID.randomUUID();
        jdbc.sql("""
            insert into pinpop.naver_public_place_observations(id,public_place_id,name,road_address,lot_address,provider_category_raw,
                library_category,category_policy_version,longitude,latitude,coordinate_kind,website_url,observed_place_url,observation_digest,
                observed_at,rights_profile_id,rights_profile_digest,effective_field_allowlist,valid_until,retention_deadline)
            values(:id,:place,:name,:road,:lot,:category,:library,:policy,:lng,:lat,:kind,:website,:url,:digest,:observed,:profile,:revision,
                cast(:fields as text[]),:valid,:retention)
            on conflict(public_place_id,observation_digest,observed_at,rights_profile_digest) do nothing
            """).param("id",observationId).param("place",tuple.publicId().value()).param("name",observation.name()).param("road",observation.roadAddress())
            .param("lot",observation.lotAddress()).param("category",observation.providerCategoryRaw()).param("library",observation.libraryCategory())
            .param("policy",observation.categoryPolicyVersion()).param("lng",observation.longitude()).param("lat",observation.latitude()).param("kind",observation.coordinateKind())
            .param("website",observation.websiteUrl()).param("url",observation.observedPlaceUrl()).param("digest",HexFormat.of().parseHex(observation.observationDigest()))
            .param("observed",Timestamp.from(observation.observedAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS))).param("profile",right.rightsProfileId()).param("revision",HexFormat.of().parseHex(right.rightsProfileDigest()))
            .param("fields","{"+String.join(",",right.effectiveFieldAllowlist())+"}").param("valid",Timestamp.from(right.validUntil().truncatedTo(java.time.temporal.ChronoUnit.MICROS))).param("retention",Timestamp.from(right.retentionDeadline().truncatedTo(java.time.temporal.ChronoUnit.MICROS))).update();
        UUID actual=jdbc.sql("""
            select id from pinpop.naver_public_place_observations where public_place_id=:place and observation_digest=:digest
                and observed_at=:observed and rights_profile_digest=:revision
            """).param("place",tuple.publicId().value()).param("digest",HexFormat.of().parseHex(observation.observationDigest()))
            .param("observed",Timestamp.from(observation.observedAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS))).param("revision",HexFormat.of().parseHex(right.rightsProfileDigest())).query(UUID.class).single();
        jdbc.sql("""
            update pinpop.naver_public_places p set current_observation_id=:observation,current_observed_at=:observed
            where p.id=:place and (p.current_observation_id is null or p.current_observed_at<:observed
                or (p.current_observed_at=:observed and (select observation_digest from pinpop.naver_public_place_observations where id=p.current_observation_id)<:digest))
            """).param("place",tuple.publicId().value()).param("observation",actual).param("observed",Timestamp.from(observation.observedAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS)))
            .param("digest",HexFormat.of().parseHex(observation.observationDigest())).update();
        return actual;
    }
    private static Rejected rejected(Code code){return new Rejected(code);}
}
