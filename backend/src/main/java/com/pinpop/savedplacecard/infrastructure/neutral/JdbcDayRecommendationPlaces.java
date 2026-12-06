package com.pinpop.savedplacecard.infrastructure.neutral;

import com.pinpop.savedplacecard.application.port.out.recommendation.DayRecommendationPlacesStore;
import com.pinpop.savedplacecard.application.port.out.courseprojection.CoursePlaceProjectionRepository.Card;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.SharedObservation;
import com.pinpop.savedplacecard.infrastructure.courseprojection.JdbcCoursePlaceProjectionRepository;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcDayRecommendationPlaces implements DayRecommendationPlacesStore {
    private final JdbcClient jdbc;
    public JdbcDayRecommendationPlaces(JdbcClient jdbc){this.jdbc=jdbc;}
    public List<Card> owned(UUID owner,UUID epoch) {
        var ids=jdbc.sql("select id from pinpop.user_place_cards where user_id=:owner and data_epoch=:epoch and storage_state='ACTIVE' and (place_origin='USER_CONFIRMED' or place_origin='NAVER' and neutral_observation_id is not null) order by id")
            .param("owner",owner).param("epoch",epoch).query(UUID.class).list();
        var result=new ArrayList<Card>();var reader=new JdbcCoursePlaceProjectionRepository(jdbc);
        for(int offset=0;offset<ids.size();offset+=500)result.addAll(reader.read(owner,ids.subList(offset,Math.min(ids.size(),offset+500)),false,true));
        return result;
    }
    public Map<UUID,SharedObservation> shared(){
        var result=new LinkedHashMap<UUID,SharedObservation>();
        jdbc.sql("""
            select o.* from pinpop.naver_public_places p join pinpop.naver_public_place_observations o
              on o.id=p.current_observation_id and o.public_place_id=p.id and o.observed_at=p.current_observed_at order by p.id
            """).query((rs,index)->{
                var observation=new Observation(rs.getString("name"),rs.getString("provider_category_raw"),rs.getString("library_category"),rs.getString("category_policy_version"),
                    rs.getString("road_address"),rs.getString("lot_address"),rs.getBigDecimal("longitude"),rs.getBigDecimal("latitude"),rs.getString("coordinate_kind"),
                    rs.getString("website_url"),rs.getString("observed_place_url"),"NAVER_LOCAL",HexFormat.of().formatHex(rs.getBytes("observation_digest")),rs.getTimestamp("observed_at").toInstant());
                var right=new Right("NAVER_LOCAL",rs.getString("rights_profile_id"),HexFormat.of().formatHex(rs.getBytes("rights_profile_digest")),
                    List.of((String[])rs.getArray("effective_field_allowlist").getArray()),rs.getTimestamp("valid_until").toInstant(),rs.getTimestamp("retention_deadline").toInstant());
                result.put(rs.getObject("public_place_id",UUID.class),new SharedObservation(rs.getObject("id",UUID.class),observation,right));return true;
            }).list();
        return result;
    }
    public Set<UUID> activeCards(UUID owner,UUID epoch,List<UUID> ids){
        if(ids.isEmpty())return Set.of();
        return new HashSet<>(jdbc.sql("select id from pinpop.user_place_cards where user_id=:owner and data_epoch=:epoch and storage_state='ACTIVE' and id in (:ids)")
            .param("owner",owner).param("epoch",epoch).param("ids",ids).query(UUID.class).list());
    }
    public Set<UUID> existingPublic(List<UUID> ids){
        if(ids.isEmpty())return Set.of();return new HashSet<>(jdbc.sql("select id from pinpop.naver_public_places where id in (:ids)").param("ids",ids).query(UUID.class).list());
    }
}
