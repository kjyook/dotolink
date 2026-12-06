package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SourceEntryRolesTest {

	@Test
	void monthAndFloorAtLineStartDoNotTurnAnIncidentalAsideIntoAPlaceList() {
		String aside = "또 하나 기대되는 소식\n9월 말 별도카페도\n오픈 예정이에요";
		String caption = "주인공카페\n3층은 조용한 공간이에요.\n\n" + aside;
		var roles = SourceEntryRoles.validate(root(aside), caption);
		assertThat(roles.excludedIndexes()).containsExactly(1);
		assertThat(roles.mentions()).hasSize(1);
		assertThat(roles.mentions().getFirst().name()).isEqualTo("별도카페");
	}

	@Test
	void actualNumberedPlaceListsKeepTheirFutureEntries() {
		String aside = "또 하나 별도카페도 오픈 예정이에요";
		for (String marker : List.of("①", "➊", "1.", "1)", "10.")) {
			var roles = SourceEntryRoles.validate(root(aside), marker + " 주인공카페\n" + aside);
			assertThat(roles.excludedIndexes()).as(marker).isEmpty();
			assertThat(roles.mentions()).as(marker).isEmpty();
		}
	}

	private static tools.jackson.databind.JsonNode root(String aside) {
		var root = SourceContextV2Responses.root(List.of(
				SourceContextV2Responses.place("주인공카페", "주인공카페"),
				SourceContextV2Responses.place("별도카페", "별도카페")));
		root.put("nonCandidateMentions", List.of(Map.of(
				"kind", "INCIDENTAL_FUTURE_PLACE",
				"placeName", SourceContextV2Responses.field("별도카페", "별도카페"),
				"relatedPlaceName", SourceContextV2Responses.field(null, null),
				"roleEvidenceQuote", aside, "scopeEvidenceQuote", aside)));
		return CollectionContextJson.canonicalMapper().readTree(SourceContextV2Responses.json(root));
	}
}
