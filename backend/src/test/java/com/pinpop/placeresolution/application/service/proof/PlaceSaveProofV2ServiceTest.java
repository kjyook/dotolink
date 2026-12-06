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
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.port.in.IssueAsyncPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofCommand;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofResult;
import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolution;
import com.pinpop.placeresolution.infrastructure.context.SourceContextCanonicalizer;
import org.junit.jupiter.api.Test;

class PlaceSaveProofV2ServiceTest {

	private static final long NOW = 1_700_000_000L;

	private static final String CAPTION = """
			성수 신상 소품숍 모음
			오브젝트 성수
			오브젝트 성수는 신상 라인을 최초 공개하고 포토존을 소개해요. 한정 굿즈는 조기 품절될 수 있다고 안내해요.
			⏰ 매일 12:00 - 20:00""";

	private static final UUID SNAPSHOT_ID =
			UUID.fromString("00000000-0000-4000-8000-000000000172");

	@Test
	void literalPlaintextMatchesApprovedLengthOrderAndDigestBindings() {
		PlaceSaveProofClaimsV2 claims = CanonicalPlaceSaveProofJsonV2.fromInput(
				input(), NOW, NOW + 900);
		PlaceSaveProofV2Contract.validate(claims);

		String plaintext = new String(
				CanonicalPlaceSaveProofJsonV2.serialize(claims), StandardCharsets.UTF_8);

		assertThat(plaintext.getBytes(StandardCharsets.UTF_8)).hasSize(3_921);
		assertThat(sha256Hex(plaintext)).isEqualTo(
				"2811decaddb377b47d72605985923347bee1a8ee57b5455c128b3a8edde539c7");
		assertThat(plaintext).startsWith(
				"{\"v\":2,\"purpose\":\"SAVED_PLACE_CARD_BATCH_V1\","
						+ "\"resolutionSchemaVersion\":\"instagram-place-candidate-resolution.v3\"")
				.contains("\"sourceContentSha256\":\"34a5ca3a03e80cce5bfb07b56c266d"
						+ "5829a3d74cd011f765572e29252a66d9c1\"")
				.contains("\"extractionOutputSha256\":\"9c231715f512ef70075be597930d77e"
						+ "04d20797b29807310db91a5254eb07b38\"")
				.contains("\"businessHours\":[{\"text\":\"매일 12:00 - 20:00\"")
				.doesNotContain("오브젝트 성수는 신상 라인을 최초 공개");

		PlaceSaveProofClaimsV2 parsed = parse(plaintext);
		assertThat(parsed.extractionContractSha256()).containsExactly(
				HexFormat.of().parseHex(
						"60b0f7575974e6d6e8b50bb687a15912b8ada929ee5629622f3693d96d66399e"));
		assertThat(parsed.contextIdentities())
				.extracting(PlaceSaveProofClaimsV2.ContextIdentity::captionPlaceName)
				.containsExactly("오브젝트 성수");
	}

	@Test
	void parserRejectsUnknownMissingAndOversizePlaintext() {
		String plaintext = new String(CanonicalPlaceSaveProofJsonV2.serialize(
				CanonicalPlaceSaveProofJsonV2.fromInput(input(), NOW, NOW + 900)),
				StandardCharsets.UTF_8);

		assertThatThrownBy(() -> CanonicalPlaceSaveProofJsonV2.parse(
				plaintext.replaceFirst("\\{", "{\\\"unknown\\\":0,")
						.getBytes(StandardCharsets.UTF_8)))
				.isInstanceOf(CanonicalPlaceSaveProofJsonV2.InvalidPayloadException.class);
		assertThatThrownBy(() -> CanonicalPlaceSaveProofJsonV2.parse(
				plaintext.replaceFirst("\\\"v\\\":2,", "")
						.getBytes(StandardCharsets.UTF_8)))
				.isInstanceOf(CanonicalPlaceSaveProofJsonV2.InvalidPayloadException.class);
		assertThatThrownBy(() -> CanonicalPlaceSaveProofJsonV2.parse(
				plaintext.replace(
						"\"sourcePresentation\":{\"status\"",
						"\"sourcePresentation\":{\"unknown\":0,\"status\"")
						.getBytes(StandardCharsets.UTF_8)))
				.isInstanceOf(CanonicalPlaceSaveProofJsonV2.InvalidPayloadException.class);
		assertThatThrownBy(() -> CanonicalPlaceSaveProofJsonV2.parse(
				plaintext.replace(
						"\"contextExtraction\":{\"status\":\"SUCCEEDED\",",
						"\"contextExtraction\":{")
						.getBytes(StandardCharsets.UTF_8)))
				.isInstanceOf(CanonicalPlaceSaveProofJsonV2.InvalidPayloadException.class);
		assertThatThrownBy(() -> CanonicalPlaceSaveProofJsonV2.parse(
				plaintext.replace(
						"\"placeContext\":{\"status\"",
						"\"placeContext\":{\"unknown\":0,\"status\"")
						.getBytes(StandardCharsets.UTF_8)))
				.isInstanceOf(CanonicalPlaceSaveProofJsonV2.InvalidPayloadException.class);
		assertThatThrownBy(() -> CanonicalPlaceSaveProofJsonV2.parse(new byte[98_305]))
				.isInstanceOf(CanonicalPlaceSaveProofJsonV2.InvalidPayloadException.class);
	}

