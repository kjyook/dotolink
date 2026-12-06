package com.pinpop.placeresolution.application.service.proof;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofCommand;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;

class PlaceSaveProofServiceTest {

	private static final long NOW = 1_700_000_000L;

	private static final byte[] KEY_ONE = bytes(0);

	private static final byte[] KEY_TWO = bytes(32);

	@Test
	void canonicalJsonUsesExactOrderEscapingNullsUnicodeAndDecimalNormalization() {
		PlaceSaveProofClaims claims = claims(1, PlaceSaveProofContract.PURPOSE, NOW);
		PlaceSaveProofClaims.Candidate candidate = candidate(
				"pc-1", "kc-1-1", 1, "카페/\"\\\b\t\n\f\r", new BigDecimal("127.000"));
		claims = withCandidates(claims, List.of(candidate));

		String actual = new String(
				CanonicalPlaceSaveProofJson.serialize(claims), StandardCharsets.UTF_8);
		String expected = "{\"v\":1,\"purpose\":\"SAVED_PLACE_CARD_BATCH_V1\","
				+ "\"resolutionSchemaVersion\":\"instagram-place-candidate-resolution.v2\","
				+ "\"requestId\":\"request-1\",\"issuedAt\":1700000000,"
				+ "\"expiresAt\":1700000900,\"providerSnapshotObservedAt\":1700000000,"
				+ "\"snapshotRevision\":1,\"source\":{\"normalizedUrl\":"
				+ "\"https://www.instagram.com/p/ABCDE/\",\"platform\":\"INSTAGRAM\","
				+ "\"resolvedContentType\":\"POST\",\"previewObservation\":{\"url\":"
				+ "\"https://scontent.cdninstagram.com/image.jpg?x=1\","
				+ "\"observedAt\":1699999999,\"retentionClass\":"
				+ "\"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1\"}},\"candidates\":[{"
				+ "\"placeContextId\":\"pc-1\",\"captionPlaceName\":\"caption pc-1\","
				+ "\"candidateId\":\"kc-1-1\",\"provider\":\"KAKAO\","
				+ "\"providerPlaceId\":\"101\",\"placeName\":\"카페/\\\"\\\\\\b\\t\\n\\f\\r\","
				+ "\"categoryName\":null,\"categoryGroupCode\":\"CE7\","
				+ "\"categoryGroupName\":null,\"phone\":null,"
				+ "\"addressName\":\"서울시\",\"roadAddressName\":null,"
				+ "\"longitude\":\"127\",\"latitude\":\"37.5\","
				+ "\"placeUrl\":\"https://place.map.kakao.com/101\","
				+ "\"providerRank\":1,\"regionMatch\":\"VERIFIED\"}]}";

		assertThat(actual).isEqualTo(expected);

		PlaceSaveProofClaims.Candidate otherC0 = candidate(
				"pc-1", "kc-1-1", 1, "카페" + String.valueOf((char) 0x0001),
				new BigDecimal("127"));
		String otherC0Json = new String(CanonicalPlaceSaveProofJson.serialize(
				withCandidates(claims, List.of(otherC0))), StandardCharsets.UTF_8);
		assertThat(otherC0Json).contains("\"placeName\":\"카페\\u0001\"")
				.doesNotContain("카페" + String.valueOf((char) 0x0001));
	}

