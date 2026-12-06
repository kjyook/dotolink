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

import javax.crypto.SecretKey;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofCommand;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult.Reason;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase;

/** JDK-only issuer/verifier; it performs no I/O and owns its Clock, CSPRNG and keyring. */
public final class PlaceSaveProofService
		implements PlaceSaveProofIssuer, VerifyPlaceSaveProofUseCase {

	private final PlaceSaveProofKeyring keyring;

	private final Clock clock;

	private final PlaceSaveProofWireCodec wireCodec;

	public PlaceSaveProofService(
			PlaceSaveProofKeyring keyring,
			Clock clock,
			SecureRandom secureRandom) {
		this.keyring = Objects.requireNonNull(keyring, "keyring");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.wireCodec = new PlaceSaveProofWireCodec(
				Objects.requireNonNull(secureRandom, "secureRandom"));
	}

	public PlaceSaveProofKeyring.Capability capability() {
		return this.keyring.capability();
	}

	@Override
	public PlaceSaveProofIssueResult issue(PlaceSaveProofClaims.Input input) {
		Objects.requireNonNull(input, "input");
		if (!this.keyring.enabled()) {
			return unavailable(PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE);
		}
		byte[] plaintext = null;
		try {
			long issuedAt = this.clock.instant().getEpochSecond();
			long expiresAt = Math.addExact(issuedAt, PlaceSaveProofContract.TTL_SECONDS);
			PlaceSaveProofClaims claims = new PlaceSaveProofClaims(
					PlaceSaveProofContract.VERSION,
					PlaceSaveProofContract.PURPOSE,
					PlaceSaveProofContract.RESOLUTION_SCHEMA_VERSION,
					input.requestId(),
					issuedAt,
					expiresAt,
					issuedAt,
					PlaceSaveProofContract.SNAPSHOT_REVISION,
					input.source(),
					input.candidates());
			PlaceSaveProofContract.validatePayloadInvariants(claims);
			plaintext = CanonicalPlaceSaveProofJson.serialize(claims);
			String token = this.wireCodec.encrypt(
					this.keyring.activeKid(), this.keyring.activeKey(), plaintext);
			return new PlaceSaveProofIssueResult.Issued(token);
		}
		catch (CanonicalPlaceSaveProofJson.PayloadTooLargeException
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
			if (plaintext.length > PlaceSaveProofContract.MAX_PLAINTEXT_BYTES) {
				return rejected(Reason.PAYLOAD_TOO_LARGE);
			}
			PlaceSaveProofClaims claims;
			try {
				claims = CanonicalPlaceSaveProofJson.parse(plaintext);
				byte[] canonical = CanonicalPlaceSaveProofJson.serialize(claims);
				try {
					if (!Arrays.equals(plaintext, canonical)) {
						return rejected(Reason.PAYLOAD_INVALID);
					}
				}
				finally {
					Arrays.fill(canonical, (byte) 0);
				}
				PlaceSaveProofContract.validatePayloadInvariants(claims);
			}
			catch (CanonicalPlaceSaveProofJson.InvalidPayloadException
					| CanonicalPlaceSaveProofJson.PayloadTooLargeException
					| IllegalArgumentException exception) {
				return rejected(Reason.PAYLOAD_INVALID);
			}

			if (claims.v() != PlaceSaveProofContract.VERSION) {
				return rejected(Reason.UNSUPPORTED_VERSION);
			}
			if (!PlaceSaveProofContract.PURPOSE.equals(claims.purpose())) {
				return rejected(Reason.PURPOSE_MISMATCH);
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

	private static VerifyPlaceSaveProofResult verifySelection(
			PlaceSaveProofClaims claims,
			List<String> selectedCandidateIds) {
		if (selectedCandidateIds.isEmpty()
				|| selectedCandidateIds.size() > PlaceSaveProofContract.MAX_SELECTIONS
				|| selectedCandidateIds.stream().anyMatch(
						candidateId -> candidateId == null || candidateId.length() < 6
								|| candidateId.length() > 7)) {
			return rejected(Reason.INVALID_SELECTION);
		}
		Set<String> unique = new HashSet<>(selectedCandidateIds);
		if (unique.size() != selectedCandidateIds.size()) {
			return rejected(Reason.INVALID_SELECTION);
		}
		Map<String, PlaceSaveProofClaims.Candidate> candidates = new HashMap<>();
		for (PlaceSaveProofClaims.Candidate candidate : claims.candidates()) {
			candidates.put(candidate.candidateId(), candidate);
		}
		Set<String> selectedContexts = new HashSet<>();
		List<VerifiedPlaceSaveHandoff.SelectedCandidate> trusted = new ArrayList<>();
		for (String selectedId : selectedCandidateIds) {
			PlaceSaveProofClaims.Candidate candidate = candidates.get(selectedId);
			if (candidate == null || !selectedContexts.add(candidate.placeContextId())) {
				return rejected(Reason.INVALID_SELECTION);
			}
			trusted.add(toTrusted(candidate));
		}
		return new VerifiedPlaceSaveHandoff(
				claims.requestId(), claims.issuedAt(), claims.expiresAt(),
				claims.providerSnapshotObservedAt(), claims.snapshotRevision(),
				toTrusted(claims.source()), trusted);
	}

	private static VerifiedPlaceSaveHandoff.Source toTrusted(
			PlaceSaveProofClaims.Source source) {
		VerifiedPlaceSaveHandoff.PreviewObservation preview = source.previewObservation() == null
				? null
				: new VerifiedPlaceSaveHandoff.PreviewObservation(
						source.previewObservation().url(),
						source.previewObservation().observedAt(),
						source.previewObservation().retentionClass());
		return new VerifiedPlaceSaveHandoff.Source(
				source.normalizedUrl(), source.platform(), source.resolvedContentType(), preview);
	}

	private static VerifiedPlaceSaveHandoff.SelectedCandidate toTrusted(
			PlaceSaveProofClaims.Candidate candidate) {
		return new VerifiedPlaceSaveHandoff.SelectedCandidate(
				candidate.placeContextId(), candidate.captionPlaceName(), candidate.candidateId(),
				candidate.provider(), candidate.providerPlaceId(), candidate.placeName(),
				candidate.categoryName(), candidate.categoryGroupCode(),
				candidate.categoryGroupName(), candidate.phone(), candidate.addressName(),
				candidate.roadAddressName(), candidate.longitude(), candidate.latitude(),
				candidate.placeUrl(), candidate.providerRank(), candidate.regionMatch());
	}

	private static PlaceSaveProofIssueResult unavailable(PlaceSaveProofIssueResult.Reason reason) {
		return new PlaceSaveProofIssueResult.Unavailable(reason);
	}

	private static VerifyPlaceSaveProofResult rejected(Reason reason) {
		return new VerifyPlaceSaveProofResult.Rejected(reason);
	}

	@Override
	public String toString() {
		return "PlaceSaveProofService[capability=" + capability() + ", fields=<redacted>]";
	}
}
