package com.pinpop.savedplacecard.infrastructure.route.walkingv1;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class JdbcSavedPlaceWalkingRouteDestinationAdapterSqlTest {

	@Test
	void queryIsOwnerActiveCurrentKakaoAndSelectOnly() {
		String sql = JdbcSavedPlaceWalkingRouteDestinationAdapter.FIND_SQL.toLowerCase();
		assertThat(sql)
				.contains("card.user_id = :owner_id")
				.contains("card.id = :card_id")
				.contains("card.storage_state = 'active'")
				.contains("place.provider = 'kakao'")
				.contains("snapshot.id = place.current_snapshot_id")
				.contains("snapshot.provider_place_fk = place.id")
				.doesNotContain(" insert ", " update ", " delete ", " merge ");
	}
}
