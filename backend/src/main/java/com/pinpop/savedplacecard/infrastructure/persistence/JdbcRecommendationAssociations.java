package com.pinpop.savedplacecard.infrastructure.persistence;
import com.pinpop.savedplacecard.application.port.out.recommendation.RecommendationAssociations;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
public final class JdbcRecommendationAssociations implements RecommendationAssociations {
    private final JdbcClient jdbc;
    public JdbcRecommendationAssociations(JdbcClient jdbc){this.jdbc=jdbc;}
    private static final String ROWS="""
        select c.id,c.user_id,c.data_epoch,c.neutral_place_id,i.public_place_id,c.place_origin
        from pinpop.user_place_cards c left join pinpop.place_identities i
            on i.id=c.neutral_place_id and i.owner_id=c.user_id and i.data_epoch=c.data_epoch
        where c.place_origin in ('NAVER','USER_CONFIRMED')
        """;
    @Override public List<Association> page(UUID after,int limit){
        if(limit<1||limit>20)throw new IllegalArgumentException("Recommendation association limit");
        return jdbc.sql(ROWS+" and (cast(:after as uuid) is null or c.id>:after) order by c.id limit :limit")
            .param("after",after,java.sql.Types.OTHER).param("limit",limit).query(this::row).list();
    }
    @Override public Optional<Association> card(UUID owner,UUID card){return jdbc.sql(ROWS+" and c.user_id=:owner and c.id=:card")
        .param("owner",owner).param("card",card).query(this::row).optional();}
    @Override public List<MissingCard> missingPublicCards(UUID epoch){
        return jdbc.sql("""
            select c.id,c.user_id,c.data_epoch,c.neutral_place_id,o.name,o.road_address,o.lot_address
            from pinpop.user_place_cards c join pinpop.place_identities i
              on i.id=c.neutral_place_id and i.owner_id=c.user_id and i.data_epoch=c.data_epoch
            join pinpop.place_observations o on o.id=c.neutral_observation_id and o.place_id=i.id and o.owner_id=c.user_id and o.data_epoch=c.data_epoch
            where c.place_origin='NAVER' and c.storage_state='ACTIVE' and c.data_epoch=:epoch
              and i.public_place_id is null and o.identity_scheme='NAVER_LOCAL_PUBLIC_V1'
            """).param("epoch",epoch).query((r,n)->new MissingCard(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getObject(4,UUID.class),r.getString(5),r.getString(6),r.getString(7))).list();
    }
    private Association row(java.sql.ResultSet r,int n)throws java.sql.SQLException{return new Association(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getObject(4,UUID.class),r.getObject(5,UUID.class),r.getString(6));}
}
