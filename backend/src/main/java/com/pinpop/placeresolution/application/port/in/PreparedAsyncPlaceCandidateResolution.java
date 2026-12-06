package com.pinpop.placeresolution.application.port.in;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Minimal provider result and immutable snapshot identity returned to the async Worker. */
public final class PreparedAsyncPlaceCandidateResolution {

	public enum Outcome {
		READY,
		NO_CANDIDATE,
		SOURCE_UNAVAILABLE,
		EXTRACTION_UNAVAILABLE,
		PLACE_PROVIDER_UNAVAILABLE,
		RESULT_INVALID
	}

	private final Outcome outcome;
	private final boolean retryable;
	private final Selection selection;
	private final SnapshotReference snapshotReference;

	public PreparedAsyncPlaceCandidateResolution(
			Outcome outcome,
			boolean retryable,
			Selection selection,
			SnapshotReference snapshotReference) {
		this.outcome = Objects.requireNonNull(outcome, "outcome");
		this.retryable = retryable;
		this.selection = selection;
		this.snapshotReference = snapshotReference;
		boolean ready = outcome == Outcome.READY;
		if (ready != (selection != null) || ready != (snapshotReference != null)) {
			throw new IllegalArgumentException(
					"READY alone carries selection and immutable snapshot reference");
		}
		if (ready && selection.candidateCount() < 1) {
			throw new IllegalArgumentException("READY requires at least one candidate");
		}
	}

	public Outcome outcome() { return this.outcome; }
	public boolean retryable() { return this.retryable; }
	public Selection selection() { return this.selection; }
	public SnapshotReference snapshotReference() { return this.snapshotReference; }

	@Override
	public String toString() {
		return "PreparedAsyncPlaceCandidateResolution[outcome=" + this.outcome
				+ ", retryable=" + this.retryable + ", fields=<redacted>]";
	}

	public record Selection(Source source, List<Place> places) {
		public Selection {
			Objects.requireNonNull(source, "source");
			places = List.copyOf(Objects.requireNonNull(places, "places"));
			if (places.isEmpty() || places.size() > 10) {
				throw new IllegalArgumentException("places must contain 1..10 entries");
			}
		}

		public int candidateCount() {
			return places.stream().mapToInt(place -> place.candidates().size()).sum();
		}
	}

	public record Source(
			String platform,
			String normalizedUrl,
			String resolvedContentType,
			String previewImageUrl,
			String title,
			List<String> tags) {
		public Source {
			if (!"INSTAGRAM".equals(platform)) {
				throw new IllegalArgumentException("platform must be INSTAGRAM");
			}
			Objects.requireNonNull(normalizedUrl, "normalizedUrl");
			Objects.requireNonNull(resolvedContentType, "resolvedContentType");
			Objects.requireNonNull(title, "title");
			tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
		}
	}

	public record Place(
			String placeContextId,
			String captionPlaceName,
			String status,
			List<Candidate> candidates) {
		public Place {
			Objects.requireNonNull(placeContextId, "placeContextId");
			Objects.requireNonNull(captionPlaceName, "captionPlaceName");
			if (!("CANDIDATES".equals(status) || "NO_CANDIDATE".equals(status)
					|| "UNAVAILABLE".equals(status))) {
				throw new IllegalArgumentException("invalid async place status");
			}
			candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
			if (("CANDIDATES".equals(status)) != !candidates.isEmpty()
					|| candidates.size() > 5) {
				throw new IllegalArgumentException("place status must match candidate count");
			}
		}
	}

	public record Candidate(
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
			Objects.requireNonNull(candidateId, "candidateId");
			if (!"KAKAO".equals(provider)) {
				throw new IllegalArgumentException("provider must be KAKAO");
			}
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(longitude, "longitude");
			Objects.requireNonNull(latitude, "latitude");
			Objects.requireNonNull(placeUrl, "placeUrl");
			if (providerRank < 1 || providerRank > 5
					|| !("VERIFIED".equals(regionMatch) || "UNKNOWN".equals(regionMatch))) {
				throw new IllegalArgumentException("invalid async candidate projection");
			}
		}
	}

	public static final class SnapshotReference {
		private final UUID snapshotId;
		private final byte[] sourceContentSha256;
		private final byte[] extractionContractSha256;
		private final byte[] extractionOutputSha256;
		private final String canonicalOutputJson;
		private final Instant providerSnapshotObservedAt;

		public SnapshotReference(
				UUID snapshotId, byte[] sourceContentSha256,
				byte[] extractionContractSha256, byte[] extractionOutputSha256,
				String canonicalOutputJson, Instant providerSnapshotObservedAt) {
			this.snapshotId = Objects.requireNonNull(snapshotId, "snapshotId");
			this.sourceContentSha256 = digest(sourceContentSha256, "sourceContentSha256");
			this.extractionContractSha256 = digest(
					extractionContractSha256, "extractionContractSha256");
			this.extractionOutputSha256 = digest(
					extractionOutputSha256, "extractionOutputSha256");
			if (canonicalOutputJson == null || canonicalOutputJson.isEmpty()) {
				throw new IllegalArgumentException("canonicalOutputJson must be present");
			}
			this.canonicalOutputJson = canonicalOutputJson;
			this.providerSnapshotObservedAt = Objects.requireNonNull(
					providerSnapshotObservedAt, "providerSnapshotObservedAt");
			if (providerSnapshotObservedAt.isBefore(Instant.EPOCH)) {
				throw new IllegalArgumentException(
						"providerSnapshotObservedAt must not precede the epoch");
			}
		}

		public UUID snapshotId() { return this.snapshotId; }
		public byte[] sourceContentSha256() { return this.sourceContentSha256.clone(); }
		public byte[] extractionContractSha256() { return this.extractionContractSha256.clone(); }
		public byte[] extractionOutputSha256() { return this.extractionOutputSha256.clone(); }
		public String canonicalOutputJson() { return this.canonicalOutputJson; }
		public Instant providerSnapshotObservedAt() { return this.providerSnapshotObservedAt; }

		private static byte[] digest(byte[] value, String field) {
			if (value == null || value.length != 32) {
				throw new IllegalArgumentException(field + " must contain exactly 32 bytes");
			}
			return Arrays.copyOf(value, value.length);
		}
	}
}
