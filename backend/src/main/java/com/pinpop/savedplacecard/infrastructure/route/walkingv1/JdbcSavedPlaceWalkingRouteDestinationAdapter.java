package com.pinpop.savedplacecard.infrastructure.route.walkingv1;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationReadFailure;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationReadFailure.Kind;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** One owner-filtered SELECT over existing card and current Kakao snapshot state. */
public final class JdbcSavedPlaceWalkingRouteDestinationAdapter
		implements SavedPlaceWalkingRouteDestinationRepository {

	static final String FIND_SQL = """
			select snapshot.longitude, snapshot.latitude
			from pinpop.user_place_cards card
			join pinpop.provider_places place
			  on place.id = card.provider_place_fk
			 and place.provider = 'KAKAO'
			join pinpop.provider_place_snapshots snapshot
			  on snapshot.id = place.current_snapshot_id
			 and snapshot.provider_place_fk = place.id
			where card.id = :card_id
			  and card.user_id = :owner_id
			  and card.storage_state = 'ACTIVE'
			""";

	private final JdbcClient jdbc;

	public JdbcSavedPlaceWalkingRouteDestinationAdapter(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	@Override
	public Optional<Destination> findActiveOwnerDestination(UUID ownerId, UUID cardId) {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(cardId, "cardId");
		try {
			return this.jdbc.sql(FIND_SQL)
					.param("owner_id", ownerId)
					.param("card_id", cardId)
					.query(this::destination)
					.optional();
		}
		catch (DataAccessException failure) {
			Kind kind = failure instanceof DataAccessResourceFailureException
					|| failure instanceof TransientDataAccessException
					|| failure instanceof RecoverableDataAccessException
							? Kind.TEMPORARY : Kind.INTERNAL;
			throw new SavedPlaceWalkingRouteDestinationReadFailure(kind, failure);
		}
	}

    @Override public Optional<Destination> findActivePrivateDestination(UUID owner,UUID card){
        try{return jdbc.sql("select cast(user_confirmed_longitude as numeric) longitude,cast(user_confirmed_latitude as numeric) latitude from pinpop.user_place_cards where user_id=:owner and id=:card and place_origin='USER_CONFIRMED' and storage_state='ACTIVE'").param("owner",owner).param("card",card).query(this::destination).optional();}
        catch(DataAccessException unavailable){throw new SavedPlaceWalkingRouteDestinationReadFailure(Kind.TEMPORARY,unavailable);}
    }
	private Destination destination(ResultSet rows, int rowNumber) throws SQLException {
		return new Destination(
				coordinate(rows.getBigDecimal("longitude"), -180, 180),
				coordinate(rows.getBigDecimal("latitude"), -90, 90));
	}

	private static double coordinate(BigDecimal value, double minimum, double maximum) {
		if (value == null) {
			throw new IllegalStateException("walking route destination coordinate is missing");
		}
		double coordinate = value.doubleValue();
		if (!Double.isFinite(coordinate) || coordinate < minimum || coordinate > maximum) {
			throw new IllegalStateException("walking route destination coordinate is invalid");
		}
		return coordinate == 0.0d ? 0.0d : coordinate;
	}
}
