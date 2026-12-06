package com.pinpop.savedplacecard.application.port.out.query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/** Bounded owner-private V5/V6 projection layered on the existing v1 detail record. */
public interface SavedPlaceCardDetailV2QueryRepository {

	Optional<DetailV2Record> findDetailV2(UUID ownerId, UUID cardId);

    default Optional<DetailV2Record> findDetailV2(UUID ownerId, UUID cardId, boolean includeMapSaved) {
        if (includeMapSaved) throw new UnsupportedOperationException("Map detail reader not configured");
        return findDetailV2(ownerId, cardId);
    }

	record DetailV2Record(
			SavedPlaceCardQueryRepository.DetailRecord inherited,
			List<SourceContextRecord> sourceContexts,
			List<SharedPlaceClaimRecord> sharedPlaceClaims,
			EnrichmentRecord placeEnrichment,
			com.pinpop.savedplacecard.domain.query.MapFirstEnrichmentRecord mapFirstEnrichment) {
		public DetailV2Record(SavedPlaceCardQueryRepository.DetailRecord inherited, List<SourceContextRecord> contexts,
				List<SharedPlaceClaimRecord> claims, EnrichmentRecord enrichment) { this(inherited, contexts, claims, enrichment, null); }
		public DetailV2Record {
			sourceContexts = List.copyOf(sourceContexts);
			sharedPlaceClaims = List.copyOf(sharedPlaceClaims);
		}
	}

	record SourceContextRecord(
			UUID sourceId, String sourceContextId, String status, String summary,
			List<String> keywords, List<MentionedItemRecord> mentionedItems,
			List<CaptionHoursRecord> businessHours) {
		public SourceContextRecord {
			keywords = List.copyOf(keywords);
			mentionedItems = List.copyOf(mentionedItems);
			businessHours = List.copyOf(businessHours);
		}
	}

	record MentionedItemRecord(String type, String text) {
	}

	record CaptionHoursRecord(String text) {
	}

	record SharedPlaceClaimRecord(UUID sourceId, String attributeType, String text) {
	}

	record EnrichmentRecord(
			String status, Instant researchedAt, List<FactRecord> facts,
			List<CitationRecord> citations, List<SummaryItemRecord> summaryItems,
			List<String> keywords, BusinessHoursRecord businessHours) {
		public EnrichmentRecord {
			facts = List.copyOf(facts);
			citations = List.copyOf(citations);
			summaryItems = List.copyOf(summaryItems);
			keywords = List.copyOf(keywords);
		}
	}

	record FactRecord(UUID id, String type, JsonNode value, List<UUID> citationIds) {
		public FactRecord {
			citationIds = List.copyOf(citationIds);
		}
	}

	record CitationRecord(
			UUID id, String sourceKind, String retrievalMethod, String sourceUrl,
			String sourceTitle, Instant publishedAt, Instant observedAt) {
	}

	record SummaryItemRecord(
			String topic, String text, List<UUID> factIds, List<UUID> citationIds,
			List<String> keywordValues) {
		public SummaryItemRecord {
			factIds = List.copyOf(factIds);
			citationIds = List.copyOf(citationIds);
			keywordValues = List.copyOf(keywordValues);
		}
	}

	record BusinessHoursRecord(
			String status, JsonNode value, Instant observedAt, List<UUID> citationIds) {
		public BusinessHoursRecord {
			citationIds = List.copyOf(citationIds);
		}
	}
}