	@Test
	void dualVerifierAcceptsV1AndBindsV2ToTheCommittedSnapshot() {
		PlaceSaveProofKeyring keyring = keyring();
		PlaceSaveProofService v1 = new PlaceSaveProofService(
				keyring, clock(), new FixedSecureRandom());
		PlaceSaveProofV2Service versioned = service(v1, keyring, true);

		String proof = ((PlaceSaveProofIssueResult.Issued) versioned.issueV2(input())).saveProof();
		VerifyPlaceSaveProofResult result = versioned.verify(new VerifyPlaceSaveProofCommand(
				proof, List.of("pc-1:kakao:987654321")));

		assertThat(result).isInstanceOf(VerifiedPlaceSaveHandoff.class);
		VerifiedPlaceSaveHandoff handoff = (VerifiedPlaceSaveHandoff) result;
		assertThat(handoff.sourceContextReference().snapshotId()).isEqualTo(SNAPSHOT_ID);
		assertThat(handoff.selectedCandidates().getFirst().captionPlaceName())
				.isEqualTo("오브젝트 성수");
		assertThat(handoff.selectedCandidates().getFirst().placeContextId()).isEqualTo("pc-1");
		assertThat(handoff.selectedCandidates().getFirst().categoryGroupCode()).isNull();
		assertThat(handoff.selectedCandidates().getFirst().categoryGroupName()).isNull();

		String v1Proof = ((PlaceSaveProofIssueResult.Issued) v1.issue(v1Input())).saveProof();
		assertThat(versioned.verify(new VerifyPlaceSaveProofCommand(
				v1Proof, List.of("kc-1-1"))))
				.isInstanceOf(VerifiedPlaceSaveHandoff.class);
		assertThat(((VerifiedPlaceSaveHandoff) versioned.verify(
				new VerifyPlaceSaveProofCommand(v1Proof, List.of("kc-1-1"))))
				.sourceContextReference()).isNull();
	}

