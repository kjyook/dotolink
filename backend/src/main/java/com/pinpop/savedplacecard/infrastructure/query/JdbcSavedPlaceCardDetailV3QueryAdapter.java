package com.pinpop.savedplacecard.infrastructure.query;

import java.util.Optional;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV3QueryRepository;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcSourceInformationRepository;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Executed in one read-only repeatable-read snapshot, independent of either producer flag. */
public final class JdbcSavedPlaceCardDetailV3QueryAdapter implements SavedPlaceCardDetailV3QueryRepository {
    private final JdbcClient jdbc;
    private final SavedPlaceCardDetailV2QueryRepository inherited;
    private final JdbcSourceInformationRepository information;
    public JdbcSavedPlaceCardDetailV3QueryAdapter(JdbcClient jdbc, SavedPlaceCardDetailV2QueryRepository inherited) {
        this.jdbc = jdbc; this.inherited = inherited; this.information = new JdbcSourceInformationRepository(jdbc);
    }
    @Override public Optional<DetailRecord> find(UUID ownerId, UUID cardId) { return find(ownerId, cardId, false); }
    @Override public Optional<DetailRecord> find(UUID ownerId, UUID cardId, boolean includeMapSaved) {
        var origin = jdbc.sql("select place_origin from pinpop.user_place_cards where id=:card and user_id=:owner and storage_state='ACTIVE'")
                .param("card", cardId).param("owner", ownerId).query(String.class).optional();
        if (origin.isEmpty()) return Optional.empty();
        if (origin.get().equals("KAKAO")) return inherited.findDetailV2(ownerId, cardId, includeMapSaved)
                .map(record -> new Kakao(record, information.selected(ownerId, cardId)));
        if (!origin.get().equals("USER_CONFIRMED")) throw new IllegalArgumentException("Stored place origin unavailable");
        return jdbc.sql("""
            select c.*, s.normalized_url from pinpop.user_place_cards c
            join pinpop.user_place_card_sources link on link.card_id=c.id and link.user_id=c.user_id
                and link.source_id=c.representative_source_id and link.place_origin='USER_CONFIRMED'
            join pinpop.user_sources s on s.id=link.source_id and s.user_id=link.user_id and s.platform='INSTAGRAM'
            where c.id=:card and c.user_id=:owner and c.storage_state='ACTIVE' and c.place_origin='USER_CONFIRMED'
            """).param("card", cardId).param("owner", ownerId).query((row, index) -> (DetailRecord) new Personal(
                    new Card(cardId,
                        row.getTimestamp("saved_at").toInstant(), row.getTimestamp("last_saved_at").toInstant(), row.getTimestamp("updated_at").toInstant(), row.getLong("revision")),
                    row.getString("normalized_url"), new UserConfirmedPlace(row.getObject("user_confirmed_draft_id", UUID.class),
                        row.getString("user_confirmed_name"), row.getString("user_confirmed_address"), row.getString("user_confirmed_longitude"),
                        row.getString("user_confirmed_latitude"), row.getString("user_confirmed_note")), row.getTimestamp("user_confirmed_at").toInstant()))
                .optional();
    }
}
