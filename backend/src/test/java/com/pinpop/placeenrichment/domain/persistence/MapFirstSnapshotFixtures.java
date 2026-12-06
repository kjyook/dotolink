package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;

/** Synthetic derived values; no credential or real restaurant content. */
public final class MapFirstSnapshotFixtures {
	private MapFirstSnapshotFixtures() { }
	public static MapFirstSnapshot ready(UUID job, UUID place, Instant observedAt) {
		UUID map = UUID.randomUUID(), web = UUID.randomUUID();
		return new MapFirstSnapshot(UUID.randomUUID(), job, place, "READY", observedAt,
				List.of(new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.MENU, "합성 메뉴", List.of(map)),
						new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.PRICE, "합성 메뉴 5,000원", List.of(map)),
						new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.PARKING, "자체 주차장 없음·인근 유료주차장 이용 가능", List.of(web)),
						new MapFirstSnapshot.Fact(UUID.randomUUID(), Field.BUSINESS_HOURS, "매일 10:00~20:00", List.of(map))),
				List.of(new MapFirstSnapshot.Citation(map, "KAKAO_MAP_PLACE_PAGE", "TAVILY_EXTRACT",
						"https://place.map.kakao.com/123", null, null, observedAt),
						new MapFirstSnapshot.Citation(web, "GENERAL_WEB_PAGE", "TAVILY_EXTRACT",
						"https://example.org/synthetic", "합성 후기", observedAt.minusSeconds(86400), observedAt)),
				IntStream.range(0, 16).mapToObj(i -> new MapFirstSnapshot.Keyword(UUID.randomUUID(), "합성 키워드 " + i, List.of(web))).toList(),
				List.of(new MapFirstSnapshot.Conflict(Field.BUSINESS_HOURS,
						List.of(new MapFirstSnapshot.Alternative("매일 10:00~20:00", List.of(map)),
								new MapFirstSnapshot.Alternative("매일 10:00~21:00", List.of(web))), null, "UNRESOLVED")),
				List.of(new MapFirstSnapshot.Warning("CONFLICT", Field.BUSINESS_HOURS)));
	}
}