	@Test
	void sourcePreviewObservationRoundTripsThroughV2IssueAndVerify() {
		PlaceSaveProofKeyring keyring = keyring();
		PlaceSaveProofService v1 = new PlaceSaveProofService(
				keyring, clock(), new FixedSecureRandom());
		PlaceSaveProofV2Service versioned = service(v1, keyring, true);

		String proof = ((PlaceSaveProofIssueResult.Issued)
				versioned.issueV2(inputWithPreview())).saveProof();
		VerifiedPlaceSaveHandoff handoff = (VerifiedPlaceSaveHandoff) versioned.verify(
				new VerifyPlaceSaveProofCommand(
						proof, List.of("pc-1:kakao:987654321")));

		assertThat(handoff.source().previewObservation().url())
				.isEqualTo("https://cdninstagram.com/current-public.jpg?token=opaque");
		assertThat(handoff.source().previewObservation().observedAt())
				.isEqualTo(NOW - 1);
		assertThat(handoff.source().previewObservation().retentionClass())
				.isEqualTo("PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
	}

	@Test
	void optionalProviderFieldsRejectWhitespaceButGoldenEmptyValuesBecomeSaveableNulls() {
		PlaceSaveProofClaimsV2.Input valid = input();
		PlaceSaveProofClaimsV2.Candidate candidate = valid.candidates().getFirst();
		PlaceSaveProofClaimsV2.Candidate whitespace = new PlaceSaveProofClaimsV2.Candidate(
				candidate.placeContextId(), candidate.candidateId(), candidate.provider(),
				candidate.providerPlaceId(), candidate.placeName(), candidate.categoryName(),
				" ", candidate.categoryGroupName(), candidate.phone(), candidate.addressName(),
				candidate.roadAddressName(), candidate.longitude(), candidate.latitude(),
				candidate.placeUrl(), candidate.providerRank(), candidate.regionMatch());
		PlaceSaveProofClaimsV2.Input invalid = new PlaceSaveProofClaimsV2.Input(
				valid.requestId(), valid.source(), valid.digests(), List.of(whitespace));

		assertThatThrownBy(() -> PlaceSaveProofV2Contract.validate(
				CanonicalPlaceSaveProofJsonV2.fromInput(invalid, NOW, NOW + 900)))
				.isInstanceOf(IllegalArgumentException.class);

		PlaceSaveProofClaimsV2.Candidate noAddress = new PlaceSaveProofClaimsV2.Candidate(
				candidate.placeContextId(), candidate.candidateId(), candidate.provider(),
				candidate.providerPlaceId(), candidate.placeName(), candidate.categoryName(),
				candidate.categoryGroupCode(), candidate.categoryGroupName(), candidate.phone(),
				"", "", candidate.longitude(), candidate.latitude(), candidate.placeUrl(),
				candidate.providerRank(), candidate.regionMatch());
		PlaceSaveProofClaimsV2.Input addressInvalid = new PlaceSaveProofClaimsV2.Input(
				valid.requestId(), valid.source(), valid.digests(), List.of(noAddress));

		assertThatThrownBy(() -> PlaceSaveProofV2Contract.validate(
				CanonicalPlaceSaveProofJsonV2.fromInput(addressInvalid, NOW, NOW + 900)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void missingOrMismatchedSnapshotNeverBecomesATrustedHandoff() {
		PlaceSaveProofKeyring keyring = keyring();
		PlaceSaveProofService v1 = new PlaceSaveProofService(
				keyring, clock(), new FixedSecureRandom());
		PlaceSaveProofV2Service issuer = service(v1, keyring, true);
		String proof = ((PlaceSaveProofIssueResult.Issued) issuer.issueV2(input())).saveProof();

		VerifyPlaceSaveProofResult rejected = service(v1, keyring, false).verify(
				new VerifyPlaceSaveProofCommand(
						proof, List.of("pc-1:kakao:987654321")));

		assertThat(rejected).isEqualTo(new VerifyPlaceSaveProofResult.Rejected(
				VerifyPlaceSaveProofResult.Reason.PAYLOAD_INVALID));
	}

	@Test
	void authenticatedV2PurposeMismatchAndCiphertextTamperKeepOuterV1Semantics()
			throws GeneralSecurityException {
		PlaceSaveProofKeyring keyring = keyring();
		PlaceSaveProofService v1 = new PlaceSaveProofService(
				keyring, clock(), new FixedSecureRandom());
		PlaceSaveProofV2Service versioned = service(v1, keyring, true);
		PlaceSaveProofClaimsV2 valid = CanonicalPlaceSaveProofJsonV2.fromInput(
				input(), NOW, NOW + 900);
		PlaceSaveProofClaimsV2 wrongPurpose = new PlaceSaveProofClaimsV2(
				valid.v(), "WRONG_PURPOSE", valid.resolutionSchemaVersion(), valid.requestId(),
				valid.issuedAt(), valid.expiresAt(), valid.providerSnapshotObservedAt(),
				valid.snapshotRevision(), valid.source(), valid.sourceContentSha256(),
				valid.extractionContractSha256(), valid.extractionOutputSha256(),
				valid.canonicalOutputJson(), valid.contextIdentities(), valid.candidates());
		String authenticated = new PlaceSaveProofWireCodec(new FixedSecureRandom()).encrypt(
				keyring.activeKid(), keyring.activeKey(),
				CanonicalPlaceSaveProofJsonV2.serialize(wrongPurpose));

		assertThat(versioned.verify(new VerifyPlaceSaveProofCommand(
				authenticated, List.of("pc-1:kakao:987654321"))))
				.isEqualTo(new VerifyPlaceSaveProofResult.Rejected(
						VerifyPlaceSaveProofResult.Reason.PURPOSE_MISMATCH));

		String issued = ((PlaceSaveProofIssueResult.Issued) versioned.issueV2(input())).saveProof();
		char last = issued.charAt(issued.length() - 1);
		String tampered = issued.substring(0, issued.length() - 1)
				+ (last == 'A' ? 'B' : 'A');
		assertThat(versioned.verify(new VerifyPlaceSaveProofCommand(
				tampered, List.of("pc-1:kakao:987654321"))))
				.isEqualTo(new VerifyPlaceSaveProofResult.Rejected(
						VerifyPlaceSaveProofResult.Reason.AUTHENTICATION_FAILED));
	}

	@Test
	void asyncV3RoundTripsOwnerResultAndOriginalObservationWithoutRelaxingV2() {
		PlaceSaveProofKeyring keyring = keyring();
		PlaceSaveProofService v1 = new PlaceSaveProofService(
				keyring, clock(), new FixedSecureRandom());
		PlaceSaveProofV2Service versioned = service(v1, keyring, true);
		PlaceSaveProofClaimsV2.Input fixture = input();
		PlaceSaveProofClaimsV2.Candidate candidate = fixture.candidates().getFirst();
		UUID owner = UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
		UUID job = UUID.fromString("12890f2e-b844-4e9f-a4d2-2f9a1a79c03b");
		var selection = new PreparedAsyncPlaceCandidateResolution.Selection(
				new PreparedAsyncPlaceCandidateResolution.Source(
						"INSTAGRAM", fixture.source().normalizedUrl(), "POST", null,
						"공유한 장소", List.of("성수")),
				List.of(new PreparedAsyncPlaceCandidateResolution.Place(
						"pc-1", "오브젝트 성수", "CANDIDATES",
						List.of(new PreparedAsyncPlaceCandidateResolution.Candidate(
								candidate.candidateId(), candidate.provider(),
								candidate.providerPlaceId(), candidate.placeName(),
								candidate.categoryName(), candidate.categoryGroupCode(),
								candidate.categoryGroupName(), candidate.phone(),
								candidate.addressName(), candidate.roadAddressName(),
								candidate.longitude(), candidate.latitude(), candidate.placeUrl(),
								candidate.providerRank(), candidate.regionMatch())))));
		var reference = new PreparedAsyncPlaceCandidateResolution.SnapshotReference(
				SNAPSHOT_ID, fixture.digests().sourceContentSha256(),
				fixture.digests().extractionContractSha256(),
				fixture.digests().extractionOutputSha256(),
				fixture.digests().canonicalOutputJson(), Instant.ofEpochSecond(NOW - 1_200));
		var issued = (IssueAsyncPlaceSaveProofUseCase.Issued) versioned.issue(
				new IssueAsyncPlaceSaveProofUseCase.Command(owner, job, 7, new byte[32],
						Instant.ofEpochSecond(NOW + 86_400), selection, reference));

		VerifyPlaceSaveProofResult accepted = versioned.verify(new VerifyPlaceSaveProofCommand(
				issued.saveProof(), List.of(candidate.candidateId()), owner));
		VerifyPlaceSaveProofResult wrongOwner = versioned.verify(new VerifyPlaceSaveProofCommand(
				issued.saveProof(), List.of(candidate.candidateId()), UUID.randomUUID()));

		assertThat(accepted).isInstanceOf(VerifiedPlaceSaveHandoff.class);
		VerifiedPlaceSaveHandoff handoff = (VerifiedPlaceSaveHandoff) accepted;
		assertThat(handoff.proofVersion()).isEqualTo(3);
		assertThat(handoff.requestId()).isEqualTo(job.toString());
		assertThat(handoff.providerSnapshotObservedAt()).isEqualTo(NOW - 1_200);
		assertThat(wrongOwner).isEqualTo(new VerifyPlaceSaveProofResult.Rejected(
				VerifyPlaceSaveProofResult.Reason.PAYLOAD_INVALID));
	}

	private static PlaceSaveProofV2Service service(
			PlaceSaveProofService v1, PlaceSaveProofKeyring keyring, boolean resolved) {
		return new PlaceSaveProofV2Service(
				v1, keyring, clock(), new FixedSecureRandom(), (query, remaining) -> resolved
						? new SourceContextReferenceResolution.Resolved(
								SNAPSHOT_ID, Map.of("pc-1", "오브젝트 성수"))
						: new SourceContextReferenceResolution.Rejected(
								SourceContextReferenceResolution.Reason.NOT_FOUND));
	}

	private static PlaceSaveProofClaimsV2.Input input() {
		SourceContextDigests digests = legacyFixtureDigests();
		return new PlaceSaveProofClaimsV2.Input(
				"fixture-request",
				new PlaceSaveProofClaims.Source(
						"https://www.instagram.com/p/FIXTURE/", "INSTAGRAM", "POST", null),
				digests,
				List.of(new PlaceSaveProofClaimsV2.Candidate(
						"pc-1", "pc-1:kakao:987654321", "KAKAO", "987654321",
						"오브젝트 성수", "가정,생활 > 문구,팬시용품", "", "", null,
						"서울 성동구 성수동2가", "서울 성동구 연무장길 1",
						new BigDecimal("127.055000000000000"),
						new BigDecimal("37.544000000000000"),
						"https://place.map.kakao.com/987654321", 1, "VERIFIED")));
	}

	private static SourceContextDigests legacyFixtureDigests() {
		// Existing proof literals restore caption-free snapshot bytes, not a new current-caption extraction.
		var snapshot = snapshot();
		String canonical = new SourceContextCanonicalizer().canonicalJson(snapshot);
		var extraction = snapshot.extraction();
		return new SourceContextDigests(framedHash(List.of("pinpop.source-caption.v1", CAPTION)),
				framedHash(List.of("pinpop.source-context.extraction-contract.v1", extraction.modelId(),
						extraction.profileVersion(), extraction.policyVersion(), extraction.promptSha256(),
						extraction.schemaSha256(), extraction.mapperContractVersion())),
				framedHash(List.of("pinpop.source-context.output.v1", canonical)), canonical);
	}

	private static byte[] framedHash(List<String> slots) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(SourceContextCanonicalizer.framedBytes(slots));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new AssertionError(exception);
		}
	}

	private static PlaceSaveProofClaimsV2.Input inputWithPreview() {
		PlaceSaveProofClaimsV2.Input valid = input();
		return new PlaceSaveProofClaimsV2.Input(
				valid.requestId(),
				new PlaceSaveProofClaims.Source(
						valid.source().normalizedUrl(), valid.source().platform(),
						valid.source().resolvedContentType(),
						new PlaceSaveProofClaims.PreviewObservation(
								"https://cdninstagram.com/current-public.jpg?token=opaque",
								NOW - 1,
								"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1")),
				valid.digests(), valid.candidates());
	}

	private static PlaceSaveProofClaims.Input v1Input() {
		return new PlaceSaveProofClaims.Input(
				"fixture-request",
				new PlaceSaveProofClaims.Source(
						"https://www.instagram.com/p/FIXTURE/", "INSTAGRAM", "POST", null),
				List.of(new PlaceSaveProofClaims.Candidate(
						"pc-1", "오브젝트 성수", "kc-1-1", "KAKAO", "987654321",
						"오브젝트 성수", null, null, null, null, "서울 성동구", null,
						new BigDecimal("127.055"), new BigDecimal("37.544"),
						"https://place.map.kakao.com/987654321", 1, "VERIFIED")));
	}

	private static SourceContextSnapshot snapshot() {
		SourceContextSnapshot.Extraction extraction = new SourceContextSnapshot.Extraction(
				"gemini-3.5-flash-lite", "gemini-place-collection-context-v2",
				"caption-source-presentation-and-place-context-v2", "1".repeat(64),
				"2".repeat(64), "place-context-mapper-v2");
		SourceContextSnapshot.ContextExtraction contextExtraction =
				new SourceContextSnapshot.ContextExtraction(
						ContextExtractionStatus.SUCCEEDED, null, false, List.of(),
						new ContextExtractionCounts(1, 1, 0, 0));
		SourceContextSnapshot.Collection collection = new SourceContextSnapshot.Collection(
				field("성수", 0, 2), new SourceContextSnapshot.IntegerField(null, null, List.of()),
				new SourceContextSnapshot.BooleanField(null, null, List.of()));
		SourceContextSnapshot.SourcePresentation presentation =
				new SourceContextSnapshot.SourcePresentation(
						SourceContextSnapshot.SourcePresentationStatus.AVAILABLE,
						new SourceContextSnapshot.Title("성수 신상 소품숍 모음", List.of(ref(0, 12))),
						List.of(
								new SourceContextSnapshot.Tag(
										SourceContextSnapshot.TagType.REGION, "성수", ref(0, 2)),
								new SourceContextSnapshot.Tag(
										SourceContextSnapshot.TagType.CATEGORY, "소품숍", ref(6, 9))));
		SourceContextSnapshot.IdentityContext identity = new SourceContextSnapshot.IdentityContext(
				field("오브젝트 성수", 13, 20), SourceContextField.absent(),
				field("성수", 18, 20), SourceContextField.absent(), SourceContextField.absent());
		SourceContextSnapshot.PlaceContextDetails details =
				new SourceContextSnapshot.PlaceContextDetails(
						SourceContextSnapshot.PlaceContextStatus.AVAILABLE,
						new SourceContextSnapshot.Summary(
								"신상 라인 최초 공개와 포토존을 소개하며, 한정 굿즈는 조기 품절될 수 있다고 안내해요.",
								List.of(ref(21, 55), ref(56, 81))),
						List.of(
								new SourceContextSnapshot.Keyword("신상 라인", ref(30, 35)),
								new SourceContextSnapshot.Keyword("포토존", ref(45, 48)),
								new SourceContextSnapshot.Keyword("한정 굿즈", ref(56, 61)),
								new SourceContextSnapshot.Keyword("조기 품절", ref(63, 68))),
						List.of(new SourceContextSnapshot.MentionedItem(
								SourceContextSnapshot.MentionedItemType.PRODUCT,
								"한정 굿즈", ref(56, 61))),
						List.of(new SourceContextSnapshot.BusinessHour(
								"매일 12:00 - 20:00", ref(84, 100))));
		return new SourceContextSnapshot(
				SourceContextSnapshot.SCHEMA_VERSION, extraction, contextExtraction,
				collection, presentation, List.of(), List.of(new SourceContextSnapshot.Place(
						"pc-1", 1, identity, details)));
	}

	private static SourceContextField field(String value, int start, int end) {
		return new SourceContextField(value, ref(start, end), List.of());
	}

	private static CaptionEvidenceRef ref(int start, int end) {
		return new CaptionEvidenceRef(EvidenceChannel.CAPTION, start, end);
	}

	private static PlaceSaveProofClaimsV2 parse(String plaintext) {
		try {
			return CanonicalPlaceSaveProofJsonV2.parse(plaintext.getBytes(StandardCharsets.UTF_8));
		}
		catch (CanonicalPlaceSaveProofJsonV2.InvalidPayloadException exception) {
			throw new AssertionError(exception);
		}
	}

	private static Clock clock() {
		return Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC);
	}

	private static String sha256Hex(String value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new AssertionError(exception);
		}
	}

	private static PlaceSaveProofKeyring keyring() {
		byte[] key = new byte[32];
		for (int index = 0; index < key.length; index++) {
			key[index] = (byte) index;
		}
		return PlaceSaveProofKeyring.parse(
				"fixture=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key),
				"fixture");
	}

	private static final class FixedSecureRandom extends SecureRandom {

		private int value;

		@Override
		public void nextBytes(byte[] bytes) {
			for (int index = 0; index < bytes.length; index++) {
				bytes[index] = (byte) this.value++;
			}
		}
	}
}
