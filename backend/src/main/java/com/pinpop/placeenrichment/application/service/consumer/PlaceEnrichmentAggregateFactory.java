package com.pinpop.placeenrichment.application.service.consumer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.Job;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.Result;
import com.pinpop.placeenrichment.domain.persistence.CanonicalJson;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Citation;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.Fact;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.FactSource;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItem;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItemCitation;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentAggregate.SummaryItemFact;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.RetrievalMethod;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SourceKind;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.StageStatus;
import com.pinpop.placeenrichment.domain.research.ResearchFact;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentFactJson;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryComposer;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryComposer.FactInput;
import com.pinpop.placeenrichment.domain.summary.PlaceEnrichmentSummaryComposer.UnsupportedSummary;

/** Materializes only validated W3 facts into the exact same-snapshot W1 aggregate. */
public final class PlaceEnrichmentAggregateFactory {

	private final PlaceEnrichmentSummaryComposer summaries;

	private final Supplier<UUID> identifiers;

	public PlaceEnrichmentAggregateFactory(
			PlaceEnrichmentSummaryComposer summaries, Supplier<UUID> identifiers) {
		this.summaries = Objects.requireNonNull(summaries, "summaries");
		this.identifiers = Objects.requireNonNull(identifiers, "identifiers");
	}

	public Assembly create(
			Job job,
			Result research,
			SnapshotStatus status,
			JobTerminalReason partialReason,
			Instant researchedAt) {
		Objects.requireNonNull(job, "job");
		Objects.requireNonNull(research, "research");
		UUID snapshotId = nextId();
		List<ResearchFact> accepted = new ArrayList<>(research.general().facts());
		accepted.addAll(research.businessHours().facts());

		List<Fact> facts = new ArrayList<>();
		List<FactInput> summaryInputs = new ArrayList<>();
		Map<FactType, Integer> nextOrdinal = new EnumMap<>(FactType.class);
		Map<ResearchFact.Citation, Citation> citationRows = new LinkedHashMap<>();
		Map<UUID, List<Citation>> citationsByFact = new LinkedHashMap<>();
		List<FactSource> factSources = new ArrayList<>();

		for (ResearchFact researchFact : accepted) {
			PlaceEnrichmentFactJson.Encoded encoded =
					PlaceEnrichmentFactJson.encode(researchFact.value());
			int ordinal = nextOrdinal.merge(encoded.type(), 1, Integer::sum) - 1;
			UUID factId = nextId();
			Fact fact = new Fact(factId, encoded.type(), ordinal, encoded.json(),
					CanonicalJson.factDigest(encoded.type(), encoded.json()));
			facts.add(fact);
			summaryInputs.add(new FactInput(
					factId, encoded.type(), ordinal, researchFact.value()));
			LinkedHashSet<ResearchFact.Citation> unique =
					new LinkedHashSet<>(researchFact.citations());
			List<Citation> linked = new ArrayList<>();
			for (ResearchFact.Citation source : unique) {
				if (!source.observedAt().equals(researchedAt)) {
					throw new IllegalArgumentException(
							"provider citation timestamp differs from the captured DB instant");
				}
				Citation citation = citationRows.computeIfAbsent(source,
						ignored -> citation(source, citationRows.size()));
				linked.add(citation);
				factSources.add(new FactSource(factId, citation.id(), linked.size() - 1));
			}
			citationsByFact.put(factId, List.copyOf(linked));
		}

		try {
			List<SummaryItem> items = new ArrayList<>();
			List<SummaryItemFact> itemFacts = new ArrayList<>();
			List<SummaryItemCitation> itemCitations = new ArrayList<>();
			for (PlaceEnrichmentSummaryComposer.RenderedItem rendered
					: this.summaries.render(summaryInputs)) {
				UUID itemId = nextId();
				int itemOrdinal = items.size();
				items.add(new SummaryItem(itemId, itemOrdinal, rendered.topic(),
						rendered.templateKey(), rendered.text(), rendered.keywords()));
				for (int index = 0; index < rendered.factIds().size(); index++) {
					itemFacts.add(new SummaryItemFact(itemId, rendered.factIds().get(index), index));
				}
				List<Citation> union = rendered.factIds().stream()
						.flatMap(id -> citationsByFact.getOrDefault(id, List.of()).stream())
						.sorted(Comparator.comparingInt(Citation::ordinal).thenComparing(Citation::id))
						.collect(java.util.stream.Collectors.collectingAndThen(
								java.util.stream.Collectors.toMap(
										Citation::id, value -> value, (first, ignored) -> first,
										LinkedHashMap::new),
								map -> List.copyOf(map.values())));
				for (int index = 0; index < union.size(); index++) {
					itemCitations.add(new SummaryItemCitation(itemId, union.get(index).id(), index));
				}
			}
			return new Assembly(aggregate(snapshotId, job, research, status, partialReason,
					researchedAt, facts, List.copyOf(citationRows.values()), factSources,
					items, itemFacts, itemCitations), false);
		}
		catch (UnsupportedSummary unsupported) {
			return new Assembly(aggregate(snapshotId, job, research, SnapshotStatus.PARTIAL,
					JobTerminalReason.SUMMARY_TEMPLATE_UNSUPPORTED, researchedAt,
					facts, List.copyOf(citationRows.values()), factSources,
					List.of(), List.of(), List.of()), true);
		}
	}

	private PlaceEnrichmentAggregate aggregate(
			UUID snapshotId,
			Job job,
			Result research,
			SnapshotStatus status,
			JobTerminalReason partialReason,
			Instant researchedAt,
			List<Fact> facts,
			List<Citation> citations,
			List<FactSource> factSources,
			List<SummaryItem> items,
			List<SummaryItemFact> itemFacts,
			List<SummaryItemCitation> itemCitations) {
		return new PlaceEnrichmentAggregate(
				snapshotId, job.id(), job.providerPlaceId(), status,
				StageStatus.valueOf(research.general().status().name()),
				StageStatus.valueOf(research.businessHours().status().name()),
				researchedAt, partialReason, facts, citations, factSources,
				items, itemFacts, itemCitations);
	}

	private Citation citation(ResearchFact.Citation source, int ordinal) {
		SourceKind kind = SourceKind.valueOf(source.sourceKind().name());
		RetrievalMethod method = RetrievalMethod.valueOf(source.retrievalMethod().name());
		return new Citation(nextId(), ordinal, kind, method, source.sourceUrl(),
				source.sourceTitle(), source.publishedAt(), source.observedAt(),
				CanonicalJson.citationDigest(kind, method, source.sourceUrl(),
						source.sourceTitle(), source.publishedAt(), source.observedAt()));
	}

	private UUID nextId() {
		return Objects.requireNonNull(this.identifiers.get(), "generated identifier");
	}

	public record Assembly(PlaceEnrichmentAggregate aggregate, boolean renderingUnsupported) {

		public Assembly {
			Objects.requireNonNull(aggregate, "aggregate");
		}
	}
}
