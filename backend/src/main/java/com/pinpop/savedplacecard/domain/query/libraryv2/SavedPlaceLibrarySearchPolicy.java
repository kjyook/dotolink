package com.pinpop.savedplacecard.domain.query.libraryv2;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer.SearchValue;

/** Owner/card-first additive Kakao + V5 + terminal V6 search specification. */
public final class SavedPlaceLibrarySearchPolicy {

	private static final Set<SearchOrigin> REQUIRED_ORIGINS = Set.copyOf(
			EnumSet.allOf(SearchOrigin.class));

	private SavedPlaceLibrarySearchPolicy() {
	}

	public static Specification specification(UUID ownerId, SearchValue query) {
		return new Specification(ownerId, query, REQUIRED_ORIGINS);
	}

	public static Set<SearchOrigin> allowedOrigins() {
		return REQUIRED_ORIGINS;
	}

	public static Set<SearchOrigin> matchingOrigins(
			Specification specification, Candidate candidate) {
		Objects.requireNonNull(specification, "specification");
		Objects.requireNonNull(candidate, "candidate");
		if (!candidate.ownerId().equals(specification.ownerId())
				|| candidate.storageState() != StorageState.ACTIVE
				|| specification.query() == null) {
			return Set.of();
		}
		EnumSet<SearchOrigin> matched = EnumSet.noneOf(SearchOrigin.class);
		SearchValue query = specification.query();
		if (SavedPlaceLibrarySearchNormalizer.contains(query, candidate.kakaoPlaceName())) {
			matched.add(SearchOrigin.KAKAO_PLACE_NAME);
		}
		for (V5SearchTerm term : candidate.v5Terms()) {
			if (SavedPlaceLibrarySearchNormalizer.contains(query, term.value())) {
				matched.add(term.origin());
			}
		}
		if (SavedPlaceLibraryKeywordPolicy
				.terminalKeywords(candidate.providerPlaceId(), candidate.enrichment()).stream()
				.anyMatch(keyword -> SavedPlaceLibrarySearchNormalizer
						.contains(query, keyword.value()))) {
			matched.add(SearchOrigin.V6_SUMMARY_KEYWORD);
		}
		return Set.copyOf(matched);
	}

	public static boolean matches(Specification specification, Candidate candidate) {
		Objects.requireNonNull(specification, "specification");
		Objects.requireNonNull(candidate, "candidate");
		if (!candidate.ownerId().equals(specification.ownerId())
				|| candidate.storageState() != StorageState.ACTIVE) {
			return false;
		}
		return specification.query() == null
				|| !matchingOrigins(specification, candidate).isEmpty();
	}

	public record Specification(
			UUID ownerId, SearchValue query, Set<SearchOrigin> origins) {

		public Specification {
			Objects.requireNonNull(ownerId, "ownerId");
			origins = Set.copyOf(origins);
			if (!origins.equals(REQUIRED_ORIGINS)) {
				throw new IllegalArgumentException("search origin allowlist is not additive");
			}
		}
	}

	public record Candidate(
			UUID ownerId,
			UUID cardId,
			UUID providerPlaceId,
			StorageState storageState,
			String kakaoPlaceName,
			List<V5SearchTerm> v5Terms,
			EnrichmentGraph enrichment) {

		public Candidate {
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(cardId, "cardId");
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(storageState, "storageState");
			SavedPlaceLibraryBounds.requireScalarText(kakaoPlaceName, "kakaoPlaceName");
			v5Terms = List.copyOf(v5Terms);
			Objects.requireNonNull(enrichment, "enrichment");
		}
	}

	public record V5SearchTerm(SearchOrigin origin, String value) {

		public V5SearchTerm {
			Objects.requireNonNull(origin, "origin");
			if (origin == SearchOrigin.KAKAO_PLACE_NAME
					|| origin == SearchOrigin.V6_SUMMARY_KEYWORD) {
				throw new IllegalArgumentException("term is not a V5 origin");
			}
			SavedPlaceLibraryBounds.requireScalarText(value, "value");
		}
	}

	public enum StorageState {
		ACTIVE,
		ARCHIVED,
		DELETED
	}

	public enum SearchOrigin {
		KAKAO_PLACE_NAME,
		V5_SOURCE_PRESENTATION_TITLE,
		V5_SOURCE_PRESENTATION_TAG,
		V5_IDENTITY_CONTEXT_PLACE_NAME,
		V5_PLACE_CONTEXT_KEYWORD,
		V6_SUMMARY_KEYWORD
	}
}
