package com.pinpop.placeresolution.application.service.proof;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Authenticated async proof claims; source-context output remains its immutable v2 canonical JSON. */
record PlaceSaveProofClaimsV3(
		int v,
		String purpose,
		String resolutionSchemaVersion,
		String requestId,
		UUID ownerId,
		UUID jobId,
		long resultRevision,
		byte[] resultDigest,
		long resultExpiresAt,
		long issuedAt,
		long expiresAt,
		long providerSnapshotObservedAt,
		int snapshotRevision,
		PlaceSaveProofClaims.Source source,
		byte[] sourceContentSha256,
		byte[] extractionContractSha256,
		byte[] extractionOutputSha256,
		String canonicalOutputJson,
		List<PlaceSaveProofClaimsV2.ContextIdentity> contextIdentities,
		List<PlaceSaveProofClaimsV2.Candidate> candidates) {

	PlaceSaveProofClaimsV3 {
		Objects.requireNonNull(purpose, "purpose");
		Objects.requireNonNull(resolutionSchemaVersion, "resolutionSchemaVersion");
		Objects.requireNonNull(requestId, "requestId");
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(jobId, "jobId");
		resultDigest = digest(resultDigest, "resultDigest");
		Objects.requireNonNull(source, "source");
		sourceContentSha256 = digest(sourceContentSha256, "sourceContentSha256");
		extractionContractSha256 = digest(extractionContractSha256, "extractionContractSha256");
		extractionOutputSha256 = digest(extractionOutputSha256, "extractionOutputSha256");
		if (canonicalOutputJson == null || canonicalOutputJson.isEmpty()) throw new IllegalArgumentException();
		contextIdentities = List.copyOf(contextIdentities);
		candidates = List.copyOf(candidates);
	}

	@Override public byte[] resultDigest() { return this.resultDigest.clone(); }
	@Override public byte[] sourceContentSha256() { return this.sourceContentSha256.clone(); }
	@Override public byte[] extractionContractSha256() { return this.extractionContractSha256.clone(); }
	@Override public byte[] extractionOutputSha256() { return this.extractionOutputSha256.clone(); }

	private static byte[] digest(byte[] value, String field) {
		if (value == null || value.length != 32) {
			throw new IllegalArgumentException(field + " must contain exactly 32 bytes");
		}
		return value.clone();
	}
}
