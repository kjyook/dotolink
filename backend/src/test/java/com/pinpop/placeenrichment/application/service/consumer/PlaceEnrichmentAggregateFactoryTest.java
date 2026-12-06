package com.pinpop.placeenrichment.application.service.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Job;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Result;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageResult;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.StageStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;
import com.pinpop.placeenrichment.domain.research.ResearchFact;
import com.pinpop.placeenrichment.domain.research.ResearchFact.Predicate;
import com.pinpop.placeenrichment.domain.research.ResearchFact.RetrievalMethod;
import com.pinpop.placeenrichment.domain.research.ResearchFact.SourceKind;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryComposer.UnsupportedSummary;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryPolicy;

class PlaceEnrichmentAggregateFactoryTest {

	private static final Instant NOW = Instant.parse("2026-09-03T01:02:03Z");

	@Test
	void sourceAttributedReviewSurvivesAggregateValidationWithShortKeywordsAndCitation() {
		ArrayDeque<UUID> ids = identifiers(20);
		var parsed = com.pinpop.placeenrichment.domain.research.GeneralResearchParser.parse(
				List.of(new com.pinpop.placeenrichment.domain.research.GeneralResearchParser.SearchSource(
						citation(NOW), "카페 온\n서울 마포구 길 12\n음식은 맛있었지만 서비스는 아쉬웠어요.", 0)),
				"카페 온", "서울 마포구 길 12");
		var result = new Result(new StageResult(StageStatus.AVAILABLE, parsed.facts(), null, false, false),
				new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false));
		var aggregate = new PlaceEnrichmentAggregateFactory(new PlaceEnrichmentSummaryPolicy(), ids::removeFirst)
				.create(job(), result, SnapshotStatus.READY, null, NOW).aggregate();
		assertThat(aggregate.facts()).singleElement().satisfies(fact -> {
			assertThat(fact.type()).isEqualTo(FactType.SIGNATURE_FEATURE);
			assertThat(fact.canonicalValueJson()).contains("라는 후기", "HAS");
		});
		assertThat(aggregate.summaryItems()).singleElement().satisfies(item -> {
			assertThat(item.summaryText()).contains("아쉬웠어요.", "후기가 있어요.");
			assertThat(item.keywordValues()).containsExactly("방문 후기");
		});
		assertThat(aggregate.factSources()).hasSize(1);
		assertThat(aggregate.summaryItemCitations()).hasSize(1);
	}

	@Test
	void materializesSameSnapshotFactsCitationsDigestsAndSummaryLinks() {
		ArrayDeque<UUID> ids = identifiers(20);
		ResearchFact.Citation citation = citation(NOW);
		ResearchFact fact = new ResearchFact(
				new ResearchFact.SignatureFeature("말차", Predicate.SELLS),
				List.of(citation));
		Result research = new Result(
				new StageResult(StageStatus.AVAILABLE, List.of(fact), null, false, false),
				new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false));
		PlaceEnrichmentAggregateFactory factory = new PlaceEnrichmentAggregateFactory(
				new PlaceEnrichmentSummaryPolicy(), ids::removeFirst);

		var aggregate = factory.create(job(), research, SnapshotStatus.READY, null, NOW)
				.aggregate();

		assertThat(aggregate.researchedAt()).isEqualTo(NOW);
		assertThat(aggregate.facts()).singleElement().satisfies(row -> {
			assertThat(row.type()).isEqualTo(FactType.SIGNATURE_FEATURE);
			assertThat(row.canonicalValueJson())
					.isEqualTo("{\"label\":\"말차\",\"predicate\":\"SELLS\"}");
			assertThat(row.digest()).hasSize(32);
		});
		assertThat(aggregate.citations()).singleElement()
				.satisfies(row -> assertThat(row.observedAt()).isEqualTo(NOW));
		assertThat(aggregate.factSources()).singleElement();
		assertThat(aggregate.summaryItems()).singleElement().satisfies(item -> {
			assertThat(item.templateKey())
					.isEqualTo(PlaceEnrichmentSummaryPolicy.SIGNATURE_TEMPLATE);
			assertThat(item.summaryText()).isEqualTo("말차를 판매해요.");
		});
		assertThat(aggregate.summaryItemFacts()).singleElement();
		assertThat(aggregate.summaryItemCitations()).singleElement();
	}

	@Test
	void compoundSummaryUsesTheStableDeduplicatedCitationUnionOfEveryFact() {
		ArrayDeque<UUID> ids = identifiers(40);
		ResearchFact.Citation first = citation("https://first.example.org/menu", NOW);
		ResearchFact.Citation shared = citation("https://shared.example.org/menu", NOW);
		ResearchFact.Citation last = citation("https://last.example.org/menu", NOW);
		ResearchFact firstFact = new ResearchFact(
				new ResearchFact.SignatureFeature("말차", Predicate.SELLS),
				List.of(first, shared));
		ResearchFact secondFact = new ResearchFact(
				new ResearchFact.SignatureFeature("정원", Predicate.HAS),
				List.of(shared, last));
		Result research = new Result(
				new StageResult(StageStatus.AVAILABLE, List.of(firstFact, secondFact),
						null, false, false),
				new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false));

		var aggregate = new PlaceEnrichmentAggregateFactory(
				new PlaceEnrichmentSummaryPolicy(), ids::removeFirst)
				.create(job(), research, SnapshotStatus.READY, null, NOW).aggregate();

		assertThat(aggregate.summaryItems()).singleElement();
		assertThat(aggregate.summaryItemFacts()).extracting(row -> row.ordinal())
				.containsExactly(0, 1);
		assertThat(aggregate.summaryItemCitations())
				.extracting(row -> row.ordinal())
				.containsExactly(0, 1, 2);
		UUID summaryItemId = aggregate.summaryItems().getFirst().id();
		List<UUID> linkedCitationIds = aggregate.summaryItemCitations().stream()
				.filter(row -> row.summaryItemId().equals(summaryItemId))
				.map(row -> row.citationId()).toList();
		assertThat(linkedCitationIds).containsExactlyElementsOf(
				aggregate.citations().stream().map(row -> row.id()).toList());
	}

	@Test
	void rendererUnsupportedPreservesFactsAndCitationsWithZeroSummaryRows() {
		ArrayDeque<UUID> ids = identifiers(20);
		ResearchFact fact = new ResearchFact(
				new ResearchFact.RepresentativeMenu("라떼"), List.of(citation(NOW)));
		Result research = new Result(
				new StageResult(StageStatus.AVAILABLE, List.of(fact), null, false, false),
				new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false));
		PlaceEnrichmentAggregateFactory factory = new PlaceEnrichmentAggregateFactory(
				ignored -> { throw new UnsupportedSummary(); }, ids::removeFirst);

		var assembly = factory.create(job(), research, SnapshotStatus.READY, null, NOW);

		assertThat(assembly.renderingUnsupported()).isTrue();
		assertThat(assembly.aggregate().status()).isEqualTo(SnapshotStatus.PARTIAL);
		assertThat(assembly.aggregate().partialReason())
				.isEqualTo(JobTerminalReason.SUMMARY_TEMPLATE_UNSUPPORTED);
		assertThat(assembly.aggregate().facts()).hasSize(1);
		assertThat(assembly.aggregate().citations()).hasSize(1);
		assertThat(assembly.aggregate().summaryItems()).isEmpty();
		assertThat(assembly.aggregate().summaryItemFacts()).isEmpty();
		assertThat(assembly.aggregate().summaryItemCitations()).isEmpty();
	}

	@Test
	void refusesProviderCitationWhoseTimestampDiffersFromCapturedDatabaseInstant() {
		ResearchFact fact = new ResearchFact(new ResearchFact.RepresentativeMenu("라떼"),
				List.of(citation(NOW.plusSeconds(1))));
		Result research = new Result(
				new StageResult(StageStatus.AVAILABLE, List.of(fact), null, false, false),
				new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false));
		ArrayDeque<UUID> ids = identifiers(20);
		PlaceEnrichmentAggregateFactory factory = new PlaceEnrichmentAggregateFactory(
				new PlaceEnrichmentSummaryPolicy(), ids::removeFirst);

		assertThatThrownBy(() -> factory.create(
				job(), research, SnapshotStatus.READY, null, NOW))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static ResearchFact.Citation citation(Instant observedAt) {
		return citation("https://example.org/menu", observedAt);
	}

	private static ResearchFact.Citation citation(String sourceUrl, Instant observedAt) {
		return new ResearchFact.Citation(SourceKind.GENERAL_WEB_PAGE,
				RetrievalMethod.TAVILY_SEARCH, sourceUrl, "메뉴", null, observedAt);
	}

	private static Job job() {
		return new Job(new UUID(0, 100), new UUID(0, 101), "12345",
				JobStatus.PROCESSING, Instant.parse("2026-09-03T00:00:00Z"), null,
				1, 1, new UUID(0, 102), NOW.plusSeconds(30), null, null);
	}

	private static ArrayDeque<UUID> identifiers(int count) {
		ArrayDeque<UUID> result = new ArrayDeque<>();
		for (int index = 1; index <= count; index++) {
			result.add(new UUID(1, index));
		}
		return result;
	}
}
