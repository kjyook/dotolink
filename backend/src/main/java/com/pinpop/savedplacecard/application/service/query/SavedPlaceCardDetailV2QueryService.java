package com.pinpop.savedplacecard.application.service.query;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.time.Duration;

import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2Query;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2Result;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2UseCase;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2;
import com.pinpop.savedplacecard.application.port.in.query.MapFirstSavedEnrichment;
import com.pinpop.savedplacecard.domain.query.MapFirstEnrichmentRecord;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.BusinessHours;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.CaptionBusinessHours;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.Citation;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.Fact;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.MentionedItem;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.PlaceEnrichment;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.SharedPlaceClaim;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.SourceContext;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV2.SummaryItem;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.DetailV2Record;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.EnrichmentRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation.Operation;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation.Outcome;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservationPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardReadTransactionPort;

/** Maps one fail-closed four-statement repository snapshot to the public v2 detail. */
public final class SavedPlaceCardDetailV2QueryService implements GetSavedPlaceCardDetailV2UseCase {

	private final SavedPlaceCardDetailV2QueryRepository repository;
	private final SavedPlaceCardReadTransactionPort reads;
	private final SavedPlaceCardQueryObservationPort observations;
	private final LongSupplier nanoTime;

	public SavedPlaceCardDetailV2QueryService(
			SavedPlaceCardDetailV2QueryRepository repository,
			SavedPlaceCardReadTransactionPort reads,
			SavedPlaceCardQueryObservationPort observations,
			LongSupplier nanoTime) {
		this.repository = Objects.requireNonNull(repository, "repository");
		this.reads = Objects.requireNonNull(reads, "reads");
		this.observations = Objects.requireNonNull(observations, "observations");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
	}

	@Override
	public GetSavedPlaceCardDetailV2Result get(GetSavedPlaceCardDetailV2Query query) {
		Objects.requireNonNull(query, "query");
		long started = this.nanoTime.getAsLong();
		try {
			Optional<DetailV2Record> found = this.reads.detailV2(() ->
					this.repository.findDetailV2(query.ownerId(), query.cardId()));
			if (found.isEmpty()) {
				observe(Outcome.NOT_FOUND, started, 0, false);
				return new GetSavedPlaceCardDetailV2Result.NotFound();
			}
			DetailV2Record record = found.orElseThrow();
			SavedPlaceCardDetailV2 detail = project(record);
			observe(Outcome.SUCCESS, started, 1, detail.inherited().sources().truncated());
			return new GetSavedPlaceCardDetailV2Result.Found(detail);
		}
		catch (SavedPlaceCardQueryFailure failure) {
			boolean temporary = failure.kind()
					== SavedPlaceCardQueryFailure.Kind.TEMPORARILY_UNAVAILABLE;
			observe(temporary ? Outcome.UNAVAILABLE : Outcome.INTERNAL, started, 0, false);
			return new GetSavedPlaceCardDetailV2Result.Failed(temporary
					? GetSavedPlaceCardDetailV2Result.Reason.TEMPORARILY_UNAVAILABLE
					: GetSavedPlaceCardDetailV2Result.Reason.INTERNAL);
		}
		catch (RuntimeException failure) {
			observe(Outcome.INTERNAL, started, 0, false);
			return new GetSavedPlaceCardDetailV2Result.Failed(
					GetSavedPlaceCardDetailV2Result.Reason.INTERNAL);
		}
	}

	public static SavedPlaceCardDetailV2 project(DetailV2Record record) {
		return new SavedPlaceCardDetailV2(
					SavedPlaceCardQueryService.projectDetail(record.inherited()),
					record.sourceContexts().stream().map(context -> new SourceContext(
							context.sourceId(), context.sourceContextId(), context.status(),
							context.summary(), context.keywords(), context.mentionedItems().stream()
									.map(item -> new MentionedItem(item.type(), item.text())).toList(),
							context.businessHours().stream()
									.map(item -> new CaptionBusinessHours(item.text())).toList()))
							.toList(),
					record.sharedPlaceClaims().stream().map(claim -> new SharedPlaceClaim(
							claim.sourceId(), claim.attributeType(), claim.text())).toList(),
					enrichment(record.placeEnrichment()), mapFirst(record.mapFirstEnrichment()));
	}
	private static MapFirstSavedEnrichment mapFirst(MapFirstEnrichmentRecord value) {
		if (value == null) return null;
		return new MapFirstSavedEnrichment(value.status(), value.researchedAt(),
				value.facts().stream().map(f -> new MapFirstSavedEnrichment.Fact(f.id(), f.field(), f.value(), f.citationIds())).toList(),
				value.citations().stream().map(c -> new MapFirstSavedEnrichment.Citation(c.id(), c.sourceKind(), c.retrievalMethod(), c.sourceUrl(), c.sourceTitle(), c.publishedAt(), c.observedAt())).toList(),
				value.keywords().stream().map(k -> new MapFirstSavedEnrichment.Keyword(k.text(), k.citationIds())).toList(),
				value.conflicts().stream().map(c -> new MapFirstSavedEnrichment.Conflict(c.field(), c.alternatives().stream()
						.map(a -> new MapFirstSavedEnrichment.Alternative(a.value(), a.citationIds())).toList(), c.selectedValue(), c.selectionReason())).toList(),
				value.warnings().stream().map(w -> new MapFirstSavedEnrichment.Warning(w.code(), w.field())).toList(),
                value.description() == null ? null : new MapFirstSavedEnrichment.Description(value.description().text(), value.description().citationIds()));
	}

	private void observe(Outcome outcome, long started, int returnedCount, boolean truncated) {
		try {
			long elapsed = Math.max(0L, this.nanoTime.getAsLong() - started);
			this.observations.record(new SavedPlaceCardQueryObservation(
					Operation.DETAIL, outcome, Duration.ofNanos(elapsed), returnedCount,
					truncated ? 1 : 0));
		}
		catch (RuntimeException ignored) {
			// Closed numeric query observation never changes a private result.
		}
	}

	private static PlaceEnrichment enrichment(EnrichmentRecord record) {
		if (record == null) {
			return null;
		}
		List<Fact> facts = record.facts().stream().map(fact -> new Fact(
				fact.id(), fact.type(), fact.value(), fact.citationIds())).toList();
		List<Citation> citations = record.citations().stream().map(citation -> new Citation(
				citation.id(), citation.sourceKind(), citation.retrievalMethod(),
				citation.sourceUrl(), citation.sourceTitle(), citation.publishedAt(),
				citation.observedAt())).toList();
		List<SummaryItem> summaries = record.summaryItems().stream().map(item ->
				new SummaryItem(item.topic(), item.text(), item.factIds(),
						item.citationIds(), item.keywordValues())).toList();
		var hours = record.businessHours();
		return new PlaceEnrichment(record.status(), record.researchedAt(), facts, citations,
				summaries, record.keywords(), new BusinessHours(
						hours.status(), hours.value(), hours.observedAt(), hours.citationIds()));
	}
}
