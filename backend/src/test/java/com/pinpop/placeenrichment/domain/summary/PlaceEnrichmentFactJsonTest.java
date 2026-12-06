package com.pinpop.placeenrichment.domain.summary;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import com.pinpop.placeenrichment.domain.persistence.CanonicalJson;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.research.ResearchFact;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Availability;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Day;
import com.pinpop.placeenrichment.domain.research.ResearchFact.DayHours;
import com.pinpop.placeenrichment.domain.research.ResearchFact.HoursStatus;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Parking;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Predicate;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceBasis;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceRange;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RepresentativeMenu;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SignatureFeature;

import org.junit.jupiter.api.Test;

class PlaceEnrichmentFactJsonTest {

	@Test
	void everyClosedFactShapeProducesCanonicalPersistenceBytes() {
		List<ResearchFact.Value> values = List.of(
				new SignatureFeature("말차", Predicate.SELLS),
				new RepresentativeMenu("라떼"),
				new Parking(Availability.AVAILABLE),
				new PriceRange("KRW", 10_000L, 20_000L, PriceBasis.ITEM, "라떼"),
				new ResearchFact.BusinessHours("Asia/Seoul",
						Arrays.stream(Day.values()).map(day -> new DayHours(
								day, HoursStatus.NOT_STATED, List.of(), List.of())).toList(),
						List.of()));

		assertThat(values.stream().map(PlaceEnrichmentFactJson::encode).toList())
				.extracting(PlaceEnrichmentFactJson.Encoded::type)
				.containsExactly(FactType.SIGNATURE_FEATURE, FactType.REPRESENTATIVE_MENU,
						FactType.PARKING, FactType.PRICE_RANGE, FactType.BUSINESS_HOURS);
		values.stream().map(PlaceEnrichmentFactJson::encode).forEach(encoded ->
				assertThat(CanonicalJson.factDigest(encoded.type(), encoded.json())).hasSize(32));
	}
}
