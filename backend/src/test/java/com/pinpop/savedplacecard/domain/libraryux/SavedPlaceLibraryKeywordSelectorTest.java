package com.pinpop.savedplacecard.domain.libraryux;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentJob;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentSnapshot;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.FactKeyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.JobStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.SnapshotStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5Keyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5SourceContext;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryKeywordSelectorTest {

	private static final UUID PLACE = UUID.fromString("10000000-0000-4000-8000-000000000195");

	@Test
	void keepsFortyFiveDistinctV6ValuesThenFillsFromTheSelectedV5Group() {
		List<FactKeyword> facts = new ArrayList<>();
		for (int item = 0; item < 15; item++) {
			for (int ordinal = 1; ordinal <= 3; ordinal++) {
				facts.add(new FactKeyword(item, ordinal, "v6-" + item + "-" + ordinal));
			}
		}
		List<String> selected = SavedPlaceLibraryKeywordSelector.select(
				PLACE, graph(facts), List.of(context(true,
						"v6-0-1", "v5-1", "v5-2", "v5-3", "v5-4")));

		assertThat(selected).hasSize(49);
		assertThat(selected.subList(0, 3)).containsExactly("v6-0-1", "v6-0-2", "v6-0-3");
		assertThat(selected.subList(45, 49)).containsExactly("v5-1", "v5-2", "v5-3", "v5-4");
	}

	@Test
	void usesTheChosenV5GroupInOrdinalOrderAndPreservesV5OnlyEqualStrings() {
		V5SourceContext representative = context(true, "서울 맛집", "  서울   맛집  ", "서울 맛집");

		List<String> selected = SavedPlaceLibraryKeywordSelector.select(
				PLACE, EnrichmentGraph.absent(), List.of(representative));

		assertThat(selected).containsExactly(
				"서울 맛집", "  서울   맛집  ", "서울 맛집");
	}

	@Test
	void failedEnrichmentFallsBackToV5WithoutInventingFactKeywords() {
		UUID jobId = UUID.fromString("20000000-0000-4000-8000-000000000195");
		EnrichmentGraph failed = new EnrichmentGraph(
				new EnrichmentJob(jobId, PLACE, 1, JobStatus.FAILED), List.of());

		assertThat(SavedPlaceLibraryKeywordSelector.select(
				PLACE, failed, List.of(context(true, "원문 키워드"))))
				.containsExactly("원문 키워드");
	}

    @Test void sourceFirstPreservesOriginalTextDeduplicatesAndKeepsLegacyOrderIndependent() {
        var own=List.of("  Coffee  ","원문 키워드"," ","가".repeat(22));
        var shared=List.of("ＣＯＦＦＥＥ","보강 키워드","원문 키워드");
        assertThat(SavedPlaceLibraryKeywordSelector.sourceFirst(own,shared))
            .containsExactly("  Coffee  ","원문 키워드","보강 키워드");
        assertThat(SavedPlaceLibraryKeywordSelector.sourceFirst(own,List.of()))
            .containsExactly("  Coffee  ","원문 키워드");
        assertThat(SavedPlaceLibraryKeywordSelector.neutral(shared,own)).startsWith("ＣＯＦＦＥＥ","보강 키워드");
        assertThat(SavedPlaceLibraryKeywordSelector.sourceFirst(List.of("원문"),
            java.util.stream.IntStream.range(0,60).mapToObj(i->"보강"+i).toList())).hasSize(50).startsWith("원문");
    }

	private static EnrichmentGraph graph(List<FactKeyword> facts) {
		UUID jobId = UUID.fromString("20000000-0000-4000-8000-000000000195");
		return new EnrichmentGraph(new EnrichmentJob(jobId, PLACE, 1, JobStatus.READY),
				List.of(new EnrichmentSnapshot(
						UUID.fromString("30000000-0000-4000-8000-000000000195"),
						jobId, PLACE, 1, SnapshotStatus.READY, facts)));
	}

	private static V5SourceContext context(boolean representative, String... values) {
		List<V5Keyword> keywords = new ArrayList<>();
		for (int index = 0; index < values.length; index++) {
			keywords.add(new V5Keyword(index + 1, values[index]));
		}
		return new V5SourceContext(
				UUID.fromString("40000000-0000-4000-8000-000000000195"),
				Instant.parse("2026-09-11T00:00:00.000000Z"), representative, keywords);
	}
}