	@Test
	void issueAndVerifyRoundTripReturnsOnlyRequestedTrustedSubsetInRequestOrder() {
		PlaceSaveProofService service = service(keyring("k1", KEY_ONE), NOW, 0);
		PlaceSaveProofIssueResult issue = service.issue(input());

		assertThat(issue).isInstanceOf(PlaceSaveProofIssueResult.Issued.class);
		String proof = ((PlaceSaveProofIssueResult.Issued) issue).saveProof();
		String[] segments = proof.split("\\.", -1);
		assertThat(segments).hasSize(4);
		assertThat(segments[0]).isEqualTo("ppsp1");
		assertThat(segments[1]).isEqualTo("k1");
		assertThat(segments[2]).isEqualTo("AAECAwQFBgcICQoL");
		assertThat(Base64.getUrlDecoder().decode(segments[3])).hasSizeBetween(17, 98_320);
		assertThat(sha256Hex(Base64.getUrlDecoder().decode(segments[3])))
				.isEqualTo("dfd13e3c57f306573b8759130c7206c6d9430f52839eccca0e58a533c938d0a1");
		assertThat(proof.getBytes(StandardCharsets.US_ASCII)).hasSizeLessThanOrEqualTo(135_168);

		VerifyPlaceSaveProofResult result = service.verify(new VerifyPlaceSaveProofCommand(
				proof, List.of("kc-2-1", "kc-1-1")));

		assertThat(result).isInstanceOf(VerifiedPlaceSaveHandoff.class);
		VerifiedPlaceSaveHandoff verified = (VerifiedPlaceSaveHandoff) result;
		assertThat(verified.requestId()).isEqualTo("request-1");
		assertThat(verified.issuedAt()).isEqualTo(NOW);
		assertThat(verified.expiresAt()).isEqualTo(NOW + 900);
		assertThat(verified.providerSnapshotObservedAt()).isEqualTo(NOW);
		assertThat(verified.snapshotRevision()).isEqualTo(1);
		assertThat(verified.source().normalizedUrl())
				.isEqualTo("https://www.instagram.com/p/ABCDE/");
		assertThat(verified.source().previewObservation().url())
				.isEqualTo("https://scontent.cdninstagram.com/image.jpg?x=1");
		assertThat(verified.selectedCandidates())
				.extracting(VerifiedPlaceSaveHandoff.SelectedCandidate::candidateId)
				.containsExactly("kc-2-1", "kc-1-1");
	}

	@Test
	void randomNonceMakesRepeatedIssuanceDistinct() {
		PlaceSaveProofService service = service(keyring("k1", KEY_ONE), NOW, 5);

		String first = issued(service.issue(input()));
		String second = issued(service.issue(input()));

		assertThat(first).isNotEqualTo(second);
		assertThat(first.split("\\.")[2]).isNotEqualTo(second.split("\\.")[2]);
	}

	@Test
	void malformedUnknownAndAuthenticatedTamperFollowClosedPrecedence() {
		PlaceSaveProofService service = service(keyring("k1", KEY_ONE), NOW, 0);
		String proof = issued(service.issue(input()));
		int ciphertextStart = proof.lastIndexOf('.') + 1;
		char replacement = proof.charAt(ciphertextStart) == 'A' ? 'B' : 'A';
		String tampered = proof.substring(0, ciphertextStart) + replacement
				+ proof.substring(ciphertextStart + 1);

		assertReason(service.verify(command("ppsp2.k1.AAECAwQFBgcICQoL.AA")),
				VerifyPlaceSaveProofResult.Reason.INVALID_FORMAT);
		String[] paddedNonceSegments = proof.split("\\.", -1);
		paddedNonceSegments[2] += "=";
		assertReason(service.verify(command(String.join(".", paddedNonceSegments))),
				VerifyPlaceSaveProofResult.Reason.INVALID_FORMAT);
		assertReason(service.verify(command(proof.replace(".k1.", ".retired."))),
				VerifyPlaceSaveProofResult.Reason.UNKNOWN_KEY);
		assertReason(service.verify(command(tampered)),
				VerifyPlaceSaveProofResult.Reason.AUTHENTICATION_FAILED);
		assertReason(service.verify(command(tamperDecodedSegment(proof, 2, 0))),
				VerifyPlaceSaveProofResult.Reason.AUTHENTICATION_FAILED);
		assertReason(service.verify(command(tamperDecodedSegment(proof, 3, -1))),
				VerifyPlaceSaveProofResult.Reason.AUTHENTICATION_FAILED);
		assertReason(service(keyring("k1", KEY_TWO), NOW, 0).verify(command(proof)),
				VerifyPlaceSaveProofResult.Reason.AUTHENTICATION_FAILED);
		assertReason(service.verify(command("x".repeat(135_169))),
				VerifyPlaceSaveProofResult.Reason.PAYLOAD_TOO_LARGE);
		assertReason(service.verify(command("x".repeat(135_168))),
				VerifyPlaceSaveProofResult.Reason.INVALID_FORMAT);
	}

