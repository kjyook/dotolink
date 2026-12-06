package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import org.junit.jupiter.api.Test;

class SourceContextCanonicalizerTest {

	private static final String CAPTION = """
			성수 신상 소품숍 모음
			오브젝트 성수
			오브젝트 성수는 신상 라인을 최초 공개하고 포토존을 소개해요. 한정 굿즈는 조기 품절될 수 있다고 안내해요.
			⏰ 매일 12:00 - 20:00""";

	private final SourceContextCanonicalizer canonicalizer = new SourceContextCanonicalizer();

	@Test
	void preservesCaptionFreeLegacySerializationAndDigestLiteralVectors() {
		SourceContextDigests digests = legacyDigests(snapshot());

		assertThat(digests.sourceContentHex())
			.isEqualTo("34a5ca3a03e80cce5bfb07b56c266d5829a3d74cd011f765572e29252a66d9c1");
		assertThat(digests.extractionContractHex())
			.isEqualTo("60b0f7575974e6d6e8b50bb687a15912b8ada929ee5629622f3693d96d66399e");
		assertThat(digests.canonicalOutputJson().getBytes(StandardCharsets.UTF_8))
			.hasSize(2_862);
		assertThat(digests.extractionOutputHex())
			.isEqualTo("9c231715f512ef70075be597930d77e04d20797b29807310db91a5254eb07b38");
		assertThat(digests.canonicalOutputJson())
			.startsWith("{\"schemaVersion\":\"source-context-snapshot.v1\",\"extraction\":")
			.doesNotContain("오브젝트 성수는 신상 라인을");
	}

	@Test
	void usesNullOrPresentMarkerAndUnsignedBigEndianLengthForEverySlot() {
		byte[] framed = SourceContextCanonicalizer.framedBytes(
				Arrays.asList("ctx", null, "가"));

		assertThat(HexFormat.of().formatHex(framed))
			.isEqualTo("0100000003637478000100000003eab080");
	}

	@Test
	void debugStringsRedactDigestsPromptHashesAndDerivedValues() {
		SourceContextSnapshot snapshot = snapshot();
		SourceContextDigests digests = legacyDigests(snapshot);

		assertThat(snapshot.toString())
			.doesNotContain("성수", "111111", "222222");
		assertThat(digests.toString())
			.doesNotContain(
					digests.sourceContentHex(),
					digests.extractionContractHex(),
					digests.extractionOutputHex());
	}

	@Test
	void currentCaptionValidationRejectsLegacyHostileOwnershipWithoutChangingSerialization() {
		SourceContextSnapshot legacy = snapshot();
		String canonical = this.canonicalizer.canonicalJson(legacy);
		assertThatThrownBy(() -> this.canonicalizer.digests(CAPTION, legacy))
				.isInstanceOf(SourceContextSnapshotValidatorV2.InvalidSnapshotException.class);
		assertThat(this.canonicalizer.canonicalJson(legacy)).isEqualTo(canonical);
		var oldPlace = legacy.placeContexts().getFirst();
		var oldIdentity = oldPlace.identityContext();
		var identity = new SourceContextSnapshot.IdentityContext(oldIdentity.placeName(),
				oldIdentity.branchHint(), SourceContextField.absent(),
				oldIdentity.addressHint(), oldIdentity.contextHint());
		var valid = new SourceContextSnapshot(legacy.schemaVersion(), legacy.extraction(),
				legacy.contextExtraction(), legacy.collectionContext(), legacy.sourcePresentation(),
				legacy.sharedPlaceClaims(), List.of(new SourceContextSnapshot.Place(
						"pc-1", 1, identity, oldPlace.placeContext())));
		assertThat(this.canonicalizer.digests(CAPTION, valid).canonicalOutputJson())
				.isEqualTo(this.canonicalizer.canonicalJson(valid));
	}

	private SourceContextDigests legacyDigests(SourceContextSnapshot snapshot) {
		// Caption-free references retain these exact pre-W3 bytes and framing.
		String canonical = this.canonicalizer.canonicalJson(snapshot);
		var extraction = snapshot.extraction();
		return new SourceContextDigests(hash(List.of("pinpop.source-caption.v1", CAPTION)),
				hash(List.of("pinpop.source-context.extraction-contract.v1", extraction.modelId(),
						extraction.profileVersion(), extraction.policyVersion(), extraction.promptSha256(),
						extraction.schemaSha256(), extraction.mapperContractVersion())),
				hash(List.of("pinpop.source-context.output.v1", canonical)), canonical);
	}

	private static byte[] hash(List<String> slots) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(SourceContextCanonicalizer.framedBytes(slots));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new AssertionError(exception);
		}
	}

	private static SourceContextSnapshot snapshot() {
		SourceContextSnapshot.Extraction extraction = new SourceContextSnapshot.Extraction(
				"gemini-3.5-flash-lite",
				"gemini-place-collection-context-v2",
				"caption-source-presentation-and-place-context-v2",
				"1".repeat(64),
				"2".repeat(64),
				"place-context-mapper-v2");
		ContextExtractionCounts counts = new ContextExtractionCounts(1, 1, 0, 0);
		SourceContextSnapshot.ContextExtraction contextExtraction =
				new SourceContextSnapshot.ContextExtraction(
						ContextExtractionStatus.SUCCEEDED, null, false, List.of(), counts);
		SourceContextSnapshot.Collection collection = new SourceContextSnapshot.Collection(
				field("성수", 0, 2),
				new SourceContextSnapshot.IntegerField(null, null, List.of()),
				new SourceContextSnapshot.BooleanField(null, null, List.of()));
		SourceContextSnapshot.SourcePresentation presentation =
				new SourceContextSnapshot.SourcePresentation(
						SourceContextSnapshot.SourcePresentationStatus.AVAILABLE,
						new SourceContextSnapshot.Title(
								"성수 신상 소품숍 모음", List.of(ref(0, 12))),
						List.of(
								new SourceContextSnapshot.Tag(
										SourceContextSnapshot.TagType.REGION, "성수", ref(0, 2)),
								new SourceContextSnapshot.Tag(
										SourceContextSnapshot.TagType.CATEGORY, "소품숍", ref(6, 9))));
		SourceContextSnapshot.IdentityContext identity = new SourceContextSnapshot.IdentityContext(
				field("오브젝트 성수", 13, 20),
				SourceContextField.absent(),
				field("성수", 18, 20),
				SourceContextField.absent(),
				SourceContextField.absent());
		SourceContextSnapshot.PlaceContextDetails placeContext =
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
								"한정 굿즈",
								ref(56, 61))),
						List.of(new SourceContextSnapshot.BusinessHour(
								"매일 12:00 - 20:00", ref(84, 100))));
		return new SourceContextSnapshot(
				SourceContextSnapshot.SCHEMA_VERSION,
				extraction,
				contextExtraction,
				collection,
				presentation,
				List.of(),
				List.of(new SourceContextSnapshot.Place(
						"pc-1", 1, identity, placeContext)));
	}

	private static SourceContextField field(String value, int start, int end) {
		return new SourceContextField(value, ref(start, end), List.of());
	}

	private static CaptionEvidenceRef ref(int start, int end) {
		return new CaptionEvidenceRef(EvidenceChannel.CAPTION, start, end);
	}
}
