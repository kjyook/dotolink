package com.pinpop.savedplacecard.domain.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentJob;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentSnapshot;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.FactKeyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.JobStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.Namespace;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.SnapshotStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.StoredResultInvariantException;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5Keyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5SourceContext;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryKeywordPolicyTest {

	private static final UUID PLACE = id("00000000-0000-4000-8000-000000000191");
	private static final UUID OTHER_PLACE = id("00000000-0000-4000-8000-000000000192");
	private static final UUID JOB = id("10000000-0000-4000-8000-000000000191");
	private static final UUID SNAPSHOT = id("20000000-0000-4000-8000-000000000191");

	@Test
	void validAbsentNonterminalAndFailedJobsUseTheWholeV5Fallback() {
		List<V5SourceContext> v5 = List.of(context(1, true, "대표", "주차"));

		assertFallback(EnrichmentGraph.absent(), v5, "대표", "주차");
		for (JobStatus status : List.of(JobStatus.PENDING, JobStatus.PROCESSING,
				JobStatus.RETRY_WAIT, JobStatus.FAILED)) {
			assertFallback(graph(status, List.of()), v5, "대표", "주차");
		}
	}

	@Test
	void terminalFactKeywordsAreOrderedExactDedupedAndThreeUseNoV5() {
		EnrichmentGraph graph = terminal(JobStatus.READY, List.of(
				new FactKeyword(2, 1, "세 번째"),
				new FactKeyword(0, 2, "중복"),
				new FactKeyword(0, 1, "첫 번째"),
				new FactKeyword(1, 1, "중복"),
				new FactKeyword(3, 1, "네 번째")));

		var selected = SavedPlaceLibraryKeywordPolicy.select(
				PLACE, graph, List.of(context(1, true, "V5-1", "V5-2", "V5-3")));

		assertThat(selected.namespace()).isEqualTo(Namespace.FACT_DERIVED);
		assertThat(selected.values()).containsExactly("첫 번째", "중복", "세 번째");
	}

	@Test
	void oneOrTwoV6ValuesFillFromV5WithExactCurrentOutputDedupe() {
		var one = SavedPlaceLibraryKeywordPolicy.select(PLACE,
				terminal(JobStatus.PARTIAL, List.of(new FactKeyword(0, 1, "cafe"))),
				List.of(context(1, true, "cafe", "라떼", "라떼", "ＣＡＦＥ")));
		assertThat(one.namespace()).isEqualTo(Namespace.V6_WITH_V5_FILL);
		assertThat(one.values()).containsExactly("cafe", "라떼", "ＣＡＦＥ");

		var two = SavedPlaceLibraryKeywordPolicy.select(PLACE,
				terminal(JobStatus.READY, List.of(
						new FactKeyword(0, 1, "첫째"), new FactKeyword(0, 2, "둘째"))),
				List.of(context(2, true, "둘째", "셋째", "넷째")));
		assertThat(two.namespace()).isEqualTo(Namespace.V6_WITH_V5_FILL);
		assertThat(two.values()).containsExactly("첫째", "둘째", "셋째");
	}

	@Test
	void terminalWithoutEligibleDisplayValueFallsBackButKeepsSearchTerms() {
		String over64Bytes = "가".repeat(22);
		EnrichmentGraph graph = terminal(JobStatus.PARTIAL, List.of(
				new FactKeyword(0, 1, "\t　"),
				new FactKeyword(0, 2, over64Bytes)));

		var selected = SavedPlaceLibraryKeywordPolicy.select(
				PLACE, graph, List.of(context(1, true, "V5")));

		assertThat(selected.namespace()).isEqualTo(Namespace.V5_FALLBACK);
		assertThat(selected.values()).containsExactly("V5");
		assertThat(SavedPlaceLibraryKeywordPolicy.terminalKeywords(PLACE, graph))
				.extracting(FactKeyword::value)
				.containsExactly("\t　", over64Bytes);
	}

	@Test
	void v5ChoosesRepresentativeThenNewestSourceAndPreservesGapsAndEqualValues() {
		V5SourceContext representativeBlank = new V5SourceContext(
				id("30000000-0000-4000-8000-000000000191"), at(0), true,
				List.of(new V5Keyword(2, "\t")));
		V5SourceContext older = new V5SourceContext(
				id("30000000-0000-4000-8000-000000000192"), at(1), false,
				List.of(new V5Keyword(1, "오래됨")));
		V5SourceContext newest = new V5SourceContext(
				id("30000000-0000-4000-8000-000000000193"), at(2), false,
				List.of(new V5Keyword(5, "동일"), new V5Keyword(2, "\t"),
						new V5Keyword(3, "동일"), new V5Keyword(1, "첫째")));

		var other = SavedPlaceLibraryKeywordPolicy.select(
				PLACE, EnrichmentGraph.absent(), List.of(older, newest, representativeBlank));
		assertThat(other.values()).containsExactly("첫째", "동일", "동일");

		var representative = SavedPlaceLibraryKeywordPolicy.select(
				PLACE, EnrichmentGraph.absent(), List.of(older, newest,
						context(9, true, "대표만")));
		assertThat(representative.values()).containsExactly("대표만");
	}

	@Test
	void everyInvalidSnapshotGraphIsClassifiedAsAnInvariant() {
		EnrichmentSnapshot ready = snapshot(SnapshotStatus.READY, PLACE, JOB,
				List.of(new FactKeyword(0, 1, "키워드")));

		assertInvariant(new EnrichmentGraph(null, List.of(ready)));
		assertInvariant(graph(JobStatus.PENDING, List.of(ready)));
		assertInvariant(graph(JobStatus.PROCESSING, List.of(ready)));
		assertInvariant(graph(JobStatus.RETRY_WAIT, List.of(ready)));
		assertInvariant(graph(JobStatus.FAILED, List.of(ready)));
		assertInvariant(graph(JobStatus.READY, List.of()));
		assertInvariant(graph(JobStatus.PARTIAL, List.of()));
		assertInvariant(graph(JobStatus.READY, List.of(ready, ready)));
		assertInvariant(graph(JobStatus.PARTIAL, List.of(ready)));
		assertInvariant(new EnrichmentGraph(
				new EnrichmentJob(JOB, OTHER_PLACE, 1, JobStatus.READY), List.of(ready)));
		assertInvariant(new EnrichmentGraph(
				new EnrichmentJob(JOB, PLACE, 2, JobStatus.READY), List.of(ready)));
		assertInvariant(graph(JobStatus.READY, List.of(
				snapshot(SnapshotStatus.READY, OTHER_PLACE, JOB, List.of()))));
		assertInvariant(graph(JobStatus.READY, List.of(
				snapshot(SnapshotStatus.READY, PLACE,
						id("10000000-0000-4000-8000-000000000192"), List.of()))));
	}

	@Test
	void invalidV5ShapeFailsInsteadOfSilentlyChangingTheFallback() {
		V5SourceContext overlong = new V5SourceContext(
				id("40000000-0000-4000-8000-000000000191"), at(0), true,
				List.of(new V5Keyword(1, "가".repeat(22))));
		assertThatThrownBy(() -> SavedPlaceLibraryKeywordPolicy.select(
				PLACE, EnrichmentGraph.absent(), List.of(overlong)))
				.isInstanceOf(StoredResultInvariantException.class);

		V5SourceContext duplicatedOrdinal = new V5SourceContext(
				id("40000000-0000-4000-8000-000000000192"), at(0), true,
				List.of(new V5Keyword(1, "하나"), new V5Keyword(1, "둘")));
		assertThatThrownBy(() -> SavedPlaceLibraryKeywordPolicy.select(
				PLACE, EnrichmentGraph.absent(), List.of(duplicatedOrdinal)))
				.isInstanceOf(StoredResultInvariantException.class);
	}

	private static void assertFallback(
			EnrichmentGraph graph, List<V5SourceContext> v5, String... values) {
		var selected = SavedPlaceLibraryKeywordPolicy.select(PLACE, graph, v5);
		assertThat(selected.namespace()).isEqualTo(Namespace.V5_FALLBACK);
		assertThat(selected.values()).containsExactly(values);
	}

	private static void assertInvariant(EnrichmentGraph graph) {
		assertThatThrownBy(() -> SavedPlaceLibraryKeywordPolicy.select(
				PLACE, graph, List.of()))
				.isInstanceOf(StoredResultInvariantException.class);
	}

	private static EnrichmentGraph graph(
			JobStatus status, List<EnrichmentSnapshot> snapshots) {
		return new EnrichmentGraph(new EnrichmentJob(JOB, PLACE, 1, status), snapshots);
	}

	private static EnrichmentGraph terminal(JobStatus status, List<FactKeyword> keywords) {
		return graph(status, List.of(snapshot(
				SnapshotStatus.valueOf(status.name()), PLACE, JOB, keywords)));
	}

	private static EnrichmentSnapshot snapshot(
			SnapshotStatus status, UUID place, UUID job, List<FactKeyword> keywords) {
		return new EnrichmentSnapshot(SNAPSHOT, job, place, 1, status, keywords);
	}

	private static V5SourceContext context(
			int suffix, boolean representative, String... values) {
		List<V5Keyword> keywords = java.util.stream.IntStream.range(0, values.length)
				.mapToObj(index -> new V5Keyword(index + 1, values[index])).toList();
		return new V5SourceContext(UUID.fromString(String.format(
				"50000000-0000-4000-8000-%012d", suffix)), at(suffix),
				representative, keywords);
	}

	private static Instant at(int seconds) {
		return Instant.parse("2026-09-01T00:00:00Z").plusSeconds(seconds);
	}

	private static UUID id(String value) {
		return UUID.fromString(value);
	}
}
