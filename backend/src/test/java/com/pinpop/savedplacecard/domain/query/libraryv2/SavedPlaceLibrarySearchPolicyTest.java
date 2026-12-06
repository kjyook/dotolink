package com.pinpop.savedplacecard.domain.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentJob;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentSnapshot;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.FactKeyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.JobStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.SnapshotStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.Candidate;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.SearchOrigin;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.StorageState;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.V5SearchTerm;
import org.junit.jupiter.api.Test;

class SavedPlaceLibrarySearchPolicyTest {

	private static final UUID OWNER = id("00000000-0000-4000-8000-000000000191");
	private static final UUID OTHER_OWNER = id("00000000-0000-4000-8000-000000000192");
	private static final UUID CARD = id("10000000-0000-4000-8000-000000000191");
	private static final UUID PLACE = id("20000000-0000-4000-8000-000000000191");
	private static final UUID JOB = id("30000000-0000-4000-8000-000000000191");
	private static final UUID SNAPSHOT = id("40000000-0000-4000-8000-000000000191");

	@Test
	void keepsEveryKakaoAndV5MatchWhenTerminalV6IsAdded() {
		var kakao = SavedPlaceLibrarySearchPolicy.specification(
				OWNER, SavedPlaceLibrarySearchNormalizer.query("카카오"));
		var v5 = SavedPlaceLibrarySearchPolicy.specification(
				OWNER, SavedPlaceLibrarySearchNormalizer.query("캡션"));
		Candidate before = candidate(OWNER, StorageState.ACTIVE,
				"카카오 카페", List.of(new V5SearchTerm(
						SearchOrigin.V5_PLACE_CONTEXT_KEYWORD, "캡션 키워드")),
				EnrichmentGraph.absent());
		Candidate after = candidate(OWNER, StorageState.ACTIVE,
				"카카오 카페", before.v5Terms(), terminal("팩트 키워드"));

		assertThat(SavedPlaceLibrarySearchPolicy.matches(kakao, before)).isTrue();
		assertThat(SavedPlaceLibrarySearchPolicy.matches(kakao, after)).isTrue();
		assertThat(SavedPlaceLibrarySearchPolicy.matches(v5, before)).isTrue();
		assertThat(SavedPlaceLibrarySearchPolicy.matches(v5, after)).isTrue();
		assertThat(SavedPlaceLibrarySearchPolicy.matchingOrigins(v5, after))
				.containsExactly(SearchOrigin.V5_PLACE_CONTEXT_KEYWORD);
	}

	@Test
	void terminalV6AddsAMatchWithoutBypassingOwnerOrActiveCard() {
		var query = SavedPlaceLibrarySearchPolicy.specification(
				OWNER, SavedPlaceLibrarySearchNormalizer.query("팩트"));
		Candidate terminal = candidate(OWNER, StorageState.ACTIVE,
				"다른 이름", List.of(), terminal("팩트 키워드"));

		assertThat(SavedPlaceLibrarySearchPolicy.matchingOrigins(query, terminal))
				.containsExactly(SearchOrigin.V6_SUMMARY_KEYWORD);
		assertThat(SavedPlaceLibrarySearchPolicy.matches(query,
				candidate(OTHER_OWNER, StorageState.ACTIVE, "다른 이름", List.of(),
						terminal("팩트 키워드")))).isFalse();
		assertThat(SavedPlaceLibrarySearchPolicy.matches(query,
				candidate(OWNER, StorageState.ARCHIVED, "다른 이름", List.of(),
						terminal("팩트 키워드")))).isFalse();
	}

	@Test
	void absentQueryMeansNoSearchPredicateForAnOwnedActiveCard() {
		var noQuery = SavedPlaceLibrarySearchPolicy.specification(OWNER, null);

		assertThat(SavedPlaceLibrarySearchPolicy.matches(noQuery,
				candidate(OWNER, StorageState.ACTIVE, "무관", List.of(),
						EnrichmentGraph.absent()))).isTrue();
		assertThat(SavedPlaceLibrarySearchPolicy.matches(noQuery,
				candidate(OTHER_OWNER, StorageState.ACTIVE, "무관", List.of(),
						EnrichmentGraph.absent()))).isFalse();
	}

	@Test
	void allowlistContainsOnlyKakaoV5ProjectionAndTerminalV6KeywordOrigins() {
		assertThat(SavedPlaceLibrarySearchPolicy.allowedOrigins()).containsExactlyInAnyOrder(
				SearchOrigin.KAKAO_PLACE_NAME,
				SearchOrigin.V5_SOURCE_PRESENTATION_TITLE,
				SearchOrigin.V5_SOURCE_PRESENTATION_TAG,
				SearchOrigin.V5_IDENTITY_CONTEXT_PLACE_NAME,
				SearchOrigin.V5_PLACE_CONTEXT_KEYWORD,
				SearchOrigin.V6_SUMMARY_KEYWORD);
		assertThatThrownBy(() -> new SavedPlaceLibrarySearchPolicy.Specification(
				OWNER, null, Set.of(SearchOrigin.KAKAO_PLACE_NAME)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new V5SearchTerm(
				SearchOrigin.V6_SUMMARY_KEYWORD, "금지"))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static Candidate candidate(
			UUID owner,
			StorageState state,
			String kakaoName,
			List<V5SearchTerm> terms,
			EnrichmentGraph graph) {
		return new Candidate(owner, CARD, PLACE, state, kakaoName, terms, graph);
	}

	private static EnrichmentGraph terminal(String keyword) {
		return new EnrichmentGraph(
				new EnrichmentJob(JOB, PLACE, 1, JobStatus.READY),
				List.of(new EnrichmentSnapshot(SNAPSHOT, JOB, PLACE, 1,
						SnapshotStatus.READY, List.of(new FactKeyword(0, 1, keyword)))));
	}

	private static UUID id(String value) {
		return UUID.fromString(value);
	}
}
