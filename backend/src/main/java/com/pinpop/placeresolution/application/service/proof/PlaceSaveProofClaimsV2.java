package com.pinpop.placeresolution.application.service.proof;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;

/** Canonical proof-v2 values. Snapshot values live in the exact canonical output JSON. */
public record PlaceSaveProofClaimsV2(
		int v,
		String purpose,
		String resolutionSchemaVersion,
		String requestId,
		long issuedAt,
		long expiresAt,
		long providerSnapshotObservedAt,
		int snapshotRevision,
		PlaceSaveProofClaims.Source source,
		byte[] sourceContentSha256,
		byte[] extractionContractSha256,
		byte[] extractionOutputSha256,
		String canonicalOutputJson,
		List<ContextIdentity> contextIdentities,
		List<Candidate> candidates) {

	public PlaceSaveProofClaimsV2 {
		Objects.requireNonNull(purpose, "purpose");
		Objects.requireNonNull(resolutionSchemaVersion, "resolutionSchemaVersion");
		Objects.requireNonNull(requestId, "requestId");
		Objects.requireNonNull(source, "source");
		sourceContentSha256 = digest(sourceContentSha256, "sourceContentSha256");
		extractionContractSha256 = digest(
				extractionContractSha256, "extractionContractSha256");
		extractionOutputSha256 = digest(
				extractionOutputSha256, "extractionOutputSha256");
		if (canonicalOutputJson == null || canonicalOutputJson.isEmpty()) {
			throw new IllegalArgumentException("canonicalOutputJson must be present");
		}
		contextIdentities = List.copyOf(Objects.requireNonNull(
				contextIdentities, "contextIdentities"));
		candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
	}

	@Override
	public byte[] sourceContentSha256() {
		return this.sourceContentSha256.clone();
	}

	@Override
	public byte[] extractionContractSha256() {
		return this.extractionContractSha256.clone();
	}

	@Override
	public byte[] extractionOutputSha256() {
		return this.extractionOutputSha256.clone();
	}

	@Override
	public String toString() {
		return "PlaceSaveProofClaimsV2[fields=<redacted>]";
	}

	public record Input(
			String requestId,
			PlaceSaveProofClaims.Source source,
			SourceContextDigests digests,
			List<Candidate> candidates) {

		public Input {
			Objects.requireNonNull(requestId, "requestId");
			Objects.requireNonNull(source, "source");
			Objects.requireNonNull(digests, "digests");
			candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
		}

		@Override
		public String toString() {
			return "PlaceSaveProofClaimsV2.Input[fields=<redacted>]";
		}
	}

	public record ContextIdentity(String placeContextId, int placeOrdinal,
			String captionPlaceName) {

		public ContextIdentity {
			Objects.requireNonNull(placeContextId, "placeContextId");
			Objects.requireNonNull(captionPlaceName, "captionPlaceName");
		}

		@Override
		public String toString() {
			return "ContextIdentity[placeContextId=" + this.placeContextId
					+ ", placeOrdinal=" + this.placeOrdinal + ", value=<redacted>]";
		}
	}

	public record Candidate(
			String placeContextId,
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

	private static byte[] digest(byte[] value, String field) {
		if (value == null || value.length != 32) {
			throw new IllegalArgumentException(field + " must contain exactly 32 bytes");
		}
		return value.clone();
	}
}
