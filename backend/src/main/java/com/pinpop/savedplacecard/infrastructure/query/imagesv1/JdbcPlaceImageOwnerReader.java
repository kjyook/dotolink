package com.pinpop.savedplacecard.infrastructure.query.imagesv1;

import java.util.List;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.out.query.imagesv1.PlaceImageOwnerReader;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcPlaceImageOwnerReader implements PlaceImageOwnerReader {
    private final JdbcClient jdbc;
    public JdbcPlaceImageOwnerReader(JdbcClient jdbc) { this.jdbc = jdbc; }
    @Override public List<Card> ownedActive(UUID ownerId, List<UUID> cardIds) {
        return jdbc.sql("""
                SELECT id, provider_place_fk FROM pinpop.user_place_cards
                WHERE user_id = :owner AND storage_state = 'ACTIVE' AND id IN (:cards)
                """).param("owner", ownerId).param("cards", cardIds)
                .query((rs, index) -> new Card(rs.getObject("id", UUID.class), rs.getObject("provider_place_fk", UUID.class))).list();
    }
}
