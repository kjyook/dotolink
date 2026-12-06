package com.pinpop.savedplacecard.infrastructure.libraryux;

import com.pinpop.placeidentity.application.port.in.NaverServicePolicy;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source;
import com.pinpop.savedplacecard.application.port.out.query.RetentionSavedPlaceRepository;
import com.pinpop.savedplacecard.domain.RetentionSavedPlace;
import com.pinpop.savedplacecard.infrastructure.neutral.NeutralStoredRights;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcRetentionSavedPlaces implements RetentionSavedPlaceRepository {

    private static final String NEUTRAL_SCOPE = """
        from pinpop.user_place_cards card
        where card.user_id = :owner_id and card.storage_state = 'ACTIVE'
          and (card.place_origin <> 'NAVER' or exists (
              select 1 from pinpop.place_runtime_state runtime where runtime.epoch = card.data_epoch))
        """ + " and " + JdbcNeutralLibrarySql.INCLUSIVE_ORIGINS + " and " + JdbcNeutralLibrarySql.ELIGIBLE;

    private final JdbcClient jdbc;
    private final LibraryProfile profile;

    public JdbcRetentionSavedPlaces(JdbcClient jdbc, LibraryProfile profile) {
        this.jdbc = jdbc;
        this.profile = profile;
    }

    public record LibraryProfile(boolean neutral, boolean maps, boolean userConfirmed, boolean tiktok) {
        public static LibraryProfile neutral(boolean tiktok) {
            return new LibraryProfile(true, true, true, tiktok);
        }

        public static LibraryProfile legacy(boolean maps, boolean userConfirmed) {
            return new LibraryProfile(false, maps, userConfirmed, false);
        }
    }

    private JdbcClient.StatementSpec ownerQuery(String sql, UUID owner) {
        var statement = this.jdbc.sql(sql).param("owner_id", owner)
            .param("include_map_saved", this.profile.maps()).param("include_user_confirmed", this.profile.userConfirmed());
        return this.profile.neutral() ? statement.param("tiktok", this.profile.tiktok()).param("youtube", false) : statement;
    }

    private String scope() {
        return this.profile.neutral() ? NEUTRAL_SCOPE : JdbcSavedPlaceLibraryRepository.INCLUSIVE_CARD_SCOPE;
    }

    @Override
    public Optional<RetentionSavedPlace> latest(UUID owner) {
        return ownerQuery("""
            select selected.id, public_observation.name as public_name,
                public_observation.rights_profile_id, public_observation.rights_profile_digest,
                public_observation.effective_field_allowlist, public_observation.valid_until, public_observation.retention_deadline,
                rights.bindings::text, rights.binding_digest, statement_timestamp() as checked_at
            from (
                select card.id, card.user_id, card.data_epoch, card.neutral_place_id, card.neutral_observation_id
            """ + scope() + """
                order by card.last_saved_at desc, card.id desc limit 1
            ) selected
            left join pinpop.place_identities identity
              on (identity.id, identity.owner_id, identity.data_epoch) =
                 (selected.neutral_place_id, selected.user_id, selected.data_epoch)
            left join pinpop.place_observations observation
              on (observation.id, observation.owner_id, observation.data_epoch, observation.place_id) =
                 (selected.neutral_observation_id, selected.user_id, selected.data_epoch, identity.id)
            left join pinpop.place_observation_rights rights
              on (rights.id, rights.owner_id, rights.data_epoch) =
                 (observation.rights_id, selected.user_id, selected.data_epoch)
            left join pinpop.naver_public_place_observations public_observation
              on public_observation.id = observation.public_observation_id
             and public_observation.public_place_id = identity.public_place_id
             and identity.status = 'CONFIRMED'
             and 'name' = any(public_observation.effective_field_allowlist)
            """, owner)
            .query((rs, row) -> new RetentionSavedPlace(rs.getObject("id", UUID.class), authorizedName(rs))).optional();
    }

    private static String authorizedName(ResultSet row) throws SQLException {
        String name = row.getString("public_name");
        if (name == null) return null;
        var now = row.getObject("checked_at", OffsetDateTime.class).toInstant();
        var publicRights = new RightsBinding(Source.NAVER_LOCAL, row.getString("rights_profile_id"),
            HexFormat.of().formatHex(row.getBytes("rights_profile_digest")),
            List.of((String[]) row.getArray("effective_field_allowlist").getArray()),
            row.getObject("valid_until", OffsetDateTime.class).toInstant(),
            row.getObject("retention_deadline", OffsetDateTime.class).toInstant());
        if (!NaverServicePolicy.active(publicRights, now)) return null;
        var ownerRights = NeutralStoredRights.parse(row.getString("bindings"), row.getBytes("binding_digest"));
        return ownerRights.stream().map(right -> right.identityBinding()).anyMatch(right ->
            right.source() == Source.NAVER_LOCAL && right.effectiveFieldAllowlist().contains("name")
                && NaverServicePolicy.active(right, now)) ? name : null;
    }

    @Override
    public boolean isVisible(UUID owner, UUID card) {
        return ownerQuery("select exists (select 1 " + scope() + " and card.id = :card)", owner)
            .param("card", card).query(Boolean.class).single();
    }
}
