package com.pinpop.savedplacecard.infrastructure.neutral;

import com.pinpop.savedplacecard.application.port.out.sharing.SharedPlaceStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** One owner-scoped statement per call; KAKAO and user-confirmed cards are listed but never resolve to a public place. */
public final class JdbcSharedPlaceStore implements SharedPlaceStore {
    private static final String CARDS = """
        select c.id card_id, c.last_saved_at, c.place_origin,
          case when c.place_origin='NAVER' and c.data_epoch=:epoch and o.identity_scheme='NAVER_LOCAL_PUBLIC_V1'
            and o.evidence_kind='NAVER_LOCAL' then i.public_place_id end public_place_id,
          coalesce(o.name, c.user_confirmed_name, s.place_name) place_name,
          coalesce(o.provider_category_raw, s.category_name) provider_category_raw,
          coalesce(o.library_category, 'OTHER') library_category,
          coalesce(o.road_address, s.road_address_name) road_address,
          coalesce(o.lot_address, s.address_name, c.user_confirmed_address) lot_address
        from pinpop.user_place_cards c
        left join pinpop.place_identities i on i.id=c.neutral_place_id and i.owner_id=c.user_id and i.data_epoch=c.data_epoch
        left join pinpop.place_observations o on o.id=c.neutral_observation_id and o.owner_id=c.user_id and o.place_id=i.id
          and o.data_epoch=c.data_epoch
        left join pinpop.provider_places p on c.place_origin='KAKAO' and p.id=c.provider_place_fk
        left join pinpop.provider_place_snapshots s on s.provider_place_fk=p.id and s.id=p.current_snapshot_id
        where c.user_id=:owner and c.storage_state='ACTIVE'
        """;
    private final JdbcClient jdbc;

    public JdbcSharedPlaceStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override public List<Card> activeCards(UUID owner, UUID epoch, Instant afterSavedAt, UUID afterCardId, int limit) {
        String keyset = afterSavedAt == null ? "" : " and (c.last_saved_at, c.id) < (:after_at, :after_id)";
        var statement = jdbc.sql(CARDS + keyset + " order by c.last_saved_at desc, c.id desc limit :limit")
            .param("owner", owner).param("epoch", epoch).param("limit", limit);
        if (afterSavedAt != null) statement = statement.param("after_at", Timestamp.from(afterSavedAt)).param("after_id", afterCardId);
        return statement.query(JdbcSharedPlaceStore::card).list();
    }

    @Override public Optional<Card> activeCard(UUID owner, UUID epoch, UUID cardId) {
        return jdbc.sql(CARDS + " and c.id=:card").param("owner", owner).param("epoch", epoch).param("card", cardId)
            .query(JdbcSharedPlaceStore::card).optional();
    }

    @Override public Set<UUID> heldPublicIds(UUID owner, UUID epoch, Collection<UUID> publicIds) {
        if (publicIds.isEmpty()) return Set.of();
        return Set.copyOf(new HashSet<>(jdbc.sql("""
            select i.public_place_id from pinpop.place_identities i
            join pinpop.user_place_cards c on c.neutral_place_id=i.id and c.user_id=i.owner_id and c.data_epoch=i.data_epoch
            where i.owner_id=:owner and i.data_epoch=:epoch and i.public_place_id in (:ids) and c.storage_state='ACTIVE'
            """).param("owner", owner).param("epoch", epoch).param("ids", List.copyOf(publicIds)).query(UUID.class).list()));
    }

    @Override public Optional<UUID> activeCardForPublicId(UUID owner, UUID epoch, UUID publicId) {
        return jdbc.sql("""
            select c.id from pinpop.place_identities i
            join pinpop.user_place_cards c on c.neutral_place_id=i.id and c.user_id=i.owner_id and c.data_epoch=i.data_epoch
            where i.owner_id=:owner and i.data_epoch=:epoch and i.public_place_id=:id and c.storage_state='ACTIVE'
            """).param("owner", owner).param("epoch", epoch).param("id", publicId).query(UUID.class).optional();
    }

    private static Card card(ResultSet rs, int row) throws SQLException {
        return new Card(rs.getObject("card_id", UUID.class), rs.getTimestamp("last_saved_at").toInstant(), rs.getString("place_origin"),
            rs.getObject("public_place_id", UUID.class), rs.getString("place_name"), rs.getString("provider_category_raw"),
            rs.getString("library_category"), rs.getString("road_address"), rs.getString("lot_address"));
    }
}
