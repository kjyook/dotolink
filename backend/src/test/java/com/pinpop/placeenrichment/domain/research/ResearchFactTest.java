package com.pinpop.placeenrichment.domain.research;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.pinpop.placeenrichment.domain.research.ResearchFact.Day;
import com.pinpop.placeenrichment.domain.research.ResearchFact.DayHours;
import com.pinpop.placeenrichment.domain.research.ResearchFact.HoursStatus;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Interval;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceBasis;
import com.pinpop.placeenrichment.domain.research.ResearchFact.PriceRange;

class ResearchFactTest {

	@Test
	void priceRangeRequiresTheClosedKrwCurrency() {
		assertThatIllegalArgumentException().isThrownBy(() ->
				new PriceRange("USD", 1_000L, 2_000L, PriceBasis.ITEM, null));
	}

	@Test
	void intervalRequiresCanonicalNextDayAndUnionedContainedShapes() {
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Interval("22:00", "02:00", false));
		assertThatIllegalArgumentException().isThrownBy(() -> new DayHours(
				Day.MON, HoursStatus.OPEN,
				List.of(new Interval("09:00", "12:00", false),
						new Interval("12:00", "18:00", false)),
				List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new DayHours(
				Day.MON, HoursStatus.OPEN,
				List.of(new Interval("09:00", "18:00", false)),
				List.of(new Interval("18:00", "19:00", false))));
	}
}
