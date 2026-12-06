package com.pinpop.placeenrichment.application.port.out.research;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import com.pinpop.placeenrichment.domain.research.ResearchFact;

/** Closed provider-neutral request and result vocabulary for PP-181. */
public final class PlaceResearchTypes {

	private PlaceResearchTypes() {
	}

	public record Request(
			String providerPlaceId,
			String name,
			String roadAddress,
			String lotAddress,
			String category,
			Instant observedAt) {

		public Request {
			require(providerPlaceId != null && providerPlaceId.matches("[0-9]{1,32}"),
					"providerPlaceId must contain one to 32 decimal digits");
			name = bounded(name, "name", 256, false);
			roadAddress = bounded(roadAddress, "roadAddress", 512, true);
			lotAddress = bounded(lotAddress, "lotAddress", 512, true);
			category = bounded(category, "category", 256, true);
			require(roadAddress != null || lotAddress != null,
					"one provider address must be present");
			Objects.requireNonNull(observedAt, "observedAt");
			require(observedAt.equals(observedAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS)),
					"observedAt must be UTC-second normalized");
			require(observedAt.toString().matches(
					"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z"),
					"observedAt must have the canonical UTC-second representation");
		}

		public String preferredAddress() {
			return this.roadAddress != null ? this.roadAddress : this.lotAddress;
		}
	}

	public record ExecutionContext(java.util.UUID jobId, long fence, java.util.UUID token) {
		public ExecutionContext {
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(token, "token");
			require(fence > 0, "execution fence must be positive");
		}
	}

	public record Result(StageResult general, StageResult businessHours) {

		public Result {
			Objects.requireNonNull(general, "general");
			Objects.requireNonNull(businessHours, "businessHours");
		}
	}

	public record StageResult(
			StageStatus status,
			List<ResearchFact> facts,
			Failure failure,
			boolean validSubsetOnly,
			boolean candidateCapDropped) {

		public StageResult {
			Objects.requireNonNull(status, "status");
			facts = List.copyOf(Objects.requireNonNull(facts, "facts"));
			require(facts.stream().noneMatch(Objects::isNull), "facts must not contain null");
			require((status == StageStatus.FAILED) == (failure != null),
					"only FAILED stages carry a failure");
			require(status != StageStatus.NOT_FOUND || facts.isEmpty(),
					"NOT_FOUND stages cannot contain facts");
			require(status != StageStatus.FAILED || facts.isEmpty(),
					"FAILED stages cannot contain facts");
			require(status != StageStatus.AVAILABLE || !facts.isEmpty(),
					"AVAILABLE stages require at least one fact");
			require(!facts.isEmpty() || !validSubsetOnly && !candidateCapDropped,
					"empty stages cannot claim subset or cap preservation");
		}

		public static StageResult failed(Failure failure) {
			return new StageResult(StageStatus.FAILED, List.of(), failure, false, false);
		}
	}

	public record Failure(FailureReason reason, boolean retryable, int retryAfterSeconds) {

		public Failure {
			Objects.requireNonNull(reason, "reason");
			require(retryAfterSeconds >= 0 && retryAfterSeconds <= 900,
					"retryAfterSeconds is outside its bound");
			boolean retryableReason = reason == FailureReason.PROVIDER_TIMEOUT
					|| reason == FailureReason.PROVIDER_RATE_LIMITED
					|| reason == FailureReason.PROVIDER_SERVER_ERROR
					|| reason == FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE;
			require(retryable == retryableReason,
					"failure retryability must match its closed reason");
			require(retryable ? retryAfterSeconds >= 1 : retryAfterSeconds == 0,
					"failure retry delay does not match retryability");
		}
	}

	public enum StageStatus {
		AVAILABLE, NOT_FOUND, CONFLICTED, FAILED
	}

	public enum FailureReason {
		PROVIDER_TIMEOUT,
		PROVIDER_RATE_LIMITED,
		PROVIDER_SERVER_ERROR,
		PROVIDER_TRANSPORT_UNAVAILABLE,
		RETRY_AFTER_OUT_OF_POLICY,
		PROVIDER_CLIENT_ERROR,
		PROVIDER_RESPONSE_INVALID,
		PROVIDER_RESPONSE_TOO_LARGE,
		PROVIDER_POLICY_REJECTED,
		SOURCE_IDENTITY_UNVERIFIED,
		UNSUPPORTED_HOURS_SHAPE
	}

	private static String bounded(String value, String name, int bytes, boolean nullable) {
		if (value == null) {
			require(nullable, name + " must be present");
			return null;
		}
		require(!value.isBlank() && value.equals(value.trim())
				&& value.indexOf('\n') < 0 && value.indexOf('\r') < 0
				&& value.getBytes(StandardCharsets.UTF_8).length <= bytes,
				name + " is outside its bound");
		return value;
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}
}
