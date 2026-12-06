package com.pinpop.placeresolution.application.service.proof;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** Canonical, provider-independent values sealed inside one place save proof. */
public record PlaceSaveProofClaims(
		int v,
		String purpose,
		String resolutionSchemaVersion,
		String requestId,
		long issuedAt,
		long expiresAt,
		long providerSnapshotObservedAt,
		int snapshotRevision,
		Source source,
		List<Candidate> candidates) {

	public PlaceSaveProofClaims {
		Objects.requireNonNull(purpose, "purpose");
		Objects.requireNonNull(resolutionSchemaVersion, "resolutionSchemaVersion");
		Objects.requireNonNull(requestId, "requestId");
		Objects.requireNonNull(source, "source");
		Objects.requireNonNull(candidates, "candidates");
		candidates = List.copyOf(candidates);
	}

	@Override
	public String toString() {
		return "PlaceSaveProofClaims[fields=<redacted>]";
	}

	/** Unstamped values supplied by the local Place Resolution orchestration. */
	public record Input(String requestId, Source source, List<Candidate> candidates) {

		public Input {
			Objects.requireNonNull(requestId, "requestId");
			Objects.requireNonNull(source, "source");
			Objects.requireNonNull(candidates, "candidates");
			candidates = List.copyOf(candidates);
		}

		@Override
		public String toString() {
			return "PlaceSaveProofClaims.Input[fields=<redacted>]";
		}
	}

	public record Source(
			String normalizedUrl,
			String platform,
			String resolvedContentType,
			PreviewObservation previewObservation) {

		public Source {
			Objects.requireNonNull(normalizedUrl, "normalizedUrl");
			Objects.requireNonNull(platform, "platform");
			Objects.requireNonNull(resolvedContentType, "resolvedContentType");
		}

		@Override
		public String toString() {
			return "Source[fields=<redacted>]";
		}
	}

	public record PreviewObservation(String url, long observedAt, String retentionClass) {

		public PreviewObservation {
			Objects.requireNonNull(url, "url");
			Objects.requireNonNull(retentionClass, "retentionClass");
		}

		@Override
		public String toString() {
			return "PreviewObservation[fields=<redacted>]";
		}
	}

	public record Candidate(
			String placeContextId,
			String captionPlaceName,
			String candidateId,
			String provider,
			String providerPlaceId,
			String placeName,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			String phone,
			String addressName,
			String roadAddressName,
			BigDecimal longitude,
			BigDecimal latitude,
			String placeUrl,
			int providerRank,
			String regionMatch) {

		public Candidate {
			Objects.requireNonNull(placeContextId, "placeContextId");
			Objects.requireNonNull(captionPlaceName, "captionPlaceName");
			Objects.requireNonNull(candidateId, "candidateId");
			Objects.requireNonNull(provider, "provider");
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(longitude, "longitude");
			Objects.requireNonNull(latitude, "latitude");
			Objects.requireNonNull(placeUrl, "placeUrl");
			Objects.requireNonNull(regionMatch, "regionMatch");
		}

		@Override
		public String toString() {
			return "Candidate[fields=<redacted>]";
		}
	}
}
