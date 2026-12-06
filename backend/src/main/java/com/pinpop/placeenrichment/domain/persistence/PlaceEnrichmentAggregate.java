package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobTerminalReason;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.RetrievalMethod;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SnapshotStatus;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.SourceKind;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.StageStatus;

/**
 * Immutable terminal snapshot write. Row-local JSON validation remains in V6; this aggregate owns
 * the cross-row relationships that PostgreSQL CHECK constraints cannot express.
 */
public record PlaceEnrichmentAggregate(
		UUID snapshotId,
		UUID jobId,
		UUID providerPlaceId,
		SnapshotStatus status,
		StageStatus generalFactsStatus,
		StageStatus businessHoursStatus,
		Instant researchedAt,
		JobTerminalReason partialReason,
		List<Fact> facts,
		List<Citation> citations,
		List<FactSource> factSources,
		List<SummaryItem> summaryItems,
		List<SummaryItemFact> summaryItemFacts,
		List<SummaryItemCitation> summaryItemCitations) {

	public PlaceEnrichmentAggregate(
			UUID snapshotId,
			UUID jobId,
			UUID providerPlaceId,
			SnapshotStatus status,
			StageStatus generalFactsStatus,
			StageStatus businessHoursStatus,
			Instant researchedAt,
			JobTerminalReason partialReason,
			List<Fact> facts,
			List<Citation> citations,
			List<FactSource> factSources,
			List<SummaryItem> summaryItems,
			List<SummaryItemFact> summaryItemFacts,
			List<SummaryItemCitation> summaryItemCitations) {
		this.snapshotId = Objects.requireNonNull(snapshotId, "snapshotId");
		this.jobId = Objects.requireNonNull(jobId, "jobId");
		this.providerPlaceId = Objects.requireNonNull(providerPlaceId, "providerPlaceId");
		this.status = Objects.requireNonNull(status, "status");
		this.generalFactsStatus = Objects.requireNonNull(
				generalFactsStatus, "generalFactsStatus");
		this.businessHoursStatus = Objects.requireNonNull(
				businessHoursStatus, "businessHoursStatus");
		this.researchedAt = Objects.requireNonNull(researchedAt, "researchedAt");
		this.partialReason = partialReason;
		this.facts = copy(facts, "facts");
		this.citations = copy(citations, "citations");
		this.factSources = copy(factSources, "factSources");
		this.summaryItems = copy(summaryItems, "summaryItems");
		this.summaryItemFacts = copy(summaryItemFacts, "summaryItemFacts");
		this.summaryItemCitations = copy(summaryItemCitations, "summaryItemCitations");
		PlaceEnrichmentAggregateValidator.validate(this);
	}

	private static <T> List<T> copy(List<T> values, String name) {
		Objects.requireNonNull(values, name);
		if (values.stream().anyMatch(Objects::isNull)) {
			throw new IllegalArgumentException(name + " must not contain null");
		}
		return List.copyOf(values);
	}

	public record Fact(
			UUID id, FactType type, int ordinal, String canonicalValueJson, byte[] digest) {

		public Fact {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(type, "type");
			Objects.requireNonNull(canonicalValueJson, "canonicalValueJson");
			digest = copyDigest(digest);
		}

		@Override
		public byte[] digest() {
			return this.digest.clone();
		}
	}

	public record Citation(
			UUID id,
			int ordinal,
			SourceKind sourceKind,
			RetrievalMethod retrievalMethod,
			String sourceUrl,
			String sourceTitle,
			Instant publishedAt,
			Instant observedAt,
			byte[] digest) {

		public Citation {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(sourceKind, "sourceKind");
			Objects.requireNonNull(retrievalMethod, "retrievalMethod");
			Objects.requireNonNull(sourceUrl, "sourceUrl");
			Objects.requireNonNull(observedAt, "observedAt");
			digest = copyDigest(digest);
		}

		@Override
		public byte[] digest() {
			return this.digest.clone();
		}
	}

	public record FactSource(UUID factId, UUID citationId, int ordinal) {

		public FactSource {
			Objects.requireNonNull(factId, "factId");
			Objects.requireNonNull(citationId, "citationId");
		}
	}

	public record SummaryItem(
			UUID id,
			int ordinal,
			FactType topic,
			String templateKey,
			String summaryText,
			List<String> keywordValues) {

		public SummaryItem {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(topic, "topic");
			Objects.requireNonNull(templateKey, "templateKey");
			Objects.requireNonNull(summaryText, "summaryText");
			keywordValues = copy(keywordValues, "keywordValues");
		}
	}

	public record SummaryItemFact(UUID summaryItemId, UUID factId, int ordinal) {

		public SummaryItemFact {
			Objects.requireNonNull(summaryItemId, "summaryItemId");
			Objects.requireNonNull(factId, "factId");
		}
	}

	public record SummaryItemCitation(UUID summaryItemId, UUID citationId, int ordinal) {

		public SummaryItemCitation {
			Objects.requireNonNull(summaryItemId, "summaryItemId");
			Objects.requireNonNull(citationId, "citationId");
		}
	}

	private static byte[] copyDigest(byte[] digest) {
		Objects.requireNonNull(digest, "digest");
		if (digest.length != 32) {
			throw new IllegalArgumentException("digest must contain exactly 32 bytes");
		}
		return digest.clone();
	}
}