	@Test
	void authenticatedPayloadVersionPurposeCanonicalAndTimeFailuresStayDistinct()
			throws GeneralSecurityException {
		PlaceSaveProofService verifier = service(keyring("k1", KEY_ONE), NOW, 0);

		assertReason(verifier.verify(command(encrypt(claims(2, PlaceSaveProofContract.PURPOSE, NOW)))),
				VerifyPlaceSaveProofResult.Reason.UNSUPPORTED_VERSION);
		assertReason(verifier.verify(command(encrypt(claims(1, "WRONG", NOW)))),
				VerifyPlaceSaveProofResult.Reason.PURPOSE_MISMATCH);
		assertReason(verifier.verify(command(encrypt(claims(1, PlaceSaveProofContract.PURPOSE,
				NOW + 31)))), VerifyPlaceSaveProofResult.Reason.NOT_YET_VALID);
		assertReason(service(keyring("k1", KEY_ONE), NOW + 900, 0)
				.verify(command(encrypt(claims(1, PlaceSaveProofContract.PURPOSE, NOW)))),
				VerifyPlaceSaveProofResult.Reason.EXPIRED);

		byte[] canonical = CanonicalPlaceSaveProofJson.serialize(
				claims(1, PlaceSaveProofContract.PURPOSE, NOW));
		byte[] nonCanonical = new byte[canonical.length + 1];
		nonCanonical[0] = '{';
		nonCanonical[1] = ' ';
		System.arraycopy(canonical, 1, nonCanonical, 2, canonical.length - 1);
		assertReason(verifier.verify(command(encrypt(nonCanonical))),
				VerifyPlaceSaveProofResult.Reason.PAYLOAD_INVALID);
	}

	@Test
	void duplicateUnknownAndMissingPayloadKeysAreRejectedAfterAuthentication()
			throws GeneralSecurityException {
		PlaceSaveProofService verifier = service(keyring("k1", KEY_ONE), NOW, 0);
		String canonical = new String(CanonicalPlaceSaveProofJson.serialize(
				claims(1, PlaceSaveProofContract.PURPOSE, NOW)), StandardCharsets.UTF_8);
		String duplicate = canonical.replace(
				"{\"v\":1,", "{\"v\":1,\"v\":1,");
		String unknown = canonical.replace(
				"{\"v\":1,", "{\"unknown\":0,\"v\":1,");
		String missing = canonical.replace("\"snapshotRevision\":1,", "");

		for (String payload : List.of(duplicate, unknown, missing)) {
			assertReason(verifier.verify(command(encrypt(
					payload.getBytes(StandardCharsets.UTF_8)))),
					VerifyPlaceSaveProofResult.Reason.PAYLOAD_INVALID);
		}
	}

	@Test
	void issuerPropagatesProgrammerInvariantFailuresInsteadOfDegradingThem() {
		PlaceSaveProofService service = service(keyring("k1", KEY_ONE), NOW, 0);
		PlaceSaveProofClaims.Input invalidRequest = new PlaceSaveProofClaims.Input(
				"invalid request", source(), input().candidates());
		PlaceSaveProofClaims.Candidate invalidUnicode = candidate(
				"pc-1", "kc-1-1", 1, "bad" + String.valueOf((char) 0xd800),
				new BigDecimal("127"));

		assertThatThrownBy(() -> service.issue(invalidRequest))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("place save proof payload is invalid");
		assertThatThrownBy(() -> service.issue(new PlaceSaveProofClaims.Input(
				"request-1", source(), List.of(invalidUnicode))))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("place save proof payload is invalid");
	}

	@Test
	void upstreamValidMixedCasePreviewIsSealedAndReturnedByteForByte() {
		String previewUrl = "HTTPS://EDGE.FBCDN.NET/path/image.jpg?signature=A%2Fb";
		PlaceSaveProofClaims.Source source = source(previewUrl);
		PlaceSaveProofClaims.Input input = new PlaceSaveProofClaims.Input(
				"request-1", source, PlaceSaveProofServiceTest.input().candidates());
		PlaceSaveProofService service = service(keyring("k1", KEY_ONE), NOW, 0);

		String proof = issued(service.issue(input));
		VerifiedPlaceSaveHandoff verified = (VerifiedPlaceSaveHandoff) service.verify(command(proof));

		assertThat(verified.source().previewObservation().url()).isEqualTo(previewUrl);
	}

