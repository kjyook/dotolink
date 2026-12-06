package com.pinpop.placeresolution.application.service.proof;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import javax.crypto.SecretKey;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.port.in.IssueAsyncPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofCommand;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult.Reason;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceQuery;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolution;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolver;

/** Dormant dual proof verifier and v2 issuer; Work 3 owns runtime composition. */
public final class PlaceSaveProofV2Service
		implements PlaceSaveProofV2Issuer, VerifyPlaceSaveProofUseCase,
		IssueAsyncPlaceSaveProofUseCase {

	private static final long REFERENCE_RESOLUTION_BUDGET_MILLIS = 750;

	private final PlaceSaveProofService v1;

	private final PlaceSaveProofKeyring keyring;

	private final Clock clock;

	private final PlaceSaveProofWireCodec wireCodec;

	private final SourceContextReferenceResolver referenceResolver;

	public PlaceSaveProofV2Service(
			PlaceSaveProofService v1,
			PlaceSaveProofKeyring keyring,
			Clock clock,
			SecureRandom secureRandom,
			SourceContextReferenceResolver referenceResolver) {
		this.v1 = Objects.requireNonNull(v1, "v1");
		this.keyring = Objects.requireNonNull(keyring, "keyring");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.wireCodec = new PlaceSaveProofWireCodec(
				Objects.requireNonNull(secureRandom, "secureRandom"));
		this.referenceResolver = Objects.requireNonNull(
				referenceResolver, "referenceResolver");
	}

	@Override
	public PlaceSaveProofIssueResult issueV2(PlaceSaveProofClaimsV2.Input input) {
		Objects.requireNonNull(input, "input");
		if (!this.keyring.enabled()) {
			return unavailable(PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE);
		}
		byte[] plaintext = null;
		try {
			long issuedAt = this.clock.instant().getEpochSecond();
			long expiresAt = Math.addExact(issuedAt, PlaceSaveProofContract.TTL_SECONDS);
			PlaceSaveProofClaimsV2 claims = CanonicalPlaceSaveProofJsonV2.fromInput(
					input, issuedAt, expiresAt);
			PlaceSaveProofV2Contract.validate(claims);
			plaintext = CanonicalPlaceSaveProofJsonV2.serialize(claims);
			return new PlaceSaveProofIssueResult.Issued(this.wireCodec.encrypt(
					this.keyring.activeKid(), this.keyring.activeKey(), plaintext));
		}
		catch (CanonicalPlaceSaveProofJsonV2.PayloadTooLargeException
				| PlaceSaveProofWireCodec.TokenTooLargeException exception) {
			return unavailable(PlaceSaveProofIssueResult.Reason.PAYLOAD_TOO_LARGE);
		}
		catch (GeneralSecurityException exception) {
			return unavailable(PlaceSaveProofIssueResult.Reason.ENCRYPTION_FAILED);
		}
		finally {
			if (plaintext != null) {
				Arrays.fill(plaintext, (byte) 0);
			}
		}
	}

	@Override
	public IssueAsyncPlaceSaveProofUseCase.Result issue(
			IssueAsyncPlaceSaveProofUseCase.Command command) {
		Objects.requireNonNull(command, "command");
		if (!this.keyring.enabled()) return new IssueAsyncPlaceSaveProofUseCase.Unavailable();
		byte[] plaintext = null;
		try {
			long issuedAt = this.clock.instant().getEpochSecond();
			long resultExpiresAt = command.resultExpiresAt().getEpochSecond();
			if (issuedAt >= resultExpiresAt) return new IssueAsyncPlaceSaveProofUseCase.Unavailable();
			long expiresAt = Math.min(Math.addExact(
					issuedAt, PlaceSaveProofContract.TTL_SECONDS), resultExpiresAt);
			var sourceValue = command.selection().source();
			long observedAt = command.snapshotReference()
					.providerSnapshotObservedAt().getEpochSecond();
			PlaceSaveProofClaims.PreviewObservation preview = sourceValue.previewImageUrl() == null
					? null : new PlaceSaveProofClaims.PreviewObservation(
							sourceValue.previewImageUrl(), observedAt,
							PlaceSaveProofContract.PREVIEW_RETENTION);
			PlaceSaveProofClaims.Source source = new PlaceSaveProofClaims.Source(
					sourceValue.normalizedUrl(), sourceValue.platform(),
					sourceValue.resolvedContentType(), preview);
			List<PlaceSaveProofClaimsV2.Candidate> candidates = command.selection().places()
					.stream().flatMap(place -> place.candidates().stream().map(candidate ->
							proofCandidate(place.placeContextId(), candidate))).toList();
			var reference = command.snapshotReference();
			var digests = new com.pinpop.placeresolution.application.port.out.context
					.SourceContextDigests(reference.sourceContentSha256(),
							reference.extractionContractSha256(),
							reference.extractionOutputSha256(),
							reference.canonicalOutputJson());
			PlaceSaveProofClaimsV2 validated = CanonicalPlaceSaveProofJsonV2.fromInput(
					new PlaceSaveProofClaimsV2.Input(command.jobId().toString(), source,
							digests, candidates), 0, PlaceSaveProofContract.TTL_SECONDS);
			PlaceSaveProofClaimsV3 claims = new PlaceSaveProofClaimsV3(
					PlaceSaveProofV3Contract.VERSION, PlaceSaveProofV3Contract.PURPOSE,
					PlaceSaveProofV3Contract.SCHEMA, command.jobId().toString(),
					command.ownerId(), command.jobId(), command.resultRevision(),
					command.resultDigest(), resultExpiresAt, issuedAt, expiresAt, observedAt,
					PlaceSaveProofContract.SNAPSHOT_REVISION, source,
					reference.sourceContentSha256(), reference.extractionContractSha256(),
					reference.extractionOutputSha256(), reference.canonicalOutputJson(),
					validated.contextIdentities(), candidates);
			PlaceSaveProofV3Contract.validate(claims);
			plaintext = CanonicalPlaceSaveProofJsonV3.serialize(claims);
			String proof = this.wireCodec.encrypt(
					this.keyring.activeKid(), this.keyring.activeKey(), plaintext);
			return new IssueAsyncPlaceSaveProofUseCase.Issued(
					proof, java.time.Instant.ofEpochSecond(expiresAt));
		}
		catch (RuntimeException | GeneralSecurityException failure) {
			return new IssueAsyncPlaceSaveProofUseCase.Unavailable();
		}
		finally {
			if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
		}
	}

	private static PlaceSaveProofClaimsV2.Candidate proofCandidate(
			String placeContextId,
			PreparedAsyncPlaceCandidateResolution.Candidate candidate) {
		return new PlaceSaveProofClaimsV2.Candidate(
				placeContextId, candidate.candidateId(), candidate.provider(),
				candidate.providerPlaceId(), candidate.placeName(), candidate.categoryName(),
				candidate.categoryGroupCode(), candidate.categoryGroupName(), candidate.phone(),
				candidate.addressName(), candidate.roadAddressName(), candidate.longitude(),
				candidate.latitude(), candidate.placeUrl(), candidate.providerRank(),
				"VERIFIED".equals(candidate.regionMatch()) ? "VERIFIED" : "NOT_CONSTRAINED");
	}

	@Override
	public VerifyPlaceSaveProofResult verify(VerifyPlaceSaveProofCommand command) {
		Objects.requireNonNull(command, "command");
		if (!this.keyring.enabled()) {
			return rejected(Reason.CAPABILITY_UNAVAILABLE);
		}
		PlaceSaveProofWireCodec.ParsedWire wire;
		try {
			wire = PlaceSaveProofWireCodec.parse(command.saveProof());
		}
		catch (PlaceSaveProofWireCodec.TokenTooLargeException exception) {
			return rejected(Reason.PAYLOAD_TOO_LARGE);
		}
		catch (PlaceSaveProofWireCodec.InvalidWireException exception) {
			return rejected(Reason.INVALID_FORMAT);
		}
		SecretKey key = this.keyring.key(wire.kid());
		if (key == null) {
			return rejected(Reason.UNKNOWN_KEY);
		}
		byte[] plaintext;
		try {
			plaintext = PlaceSaveProofWireCodec.decrypt(wire, key);
		}
		catch (GeneralSecurityException exception) {
			return rejected(Reason.AUTHENTICATION_FAILED);
		}
		try {
			if (startsWith(plaintext, "{\"v\":1,")) {
				return this.v1.verify(command);
			}
			if (startsWith(plaintext, "{\"v\":3,")) {
				return verifyV3(plaintext, command);
			}
			if (!startsWith(plaintext, "{\"v\":2,")) {
				return startsWith(plaintext, "{\"v\":")
						? rejected(Reason.UNSUPPORTED_VERSION)
						: rejected(Reason.PAYLOAD_INVALID);
			}
			PlaceSaveProofClaimsV2 claims;
			try {
				claims = CanonicalPlaceSaveProofJsonV2.parse(plaintext);
			}
			catch (CanonicalPlaceSaveProofJsonV2.InvalidPayloadException
					| CanonicalPlaceSaveProofJsonV2.PayloadTooLargeException
					| IllegalArgumentException exception) {
				return rejected(Reason.PAYLOAD_INVALID);
			}
			if (claims.v() != PlaceSaveProofV2Contract.VERSION) {
				return rejected(Reason.UNSUPPORTED_VERSION);
			}
			if (!PlaceSaveProofContract.PURPOSE.equals(claims.purpose())) {
				return rejected(Reason.PURPOSE_MISMATCH);
			}
			try {
				PlaceSaveProofV2Contract.validate(claims);
			}
			catch (IllegalArgumentException exception) {
				return rejected(Reason.PAYLOAD_INVALID);
			}
			long now = this.clock.instant().getEpochSecond();
			if (claims.issuedAt() > now
					&& claims.issuedAt() - now
							> PlaceSaveProofContract.ALLOWED_FUTURE_SKEW_SECONDS) {
				return rejected(Reason.NOT_YET_VALID);
			}
			if (now >= claims.expiresAt()) {
				return rejected(Reason.EXPIRED);
			}
			return verifySelection(claims, command.selectedCandidateIds());
		}
		finally {
			Arrays.fill(plaintext, (byte) 0);
		}
	}

	private VerifyPlaceSaveProofResult verifyV3(
			byte[] plaintext, VerifyPlaceSaveProofCommand command) {
		PlaceSaveProofClaimsV3 claims;
		try {
			claims = CanonicalPlaceSaveProofJsonV3.parse(plaintext);
			PlaceSaveProofV3Contract.validate(claims);
		}
		catch (RuntimeException invalid) {
			return rejected(Reason.PAYLOAD_INVALID);
		}
		if (command.authenticatedOwnerId() == null
				|| !claims.ownerId().equals(command.authenticatedOwnerId())) {
			return rejected(Reason.PAYLOAD_INVALID);
		}
		long now = this.clock.instant().getEpochSecond();
		if (claims.issuedAt() > now
				&& claims.issuedAt() - now > PlaceSaveProofContract.ALLOWED_FUTURE_SKEW_SECONDS) {
			return rejected(Reason.NOT_YET_VALID);
		}
		if (now >= claims.expiresAt() || now >= claims.resultExpiresAt()) {
			return rejected(Reason.EXPIRED);
		}
		// Proof claims are self-contained. Current Job/result checks belong to
		// result issuance; new-save rights remain gated by the save transaction.
		return verifySelectionV3(claims, command.selectedCandidateIds());
	}

	private VerifyPlaceSaveProofResult verifySelectionV3(
			PlaceSaveProofClaimsV3 claims, List<String> selectedCandidateIds) {
		if (selectedCandidateIds.isEmpty()
				|| selectedCandidateIds.size() > PlaceSaveProofContract.MAX_SELECTIONS
				|| selectedCandidateIds.stream().anyMatch(
						candidateId -> candidateId == null || candidateId.isBlank()
								|| candidateId.length() > 80)
				|| new HashSet<>(selectedCandidateIds).size() != selectedCandidateIds.size()) {
			return rejected(Reason.INVALID_SELECTION);
		}
		Map<String, PlaceSaveProofClaimsV2.Candidate> candidates = new HashMap<>();
		for (PlaceSaveProofClaimsV2.Candidate candidate : claims.candidates()) {
			candidates.put(candidate.candidateId(), candidate);
		}
		Set<String> selectedContexts = new HashSet<>();
		List<PlaceSaveProofClaimsV2.Candidate> selected = new ArrayList<>();
		for (String selectedId : selectedCandidateIds) {
			PlaceSaveProofClaimsV2.Candidate candidate = candidates.get(selectedId);
			if (candidate == null || !selectedContexts.add(candidate.placeContextId())) {
				return rejected(Reason.INVALID_SELECTION);
			}
			selected.add(candidate);
		}
		SourceContextReferenceResolution resolution;
		try {
			resolution = this.referenceResolver.resolve(new SourceContextReferenceQuery(
					claims.sourceContentSha256(), claims.extractionContractSha256(),
					claims.extractionOutputSha256(), selected.stream()
							.map(PlaceSaveProofClaimsV2.Candidate::placeContextId).toList()),
					REFERENCE_RESOLUTION_BUDGET_MILLIS);
		}
		catch (RuntimeException unavailable) {
			return rejected(Reason.CAPABILITY_UNAVAILABLE);
		}
		if (!(resolution instanceof SourceContextReferenceResolution.Resolved resolved)) {
			return resolution instanceof SourceContextReferenceResolution.Rejected rejected
					&& (rejected.reason() == SourceContextReferenceResolution.Reason.TIMED_OUT
							|| rejected.reason() == SourceContextReferenceResolution.Reason.UNAVAILABLE)
							? rejected(Reason.CAPABILITY_UNAVAILABLE)
							: rejected(Reason.PAYLOAD_INVALID);
		}
		Map<String, String> proofNames = new HashMap<>();
		for (PlaceSaveProofClaimsV2.ContextIdentity identity : claims.contextIdentities()) {
			proofNames.put(identity.placeContextId(), identity.captionPlaceName());
		}
		List<VerifiedPlaceSaveHandoff.SelectedCandidate> trusted = new ArrayList<>();
		for (PlaceSaveProofClaimsV2.Candidate candidate : selected) {
			String proofName = proofNames.get(candidate.placeContextId());
			String storedName = resolved.captionPlaceNames().get(candidate.placeContextId());
			if (proofName == null || !proofName.equals(storedName)) {
				return rejected(Reason.PAYLOAD_INVALID);
			}
			trusted.add(toTrusted(candidate, storedName));
		}
		return new VerifiedPlaceSaveHandoff(
				claims.requestId(), claims.issuedAt(), claims.expiresAt(),
				claims.providerSnapshotObservedAt(), claims.snapshotRevision(),
				toTrusted(claims.source()), trusted,
				new VerifiedPlaceSaveHandoff.SourceContextReference(
						resolved.snapshotId(), claims.sourceContentSha256(),
						claims.extractionContractSha256(), claims.extractionOutputSha256()), 3);
	}

	private VerifyPlaceSaveProofResult verifySelection(
			PlaceSaveProofClaimsV2 claims, List<String> selectedCandidateIds) {
		if (selectedCandidateIds.isEmpty()
				|| selectedCandidateIds.size() > PlaceSaveProofContract.MAX_SELECTIONS
				|| selectedCandidateIds.stream().anyMatch(
						candidateId -> candidateId == null || candidateId.isBlank()
								|| candidateId.length() > 80)
				|| new HashSet<>(selectedCandidateIds).size() != selectedCandidateIds.size()) {
			return rejected(Reason.INVALID_SELECTION);
		}
		Map<String, PlaceSaveProofClaimsV2.Candidate> candidates = new HashMap<>();
		for (PlaceSaveProofClaimsV2.Candidate candidate : claims.candidates()) {
			candidates.put(candidate.candidateId(), candidate);
		}
		Set<String> selectedContexts = new HashSet<>();
		List<PlaceSaveProofClaimsV2.Candidate> selected = new ArrayList<>();
		for (String selectedId : selectedCandidateIds) {
			PlaceSaveProofClaimsV2.Candidate candidate = candidates.get(selectedId);
			if (candidate == null || !selectedContexts.add(candidate.placeContextId())) {
				return rejected(Reason.INVALID_SELECTION);
			}
			selected.add(candidate);
		}
		SourceContextReferenceResolution resolution;
		try {
			resolution = this.referenceResolver.resolve(new SourceContextReferenceQuery(
					claims.sourceContentSha256(), claims.extractionContractSha256(),
					claims.extractionOutputSha256(), selected.stream()
							.map(PlaceSaveProofClaimsV2.Candidate::placeContextId).toList()),
					REFERENCE_RESOLUTION_BUDGET_MILLIS);
		}
		catch (RuntimeException exception) {
			return rejected(Reason.CAPABILITY_UNAVAILABLE);
		}
		if (resolution instanceof SourceContextReferenceResolution.Rejected rejected) {
			return rejected(rejected.reason()
					== SourceContextReferenceResolution.Reason.TIMED_OUT
					|| rejected.reason() == SourceContextReferenceResolution.Reason.UNAVAILABLE
							? Reason.CAPABILITY_UNAVAILABLE : Reason.PAYLOAD_INVALID);
		}
		if (!(resolution instanceof SourceContextReferenceResolution.Resolved resolved)) {
			return rejected(Reason.PAYLOAD_INVALID);
		}
		Map<String, String> proofNames = new HashMap<>();
		for (PlaceSaveProofClaimsV2.ContextIdentity identity : claims.contextIdentities()) {
			proofNames.put(identity.placeContextId(), identity.captionPlaceName());
		}
		List<VerifiedPlaceSaveHandoff.SelectedCandidate> trusted = new ArrayList<>();
		for (PlaceSaveProofClaimsV2.Candidate candidate : selected) {
			String proofName = proofNames.get(candidate.placeContextId());
			String storedName = resolved.captionPlaceNames().get(candidate.placeContextId());
			if (proofName == null || !proofName.equals(storedName)) {
				return rejected(Reason.PAYLOAD_INVALID);
			}
			trusted.add(toTrusted(candidate, storedName));
		}
		return new VerifiedPlaceSaveHandoff(
				claims.requestId(), claims.issuedAt(), claims.expiresAt(),
				claims.providerSnapshotObservedAt(), claims.snapshotRevision(),
				toTrusted(claims.source()), trusted,
				new VerifiedPlaceSaveHandoff.SourceContextReference(
						resolved.snapshotId(), claims.sourceContentSha256(),
						claims.extractionContractSha256(), claims.extractionOutputSha256()), 2);
	}

	private static VerifiedPlaceSaveHandoff.Source toTrusted(
			PlaceSaveProofClaims.Source source) {
		VerifiedPlaceSaveHandoff.PreviewObservation preview = source.previewObservation() == null
				? null : new VerifiedPlaceSaveHandoff.PreviewObservation(
						source.previewObservation().url(), source.previewObservation().observedAt(),
						source.previewObservation().retentionClass());
		return new VerifiedPlaceSaveHandoff.Source(
				source.normalizedUrl(), source.platform(), source.resolvedContentType(), preview);
	}

	private static VerifiedPlaceSaveHandoff.SelectedCandidate toTrusted(
			PlaceSaveProofClaimsV2.Candidate candidate, String captionPlaceName) {
		return new VerifiedPlaceSaveHandoff.SelectedCandidate(
				candidate.placeContextId(), captionPlaceName, candidate.candidateId(),
				candidate.provider(), candidate.providerPlaceId(), candidate.placeName(),
				optionalProviderText(candidate.categoryName()),
				optionalProviderText(candidate.categoryGroupCode()),
				optionalProviderText(candidate.categoryGroupName()),
				optionalProviderText(candidate.phone()),
				optionalProviderText(candidate.addressName()),
				optionalProviderText(candidate.roadAddressName()),
				candidate.longitude(), candidate.latitude(),
				candidate.placeUrl(), candidate.providerRank(), candidate.regionMatch());
	}

	private static String optionalProviderText(String value) {
		return value != null && value.isEmpty() ? null : value;
	}

	private static boolean startsWith(byte[] value, String expected) {
		byte[] prefix = expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		if (value.length < prefix.length) {
			return false;
		}
		for (int index = 0; index < prefix.length; index++) {
			if (value[index] != prefix[index]) {
				return false;
			}
		}
		return true;
	}

	private static PlaceSaveProofIssueResult unavailable(
			PlaceSaveProofIssueResult.Reason reason) {
		return new PlaceSaveProofIssueResult.Unavailable(reason);
	}

	private static VerifyPlaceSaveProofResult rejected(Reason reason) {
		return new VerifyPlaceSaveProofResult.Rejected(reason);
	}

	@Override
	public String toString() {
		return "PlaceSaveProofV2Service[capability=" + this.keyring.capability()
				+ ", fields=<redacted>]";
	}
}
