package com.pinpop.placeresolution.application.service.proof;

import java.util.Set;

/** Extra time, owner and immutable-result invariants for authenticated plaintext v3. */
final class PlaceSaveProofV3Contract {

	static final int VERSION = 3;
	static final String PURPOSE = "ASYNC_SAVED_PLACE_CARD_BATCH_V1";
	static final String SCHEMA = "extraction-job-selection.v1";
	private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;

	private PlaceSaveProofV3Contract() { }

	static void validate(PlaceSaveProofClaimsV3 claims) {
		if (claims.v() != VERSION || !PURPOSE.equals(claims.purpose())
				|| !SCHEMA.equals(claims.resolutionSchemaVersion())
				|| !claims.requestId().equals(claims.jobId().toString())
				|| claims.ownerId().variant() != 2 || claims.jobId().variant() != 2
				|| claims.resultRevision() < 1 || claims.resultRevision() > MAX_SAFE_INTEGER
				|| claims.snapshotRevision() != PlaceSaveProofContract.SNAPSHOT_REVISION
				|| claims.providerSnapshotObservedAt() < 0
				|| claims.providerSnapshotObservedAt() > claims.issuedAt()
				|| claims.issuedAt() < 0 || claims.issuedAt() >= claims.expiresAt()
				|| claims.resultExpiresAt() < claims.expiresAt()
				|| claims.expiresAt() != Math.min(
						claims.issuedAt() + PlaceSaveProofContract.TTL_SECONDS,
						claims.resultExpiresAt())) {
			throw invalid();
		}
		PlaceSaveProofContract.validateSource(claims.source(), claims.providerSnapshotObservedAt());
		// Reuse the complete v2 source-context/candidate invariant with a synthetic v2 clock.
		PlaceSaveProofV2Contract.validate(new PlaceSaveProofClaimsV2(
				PlaceSaveProofV2Contract.VERSION, PlaceSaveProofContract.PURPOSE,
				PlaceSaveProofV2Contract.RESOLUTION_SCHEMA_VERSION, claims.requestId(),
				claims.providerSnapshotObservedAt(),
				claims.providerSnapshotObservedAt() + PlaceSaveProofContract.TTL_SECONDS,
				claims.providerSnapshotObservedAt(), claims.snapshotRevision(), claims.source(),
				claims.sourceContentSha256(), claims.extractionContractSha256(),
				claims.extractionOutputSha256(), claims.canonicalOutputJson(),
				claims.contextIdentities(), claims.candidates()));
		if (claims.candidates().stream().anyMatch(candidate ->
				!Set.of("VERIFIED", "UNVERIFIED", "NOT_CONSTRAINED")
						.contains(candidate.regionMatch()))) throw invalid();
	}

	private static IllegalArgumentException invalid() {
		return new IllegalArgumentException("place save proof v3 payload is invalid");
	}
}