	@Test
	void keyRotationVerifiesPreviousKeyUntilItIsRetired() {
		String oldProof = issued(service(keyring("old", KEY_ONE), NOW, 0).issue(input()));
		PlaceSaveProofKeyring rotating = PlaceSaveProofKeyring.parse(
				entry("old", KEY_ONE) + "," + entry("new", KEY_TWO), "new");

		assertThat(service(rotating, NOW, 0).verify(command(oldProof)))
				.isInstanceOf(VerifiedPlaceSaveHandoff.class);
		assertReason(service(keyring("new", KEY_TWO), NOW, 0).verify(command(oldProof)),
				VerifyPlaceSaveProofResult.Reason.UNKNOWN_KEY);
	}

	@Test
	void invalidSelectionsAreRejectedAndSameProofMayBeVerifiedAgain() {
		PlaceSaveProofService service = service(keyring("k1", KEY_ONE), NOW, 0);
		String proof = issued(service.issue(input()));
		List<String> selectionWithNull = new ArrayList<>();
		selectionWithNull.add("kc-1-1");
		selectionWithNull.add(null);

		assertReason(service.verify(new VerifyPlaceSaveProofCommand(proof, List.of())),
				VerifyPlaceSaveProofResult.Reason.INVALID_SELECTION);
		assertReason(service.verify(new VerifyPlaceSaveProofCommand(proof, null)),
				VerifyPlaceSaveProofResult.Reason.INVALID_SELECTION);
		assertReason(service.verify(new VerifyPlaceSaveProofCommand(proof, selectionWithNull)),
				VerifyPlaceSaveProofResult.Reason.INVALID_SELECTION);
		assertReason(service.verify(new VerifyPlaceSaveProofCommand(
				proof, List.of("kc-1-1", "kc-1-1"))),
				VerifyPlaceSaveProofResult.Reason.INVALID_SELECTION);
		assertReason(service.verify(new VerifyPlaceSaveProofCommand(
				proof, List.of("kc-1-1", "kc-1-2"))),
				VerifyPlaceSaveProofResult.Reason.INVALID_SELECTION);
		assertReason(service.verify(new VerifyPlaceSaveProofCommand(proof, List.of("kc-9-1"))),
				VerifyPlaceSaveProofResult.Reason.INVALID_SELECTION);
		assertThat(service.verify(command(proof))).isInstanceOf(VerifiedPlaceSaveHandoff.class);
		assertThat(service.verify(command(proof))).isInstanceOf(VerifiedPlaceSaveHandoff.class);
	}

	@Test
	void capabilityAndPayloadBoundsFailClosedWithoutLeakingValues() {
		PlaceSaveProofService disabled = service(PlaceSaveProofKeyring.parse("", ""), NOW, 0);
		assertReason(disabled.verify(command("x".repeat(135_169))),
				VerifyPlaceSaveProofResult.Reason.CAPABILITY_UNAVAILABLE);
		assertThat(disabled.issue(input())).isEqualTo(new PlaceSaveProofIssueResult.Unavailable(
				PlaceSaveProofIssueResult.Reason.CAPABILITY_UNAVAILABLE));

		PlaceSaveProofClaims.Candidate huge = candidate(
				"pc-1", "kc-1-1", 1, "x".repeat(98_304), new BigDecimal("127"));
		PlaceSaveProofClaims.Input oversized = new PlaceSaveProofClaims.Input(
				"request-1", source(), List.of(huge));
		assertThat(service(keyring("k1", KEY_ONE), NOW, 0).issue(oversized))
				.isEqualTo(new PlaceSaveProofIssueResult.Unavailable(
						PlaceSaveProofIssueResult.Reason.PAYLOAD_TOO_LARGE));

		String proof = issued(service(keyring("k1", KEY_ONE), NOW, 0).issue(input()));
		VerifyPlaceSaveProofCommand command = new VerifyPlaceSaveProofCommand(
				proof, List.of("kc-1-1"));
		assertThat(command.toString()).doesNotContain(proof, "kc-1-1");
		assertThat(disabled.toString()).doesNotContain(proof, "k1");
	}

