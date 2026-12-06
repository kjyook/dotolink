package com.pinpop.placeenrichment.domain.summary;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.FactType;
import com.pinpop.placeenrichment.domain.research.ResearchFact;

/** Pure closed summary boundary for {@code place-enrichment-summary-policy.v1}. */
@FunctionalInterface
public interface PlaceEnrichmentSummaryComposer {

	List<RenderedItem> render(List<FactInput> facts);

	record FactInput(UUID factId, FactType type, int ordinal, ResearchFact.Value value) {

		public FactInput {
			Objects.requireNonNull(factId, "factId");
			Objects.requireNonNull(type, "type");
			Objects.requireNonNull(value, "value");
			if (ordinal < 0 || ordinal >= type.cap()) {
				throw new IllegalArgumentException("fact ordinal exceeds its type cap");
			}
		}
	}

	record RenderedItem(
			FactType topic,
			String templateKey,
			String text,
			List<String> keywords,
			List<UUID> factIds) {

		public RenderedItem {
			Objects.requireNonNull(topic, "topic");
			Objects.requireNonNull(templateKey, "templateKey");
			Objects.requireNonNull(text, "text");
			keywords = List.copyOf(Objects.requireNonNull(keywords, "keywords"));
			factIds = List.copyOf(Objects.requireNonNull(factIds, "factIds"));
			if (keywords.isEmpty() || keywords.size() > 3
					|| factIds.isEmpty() || factIds.size() > 3) {
				throw new IllegalArgumentException("invalid rendered summary cardinality");
			}
		}
	}

	/** The only expected production rendering failure; callers persist the approved zero-summary fallback. */
	final class UnsupportedSummary extends RuntimeException {

		private static final long serialVersionUID = 1L;

		public UnsupportedSummary() {
			super("unsupported place enrichment summary input", null, false, false);
		}
	}
}
