package com.pinpop.placeresolution.application.service.proof;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;

/** Exact semantic invariants for authenticated plaintext v2. */
final class PlaceSaveProofV2Contract {

	static final int VERSION = 2;

	static final String RESOLUTION_SCHEMA_VERSION =
			"instagram-place-candidate-resolution.v3";

	private static final Pattern CANDIDATE_ID = Pattern.compile(
			"^pc-(?:[1-9]|10):kakao:[0-9]{1,32}$");

	private PlaceSaveProofV2Contract() {
	}

	static void validate(PlaceSaveProofClaimsV2 claims) {
		if (claims.v() != VERSION
				|| !PlaceSaveProofContract.PURPOSE.equals(claims.purpose())
				|| !RESOLUTION_SCHEMA_VERSION.equals(claims.resolutionSchemaVersion())
				|| claims.snapshotRevision() != PlaceSaveProofContract.SNAPSHOT_REVISION
				|| claims.issuedAt() < 0
				|| claims.providerSnapshotObservedAt() != claims.issuedAt()
				|| claims.issuedAt() > Long.MAX_VALUE - PlaceSaveProofContract.TTL_SECONDS
				|| claims.expiresAt() != claims.issuedAt() + PlaceSaveProofContract.TTL_SECONDS
				|| !PlaceResolutionContract.REQUEST_ID_PATTERN.matcher(claims.requestId()).matches()) {
			throw invalid();
		}
		PlaceSaveProofContract.validateSource(
				claims.source(), claims.providerSnapshotObservedAt());
		if (claims.contextIdentities().isEmpty() || claims.contextIdentities().size() > 10
				|| claims.candidates().isEmpty()
				|| claims.candidates().size() > PlaceSaveProofContract.MAX_CANDIDATES) {
			throw invalid();
		}
		Map<String, String> contexts = new HashMap<>();
		for (int index = 0; index < claims.contextIdentities().size(); index++) {
			PlaceSaveProofClaimsV2.ContextIdentity context = claims.contextIdentities().get(index);
			int expected = index + 1;
			if (context.placeOrdinal() != expected
					|| !("pc-" + expected).equals(context.placeContextId())
					|| contexts.put(context.placeContextId(), context.captionPlaceName()) != null) {
				throw invalid();
			}
			requireText(context.captionPlaceName());
		}
		Set<String> candidateIds = new HashSet<>();
		int previousContext = 0;
		int previousRank = 0;
		String previousId = "";
		for (PlaceSaveProofClaimsV2.Candidate candidate : claims.candidates()) {
			validateCandidate(candidate, contexts);
			int context = Integer.parseInt(candidate.placeContextId().substring(3));
			if (context < previousContext
					|| context == previousContext && candidate.providerRank() < previousRank
					|| context == previousContext && candidate.providerRank() == previousRank
							&& candidate.candidateId().compareTo(previousId) <= 0
					|| !candidateIds.add(candidate.candidateId())) {
				throw invalid();
			}
			previousContext = context;
			previousRank = candidate.providerRank();
			previousId = candidate.candidateId();
		}
	}

	private static void validateCandidate(
			PlaceSaveProofClaimsV2.Candidate candidate, Map<String, String> contexts) {
		if (!contexts.containsKey(candidate.placeContextId())
				|| !CANDIDATE_ID.matcher(candidate.candidateId()).matches()
				|| !candidate.candidateId().equals(candidate.placeContextId()
						+ ":kakao:" + candidate.providerPlaceId())
				|| !"KAKAO".equals(candidate.provider())
				|| !PlaceResolutionContract.PROVIDER_PLACE_ID_PATTERN
						.matcher(candidate.providerPlaceId()).matches()
				|| candidate.providerRank() < 1 || candidate.providerRank() > 5
				|| !Set.of("VERIFIED", "UNVERIFIED", "NOT_CONSTRAINED")
						.contains(candidate.regionMatch())) {
			throw invalid();
		}
		for (String value : List.of(candidate.placeName(), candidate.placeUrl())) {
			requireText(value);
		}
		for (String value : new String[] {
			candidate.categoryName(), candidate.categoryGroupCode(),
			candidate.categoryGroupName(), candidate.phone(), candidate.addressName(),
			candidate.roadAddressName() }) {
			if (value != null) {
				PlaceSaveProofContract.requireWellFormedUnicode(value);
				if ((!value.isEmpty() && value.isBlank())
						|| value.indexOf('\u0000') >= 0
						|| value.getBytes(StandardCharsets.UTF_8).length
								> PlaceSaveProofContract.MAX_PLAINTEXT_BYTES) {
					throw invalid();
				}
			}
		}
		if (missingOptional(candidate.addressName())
				&& missingOptional(candidate.roadAddressName())
				|| candidate.longitude().compareTo(BigDecimal.valueOf(-180)) < 0
				|| candidate.longitude().compareTo(BigDecimal.valueOf(180)) > 0
				|| candidate.latitude().compareTo(BigDecimal.valueOf(-90)) < 0
				|| candidate.latitude().compareTo(BigDecimal.valueOf(90)) > 0
				|| !PlaceSaveProofContract.validPlaceUrl(
						candidate.placeUrl(), candidate.providerPlaceId())) {
			throw invalid();
		}
	}

	private static boolean missingOptional(String value) {
		return value == null || value.isEmpty();
	}

	private static void requireText(String value) {
		if (value == null || value.isBlank() || value.indexOf('\u0000') >= 0
				|| value.getBytes(StandardCharsets.UTF_8).length
						> PlaceSaveProofContract.MAX_PLAINTEXT_BYTES) {
			throw invalid();
		}
		PlaceSaveProofContract.requireWellFormedUnicode(value);
	}

	private static IllegalArgumentException invalid() {
		return new IllegalArgumentException("place save proof v2 payload is invalid");
	}
}