	@Test
	void pathologicalCoordinateScaleDegradesToBoundedPayloadUnavailable() {
		PlaceSaveProofClaims.Candidate pathological = candidate(
				"pc-1", "kc-1-1", 1, "Place", new BigDecimal("1E-2147483647"));
		PlaceSaveProofClaims.Input input = new PlaceSaveProofClaims.Input(
				"request-1", source(), List.of(pathological));

		assertThat(service(keyring("k1", KEY_ONE), NOW, 0).issue(input))
				.isEqualTo(new PlaceSaveProofIssueResult.Unavailable(
						PlaceSaveProofIssueResult.Reason.PAYLOAD_TOO_LARGE));
	}

	@Test
	void exactPlaintextAndWireBoundsAreAcceptedAndTheNextByteIsRejected()
			throws Exception {
		PlaceSaveProofClaims base = withCandidates(
				claims(1, PlaceSaveProofContract.PURPOSE, NOW),
				List.of(candidate("pc-1", "kc-1-1", 1, "x", new BigDecimal("127"))));
		int baseBytes = CanonicalPlaceSaveProofJson.serialize(base).length;
		int exactNameLength = 1 + PlaceSaveProofContract.MAX_PLAINTEXT_BYTES - baseBytes;
		PlaceSaveProofClaims exact = withCandidates(base, List.of(candidate(
				"pc-1", "kc-1-1", 1, "x".repeat(exactNameLength), new BigDecimal("127"))));
		byte[] exactBytes = CanonicalPlaceSaveProofJson.serialize(exact);
		assertThat(exactBytes).hasSize(98_304);

		String token = new PlaceSaveProofWireCodec(new CountingSecureRandom(0)).encrypt(
				"k1", new SecretKeySpec(KEY_ONE, "AES"), exactBytes, new byte[12]);
		PlaceSaveProofWireCodec.ParsedWire parsed = PlaceSaveProofWireCodec.parse(token);
		assertThat(parsed.ciphertextAndTag()).hasSize(98_320);
		assertThat(token.getBytes(StandardCharsets.US_ASCII)).hasSizeLessThanOrEqualTo(135_168);

		PlaceSaveProofClaims tooLarge = withCandidates(base, List.of(candidate(
				"pc-1", "kc-1-1", 1, "x".repeat(exactNameLength + 1),
				new BigDecimal("127"))));
		assertThat(service(keyring("k1", KEY_ONE), NOW, 0).issue(
				new PlaceSaveProofClaims.Input("request-1", source(), tooLarge.candidates())))
				.isEqualTo(new PlaceSaveProofIssueResult.Unavailable(
						PlaceSaveProofIssueResult.Reason.PAYLOAD_TOO_LARGE));
	}

	private static VerifyPlaceSaveProofCommand command(String proof) {
		return new VerifyPlaceSaveProofCommand(proof, List.of("kc-1-1"));
	}

	private static PlaceSaveProofClaims.Input input() {
		return new PlaceSaveProofClaims.Input("request-1", source(), List.of(
				candidate("pc-1", "kc-1-1", 1, "First", new BigDecimal("127.000")),
				candidate("pc-1", "kc-1-2", 2, "Second", new BigDecimal("127.1")),
				candidate("pc-2", "kc-2-1", 1, "Third", new BigDecimal("128"))));
	}

	private static PlaceSaveProofClaims claims(int version, String purpose, long issuedAt) {
		return new PlaceSaveProofClaims(
				version, purpose, PlaceSaveProofContract.RESOLUTION_SCHEMA_VERSION, "request-1",
				issuedAt, issuedAt + 900, issuedAt, 1, source(), input().candidates());
	}

