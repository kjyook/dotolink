package com.pinpop.placeresolution.application.port.in;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Trusted source and selected provider observations recovered from an authenticated proof.
 * Instances deliberately redact every source and candidate value from diagnostics.
 */
public record VerifiedPlaceSaveHandoff(
		String requestId,
		long issuedAt,
		long expiresAt,
		long providerSnapshotObservedAt,
		int snapshotRevision,
		Source source,
		List<SelectedCandidate> selectedCandidates,
		SourceContextReference sourceContextReference,
		int proofVersion, AsyncBinding asyncBinding) implements VerifyPlaceSaveProofResult {

    public record AsyncBinding(UUID jobId, long resultRevision, byte[] resultDigest, long resultExpiresAt) {
        public AsyncBinding { Objects.requireNonNull(jobId); resultDigest = digest(resultDigest,"resultDigest"); }
        @Override public byte[] resultDigest() { return resultDigest.clone(); }
        @Override public String toString() { return "AsyncBinding[redacted]"; }
    }
    public VerifiedPlaceSaveHandoff(String requestId, long issuedAt, long expiresAt, long observedAt, int revision, Source source, List<SelectedCandidate> candidates, SourceContextReference reference, int proofVersion) {
        this(requestId, issuedAt, expiresAt, observedAt, revision, source, candidates, reference, proofVersion, null);
    }
	public VerifiedPlaceSaveHandoff(
			String requestId, long issuedAt, long expiresAt,
			long providerSnapshotObservedAt, int snapshotRevision,
			Source source, List<SelectedCandidate> selectedCandidates,
			SourceContextReference sourceContextReference) {
		this(requestId, issuedAt, expiresAt, providerSnapshotObservedAt, snapshotRevision,
				source, selectedCandidates, sourceContextReference, 1);
	}

	public VerifiedPlaceSaveHandoff(
			String requestId,
			long issuedAt,
			long expiresAt,
			long providerSnapshotObservedAt,
			int snapshotRevision,
			Source source,
			List<SelectedCandidate> selectedCandidates) {
		this(requestId, issuedAt, expiresAt, providerSnapshotObservedAt, snapshotRevision,
				source, selectedCandidates, null, 1);
	}

	public VerifiedPlaceSaveHandoff {
		Objects.requireNonNull(requestId, "requestId");
		Objects.requireNonNull(source, "source");
		Objects.requireNonNull(selectedCandidates, "selectedCandidates");
		selectedCandidates = List.copyOf(selectedCandidates);
        if (selectedCandidates.stream().anyMatch(c -> "MANUAL_USER_SELECTED".equals(c.sourceOrigin()) && c.sourceContextReference() != null)
                && (proofVersion != 4 || asyncBinding == null)) throw new IllegalArgumentException("manual context requires async proof v4");
		if (proofVersion < 1 || proofVersion > 4) {
			throw new IllegalArgumentException("proofVersion must be 1..4");
		}
	}

	@Override
	public String toString() {
		return "VerifiedPlaceSaveHandoff[fields=<redacted>]";
	}

	public record SourceContextReference(
			UUID snapshotId,
			byte[] sourceContentSha256,
			byte[] extractionContractSha256,
			byte[] extractionOutputSha256) {

		public SourceContextReference {
			Objects.requireNonNull(snapshotId, "snapshotId");
			sourceContentSha256 = digest(sourceContentSha256, "sourceContentSha256");
			extractionContractSha256 = digest(
					extractionContractSha256, "extractionContractSha256");
			extractionOutputSha256 = digest(
					extractionOutputSha256, "extractionOutputSha256");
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
			return "SourceContextReference[fields=<redacted>]";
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

	public record SelectedCandidate(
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
            String regionMatch,
            String sourceOrigin,
            SourceContextReference sourceContextReference,
            Long providerObservedAt) {

        public SelectedCandidate(String placeContextId, String captionPlaceName, String candidateId,
                String provider, String providerPlaceId, String placeName, String categoryName,
                String categoryGroupCode, String categoryGroupName, String phone, String addressName,
                String roadAddressName, BigDecimal longitude, BigDecimal latitude, String placeUrl,
                int providerRank, String regionMatch) {
            this(placeContextId, captionPlaceName, candidateId, provider, providerPlaceId, placeName,
                    categoryName, categoryGroupCode, categoryGroupName, phone, addressName,
                    roadAddressName, longitude, latitude, placeUrl, providerRank, regionMatch,
                    null, null, null);
        }

        public SelectedCandidate {
            if (sourceOrigin == null || "AUTO_CONTEXT".equals(sourceOrigin)) {
                Objects.requireNonNull(placeContextId, "placeContextId");
                Objects.requireNonNull(captionPlaceName, "captionPlaceName");
            } else if ("ADDRESS_ONLY".equals(sourceOrigin)) {
                Objects.requireNonNull(placeContextId, "placeContextId");
                Objects.requireNonNull(sourceContextReference, "sourceContextReference");
                if (captionPlaceName != null) throw new IllegalArgumentException("address-only caption name");
            } else if ("MANUAL_USER_SELECTED".equals(sourceOrigin)) {
                boolean absent = placeContextId == null && captionPlaceName == null && sourceContextReference == null;
                boolean matched = placeContextId != null && placeContextId.matches("pc-(?:[1-9]|10)")
                        && captionPlaceName != null && !captionPlaceName.isBlank() && sourceContextReference != null;
                if (!absent && !matched) throw new IllegalArgumentException("partial manual context");
            } else throw new IllegalArgumentException("unknown source origin");
            if (sourceOrigin != null && (providerObservedAt == null || providerObservedAt < 0))
                throw new IllegalArgumentException("missing provider observation time");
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
			return "SelectedCandidate[fields=<redacted>]";
		}
	}

	private static byte[] digest(byte[] value, String field) {
		if (value == null || value.length != 32) {
			throw new IllegalArgumentException(field + " must contain exactly 32 bytes");
		}
		return value.clone();
	}
}
