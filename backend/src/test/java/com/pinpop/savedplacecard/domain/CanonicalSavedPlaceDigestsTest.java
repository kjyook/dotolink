package com.pinpop.savedplacecard.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class CanonicalSavedPlaceDigestsTest {

	@Test
	void v2FingerprintMatchesTheApprovedSourceContextReferenceVector() {
		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				"https://www.instagram.com/p/FIXTURE/", "INSTAGRAM", "POST", null);
		SavedPlaceCardBatch.Selection selection = new SavedPlaceCardBatch.Selection(
				0, "KAKAO", "987654321", Instant.ofEpochSecond(1_700_000_000L),
				1_700_000_000L, 1, "오브젝트 성수", null, null, null, null,
				"서울 성동구", null, new BigDecimal("127.055000000000000"),
				new BigDecimal("37.544000000000000"),
				"https://place.map.kakao.com/987654321", "오브젝트 성수",
				HexFormat.of().parseHex("a".repeat(64)), "pc-1");
		SavedPlaceCardBatch.SourceContextReference reference =
				new SavedPlaceCardBatch.SourceContextReference(
						UUID.fromString("00000000-0000-4000-8000-000000000172"),
						HexFormat.of().parseHex(
								"34a5ca3a03e80cce5bfb07b56c266d5829a3d74cd011f765572e29252a66d9c1"),
						HexFormat.of().parseHex(
								"60b0f7575974e6d6e8b50bb687a15912b8ada929ee5629622f3693d96d66399e"),
						HexFormat.of().parseHex(
								"9c231715f512ef70075be597930d77e04d20797b29807310db91a5254eb07b38"));

		assertThat(HexFormat.of().formatHex(CanonicalSavedPlaceDigests.batchFingerprintV2(
				source, List.of(selection), reference)))
				.isEqualTo("bbaf3ebf403eb717a6dcd47a57402d6e8092b8dedfbae08244d262c58cfd1c1e");
	}

	@Test
	void eachV2ContentContractOutputAndContextSlotChangesTheFingerprint() {
		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				"https://www.instagram.com/p/FIXTURE/", "INSTAGRAM", "POST", null);
		SavedPlaceCardBatch.Selection selection = new SavedPlaceCardBatch.Selection(
				0, "KAKAO", "987654321", Instant.ofEpochSecond(1_700_000_000L),
				1_700_000_000L, 1, "오브젝트 성수", null, null, null, null,
				"서울 성동구", null, new BigDecimal("127.055000000000000"),
				new BigDecimal("37.544000000000000"),
				"https://place.map.kakao.com/987654321", "오브젝트 성수",
				new byte[32], "pc-1");
		SavedPlaceCardBatch.SourceContextReference reference = reference(
				new byte[32], filled(1), filled(2));
		byte[] baseline = CanonicalSavedPlaceDigests.batchFingerprintV2(
				source, List.of(selection), reference);

		assertThat(CanonicalSavedPlaceDigests.batchFingerprintV2(
				source, List.of(selection), reference(filled(3), filled(1), filled(2))))
				.isNotEqualTo(baseline);
		assertThat(CanonicalSavedPlaceDigests.batchFingerprintV2(
				source, List.of(selection), reference(new byte[32], filled(4), filled(2))))
				.isNotEqualTo(baseline);
		assertThat(CanonicalSavedPlaceDigests.batchFingerprintV2(
				source, List.of(selection), reference(new byte[32], filled(1), filled(5))))
				.isNotEqualTo(baseline);
		SavedPlaceCardBatch.Selection changedContext = new SavedPlaceCardBatch.Selection(
				selection.ordinal(), selection.provider(), selection.providerPlaceId(),
				selection.providerObservedAt(), selection.providerObservedAtEpochSecond(),
				selection.handoffSnapshotRevision(), selection.placeName(), selection.categoryName(),
				selection.categoryGroupCode(), selection.categoryGroupName(), selection.phone(),
				selection.addressName(), selection.roadAddressName(), selection.longitude(),
				selection.latitude(), selection.placeUrl(), selection.captionPlaceName(),
				selection.observationDigest(), "pc-2");
		assertThat(CanonicalSavedPlaceDigests.batchFingerprintV2(
				source, List.of(changedContext), reference)).isNotEqualTo(baseline);
	}

	private static SavedPlaceCardBatch.SourceContextReference reference(
			byte[] content, byte[] contract, byte[] output) {
		return new SavedPlaceCardBatch.SourceContextReference(
				UUID.fromString("00000000-0000-4000-8000-000000000172"),
				content, contract, output);
	}

	private static byte[] filled(int value) {
		byte[] result = new byte[32];
		java.util.Arrays.fill(result, (byte) value);
		return result;
	}

	private static final String OBSERVATION_FRAMED_HEX = "010000002f70696e706f702e73617665642d706c6163652d636172642e70726f76696465722d6f62736572766174696f6e2e763101000000054b414b414f0100000009393837363534333231010000000a31373030303030303030010000000131010000000ded9580ed8c9d20ecb9b4ed8e980100000006ecb9b4ed8e9801000000034345370000010000000a4e657720596f726b2031010000000b31205465737420526f616401000000132d37332e393835373030303030303030303030010000001234302e373438343030303030303030303030010000002568747470733a2f2f706c6163652e6d61702e6b616b616f2e636f6d2f393837363534333231";

	private static final String OBSERVATION_SHA256 =
			"eca4299da3644e0e14d711f1fb490100bca96c69aaebe1ad945837a9f92c2f82";

	private static final String IDEMPOTENCY_FRAMED_HEX = "010000002a70696e706f702e73617665642d706c6163652d636172642e6964656d706f74656e63792d6b65792e7631010000002430313839306632652d623834342d346539662d613464322d326639613161373963303362";

	private static final String IDEMPOTENCY_SHA256 =
			"3344339b1b28b909a9a3f43570323f36d6db8bfa2fc05affeebbe4b361a25e9d";

	private static final String NULL_PREVIEW_FRAMED_HEX = "010000002670696e706f702e73617665642d706c6163652d636172642e62617463682d696e7075742e7631010000002368747470733a2f2f7777772e696e7374616772616d2e636f6d2f702f4142433132332f0100000009494e5354414752414d0100000004504f535400000001000000013101000000054b414b414f0100000009393837363534333231010000004065636134323939646133363434653065313464373131663166623439303130306263613936633639616165626531616439343538333761396639326332663832010000000ded9580ed8c9d20ecb9b4ed8e98";

	private static final String NULL_PREVIEW_SHA256 =
			"851a1c764c1d031a831cc1e51edfff8079db83ea370414b6e48f6891a15dfbc3";

	private static final String PRESENT_PREVIEW_FRAMED_HEX = "010000002670696e706f702e73617665642d706c6163652d636172642e62617463682d696e7075742e7631010000002668747470733a2f2f7777772e696e7374616772616d2e636f6d2f7265656c2f58595a3738392f0100000009494e5354414752414d01000000045245454c010000002c68747470733a2f2f666978747572652e63646e696e7374616772616d2e636f6d2f707265766965772e6a7067010000000a313730303030303030300100000026505249564154455f434152445f45585445524e414c5f55524c5f5245464552454e43455f563101000000013201000000054b414b414f0100000009393837363534333231010000004065636134323939646133363434653065313464373131663166623439303130306263613936633639616165626531616439343538333761396639326332663832010000000ded9580ed8c9d20ecb9b4ed8e9801000000054b414b414f01000000053132333435010000004066373066353736366531333832306663623031666238373938333334323136353965626435396234396438333866616431326432626233656438393237383634010000000b50696e506f702043616665";

	private static final String PRESENT_PREVIEW_SHA256 =
			"f0e51c47489ef6797a5c81ec0074d0fa736e6fa0cef71c52edd718255593196e";

	private static final String SECOND_OBSERVATION_SHA256 =
			"f70f5766e13820fcb01fb879833421659ebd59b49d838fad12d2bb3ed8927864";

	@Test
	void providerObservationMatchesTheIndependentLiteralVector() throws Exception {
		List<String> orderedSlots = observationSlots();
		SavedPlaceCardBatch.Selection selection = observation(0);

		assertThat(CanonicalSavedPlaceDigests.framedBytes(orderedSlots))
				.isEqualTo(HexFormat.of().parseHex(OBSERVATION_FRAMED_HEX));
		assertThat(HexFormat.of().formatHex(
				MessageDigest.getInstance("SHA-256").digest(
						HexFormat.of().parseHex(OBSERVATION_FRAMED_HEX))))
				.isEqualTo(OBSERVATION_SHA256);
		assertThat(HexFormat.of().formatHex(
				CanonicalSavedPlaceDigests.observation(selection)))
				.isEqualTo(OBSERVATION_SHA256);
	}

	@Test
	void idempotencyKeyMatchesTheIndependentLiteralVector() throws Exception {
		List<String> orderedSlots = List.of(
				"pinpop.saved-place-card.idempotency-key.v1",
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

		assertThat(CanonicalSavedPlaceDigests.framedBytes(orderedSlots))
				.isEqualTo(HexFormat.of().parseHex(IDEMPOTENCY_FRAMED_HEX));
		assertThat(HexFormat.of().formatHex(
				MessageDigest.getInstance("SHA-256").digest(
						HexFormat.of().parseHex(IDEMPOTENCY_FRAMED_HEX))))
				.isEqualTo(IDEMPOTENCY_SHA256);
		assertThat(HexFormat.of().formatHex(CanonicalSavedPlaceDigests.idempotency(
				"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b")))
				.isEqualTo(IDEMPOTENCY_SHA256);
	}

	@Test
	void nullPreviewFingerprintMatchesTheIndependentLiteralVector() throws Exception {
		List<String> orderedSlots = new ArrayList<>(List.of(
				"pinpop.saved-place-card.batch-input.v1",
				"https://www.instagram.com/p/ABC123/", "INSTAGRAM", "POST"));
		orderedSlots.add(null);
		orderedSlots.add(null);
		orderedSlots.add(null);
		orderedSlots.addAll(List.of(
				"1", "KAKAO", "987654321", OBSERVATION_SHA256, "핀팝 카페"));
		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				"https://www.instagram.com/p/ABC123/", "INSTAGRAM", "POST", null);

		assertThat(CanonicalSavedPlaceDigests.framedBytes(orderedSlots))
				.isEqualTo(HexFormat.of().parseHex(NULL_PREVIEW_FRAMED_HEX));
		assertThat(HexFormat.of().formatHex(
				MessageDigest.getInstance("SHA-256").digest(
						HexFormat.of().parseHex(NULL_PREVIEW_FRAMED_HEX))))
				.isEqualTo(NULL_PREVIEW_SHA256);
		assertThat(HexFormat.of().formatHex(
				CanonicalSavedPlaceDigests.batchFingerprint(source, List.of(observation(0)))))
				.isEqualTo(NULL_PREVIEW_SHA256);
	}

	@Test
	void presentPreviewAndTwoSelectionsMatchTheIndependentLiteralVector() throws Exception {
		List<String> orderedSlots = List.of(
				"pinpop.saved-place-card.batch-input.v1",
				"https://www.instagram.com/reel/XYZ789/", "INSTAGRAM", "REEL",
				"https://fixture.cdninstagram.com/preview.jpg", "1700000000",
				"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1", "2",
				"KAKAO", "987654321", OBSERVATION_SHA256, "핀팝 카페",
				"KAKAO", "12345", SECOND_OBSERVATION_SHA256, "PinPop Cafe");
		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				"https://www.instagram.com/reel/XYZ789/", "INSTAGRAM", "REEL",
				new SavedPlaceCardBatch.Preview(
						"https://fixture.cdninstagram.com/preview.jpg",
						Instant.ofEpochSecond(1_700_000_000L), 1_700_000_000L,
						"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1"));
		SavedPlaceCardBatch.Selection second = new SavedPlaceCardBatch.Selection(
				1, "KAKAO", "12345", Instant.ofEpochSecond(1_700_000_000L),
				1_700_000_000L, 1, "second", null, null, null, null, null, null,
				new BigDecimal("127.000000000000000"),
				new BigDecimal("37.500000000000000"),
				"https://place.map.kakao.com/12345", "PinPop Cafe",
				HexFormat.of().parseHex(SECOND_OBSERVATION_SHA256));

		assertThat(CanonicalSavedPlaceDigests.framedBytes(orderedSlots))
				.isEqualTo(HexFormat.of().parseHex(PRESENT_PREVIEW_FRAMED_HEX));
		assertThat(HexFormat.of().formatHex(
				MessageDigest.getInstance("SHA-256").digest(
						HexFormat.of().parseHex(PRESENT_PREVIEW_FRAMED_HEX))))
				.isEqualTo(PRESENT_PREVIEW_SHA256);
		assertThat(HexFormat.of().formatHex(CanonicalSavedPlaceDigests.batchFingerprint(
				source, List.of(observation(0), second))))
				.isEqualTo(PRESENT_PREVIEW_SHA256);
	}

	@Test
	void markerLengthAndUnsignedHighBitHaveExactMeaning() {
		List<String> nullSlot = new ArrayList<>(List.of("ctx"));
		nullSlot.add(null);
		assertThat(HexFormat.of().formatHex(CanonicalSavedPlaceDigests.framedBytes(nullSlot)))
				.isEqualTo("010000000363747800");
		assertThat(HexFormat.of().formatHex(
				CanonicalSavedPlaceDigests.framedBytes(List.of("ctx", ""))))
				.isEqualTo("01000000036374780100000000");

		byte[] below = new byte[32];
		byte[] above = new byte[32];
		below[0] = 0x7f;
		above[0] = (byte) 0x80;
		assertThat(CanonicalSavedPlaceDigests.compareUnsigned(below, above)).isNegative();
		assertThat(CanonicalSavedPlaceDigests.compareUnsigned(above, below)).isPositive();
	}

	@Test
	void hostileMarkerLengthUtf8TimeOrderAndRawDigestChangesCannotAliasCanonicalValues()
			throws Exception {
		byte[] canonical = HexFormat.of().parseHex(OBSERVATION_FRAMED_HEX);
		byte[] changedMarker = canonical.clone();
		changedMarker[0] = 0x00;
		byte[] changedLength = canonical.clone();
		changedLength[4] ^= 0x01;
		byte[] changedUtf8 = canonical.clone();
		changedUtf8[changedUtf8.length - 1] ^= 0x01;
		MessageDigest sha256 = MessageDigest.getInstance("SHA-256");

		assertThat(HexFormat.of().formatHex(sha256.digest(changedMarker)))
				.isNotEqualTo(OBSERVATION_SHA256);
		assertThat(HexFormat.of().formatHex(sha256.digest(changedLength)))
				.isNotEqualTo(OBSERVATION_SHA256);
		assertThat(HexFormat.of().formatHex(sha256.digest(changedUtf8)))
				.isNotEqualTo(OBSERVATION_SHA256);

		SavedPlaceCardBatch.Selection epochMillis = new SavedPlaceCardBatch.Selection(
				0, "KAKAO", "987654321", Instant.ofEpochSecond(1_700_000_000_000L),
				1_700_000_000_000L, 1, "핀팝 카페", "카페", "CE7", null, null,
				"New York 1", "1 Test Road", new BigDecimal("-73.985700000000000"),
				new BigDecimal("40.748400000000000"),
				"https://place.map.kakao.com/987654321", "핀팝 카페", new byte[32]);
		assertThat(CanonicalSavedPlaceDigests.observation(epochMillis))
				.isNotEqualTo(HexFormat.of().parseHex(OBSERVATION_SHA256));

		SavedPlaceCardBatch.Source source = new SavedPlaceCardBatch.Source(
				"https://www.instagram.com/reel/XYZ789/", "INSTAGRAM", "REEL",
				new SavedPlaceCardBatch.Preview(
						"https://fixture.cdninstagram.com/preview.jpg",
						Instant.ofEpochSecond(1_700_000_000L), 1_700_000_000L,
						"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1"));
		SavedPlaceCardBatch.Selection second = new SavedPlaceCardBatch.Selection(
				1, "KAKAO", "12345", Instant.ofEpochSecond(1_700_000_000L),
				1_700_000_000L, 1, "second", null, null, null, null, null, null,
				new BigDecimal("127.000000000000000"),
				new BigDecimal("37.500000000000000"),
				"https://place.map.kakao.com/12345", "PinPop Cafe",
				HexFormat.of().parseHex(SECOND_OBSERVATION_SHA256));
		assertThat(CanonicalSavedPlaceDigests.batchFingerprint(
				source, List.of(observation(0), second)))
				.isNotEqualTo(CanonicalSavedPlaceDigests.batchFingerprint(
						source, List.of(second, observation(0))));

		String framedHex = HexFormat.of().formatHex(
				CanonicalSavedPlaceDigests.framedBytes(List.of(
						"ctx", OBSERVATION_SHA256)));
		String digestAsUtf8Hex = HexFormat.of().formatHex(
				OBSERVATION_SHA256.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		assertThat(framedHex)
				.contains("0100000040" + digestAsUtf8Hex)
				.doesNotContain("0100000020" + OBSERVATION_SHA256);
	}

	private static List<String> observationSlots() {
		List<String> slots = new ArrayList<>(List.of(
				"pinpop.saved-place-card.provider-observation.v1", "KAKAO", "987654321",
				"1700000000", "1", "핀팝 카페", "카페", "CE7"));
		slots.add(null);
		slots.add(null);
		slots.addAll(List.of(
				"New York 1", "1 Test Road", "-73.985700000000000",
				"40.748400000000000", "https://place.map.kakao.com/987654321"));
		return slots;
	}

	private static SavedPlaceCardBatch.Selection observation(int ordinal) {
		return new SavedPlaceCardBatch.Selection(
				ordinal, "KAKAO", "987654321", Instant.ofEpochSecond(1_700_000_000L),
				1_700_000_000L, 1, "핀팝 카페", "카페", "CE7", null, null,
				"New York 1", "1 Test Road", new BigDecimal("-73.985700000000000"),
				new BigDecimal("40.748400000000000"),
				"https://place.map.kakao.com/987654321", "핀팝 카페",
				HexFormat.of().parseHex(OBSERVATION_SHA256));
	}
}