	private static PlaceSaveProofClaims withCandidates(
			PlaceSaveProofClaims claims,
			List<PlaceSaveProofClaims.Candidate> candidates) {
		return new PlaceSaveProofClaims(
				claims.v(), claims.purpose(), claims.resolutionSchemaVersion(), claims.requestId(),
				claims.issuedAt(), claims.expiresAt(), claims.providerSnapshotObservedAt(),
				claims.snapshotRevision(), claims.source(), candidates);
	}

	private static PlaceSaveProofClaims.Source source() {
		return source("https://scontent.cdninstagram.com/image.jpg?x=1");
	}

	private static PlaceSaveProofClaims.Source source(String previewUrl) {
		return new PlaceSaveProofClaims.Source(
				"https://www.instagram.com/p/ABCDE/", "INSTAGRAM", "POST",
				new PlaceSaveProofClaims.PreviewObservation(
						previewUrl, NOW - 1,
						"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1"));
	}

	private static PlaceSaveProofClaims.Candidate candidate(
			String contextId,
			String candidateId,
			int rank,
			String placeName,
			BigDecimal longitude) {
		String providerPlaceId = switch (candidateId) {
			case "kc-1-1" -> "101";
			case "kc-1-2" -> "102";
			case "kc-2-1" -> "201";
			default -> "999";
		};
		return new PlaceSaveProofClaims.Candidate(
				contextId, "caption " + contextId, candidateId, "KAKAO", providerPlaceId,
				placeName, null, "CE7", null, null, "서울시", null, longitude,
				new BigDecimal("37.500"), "https://place.map.kakao.com/" + providerPlaceId,
				rank, "VERIFIED");
	}

	private static PlaceSaveProofService service(
			PlaceSaveProofKeyring keyring,
			long epochSecond,
			int randomOffset) {
		return new PlaceSaveProofService(
				keyring,
				Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC),
				new CountingSecureRandom(randomOffset));
	}

	private static PlaceSaveProofKeyring keyring(String kid, byte[] key) {
		return PlaceSaveProofKeyring.parse(entry(kid, key), kid);
	}

	private static String entry(String kid, byte[] key) {
		return kid + "=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key);
	}

	private static byte[] bytes(int offset) {
		byte[] value = new byte[32];
		for (int index = 0; index < value.length; index++) {
			value[index] = (byte) (offset + index);
		}
		return value;
	}

	private static String issued(PlaceSaveProofIssueResult result) {
		return ((PlaceSaveProofIssueResult.Issued) result).saveProof();
	}

	private static void assertReason(
			VerifyPlaceSaveProofResult result,
			VerifyPlaceSaveProofResult.Reason reason) {
		assertThat(result).isEqualTo(new VerifyPlaceSaveProofResult.Rejected(reason));
	}

	private static String encrypt(PlaceSaveProofClaims claims) throws GeneralSecurityException {
		return encrypt(CanonicalPlaceSaveProofJson.serialize(claims));
	}

	private static String encrypt(byte[] plaintext) throws GeneralSecurityException {
		return new PlaceSaveProofWireCodec(new CountingSecureRandom(0)).encrypt(
				"k1", new SecretKeySpec(KEY_ONE, "AES"), plaintext, new byte[12]);
	}

	private static String tamperDecodedSegment(String proof, int segmentIndex, int byteIndex) {
		String[] segments = proof.split("\\.", -1);
		byte[] decoded = Base64.getUrlDecoder().decode(segments[segmentIndex]);
		int resolvedIndex = byteIndex < 0 ? decoded.length + byteIndex : byteIndex;
		decoded[resolvedIndex] ^= 0x01;
		segments[segmentIndex] = Base64.getUrlEncoder().withoutPadding().encodeToString(decoded);
		return String.join(".", segments);
	}

	private static String sha256Hex(byte[] value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new AssertionError(exception);
		}
	}

	private static final class CountingSecureRandom extends SecureRandom {

		private static final long serialVersionUID = 1L;

		private int offset;

		private CountingSecureRandom(int offset) {
			this.offset = offset;
		}

		@Override
		public void nextBytes(byte[] bytes) {
			for (int index = 0; index < bytes.length; index++) {
				bytes[index] = (byte) (this.offset + index);
			}
			this.offset++;
		}
	}
}
