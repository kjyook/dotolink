package com.pinpop.savedplacecard.domain.visit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Version;
import org.junit.jupiter.api.Test;

class SavedPlaceVisitDigestsTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000190");

	private static final UUID CARD =
			UUID.fromString("10000000-0000-4000-8000-000000000190");

	private static final UUID PLAN =
			UUID.fromString("20000000-0000-4000-8000-000000000190");

	private static final UUID KEY =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	@Test
	void matchesEveryApprovedGoldenVector() {
		assertThat(hex(SavedPlaceVisitDigests.idempotency(KEY)))
				.isEqualTo("bc8865dadcd77d2f76c14ee5a40d3cdd26d6bfc625b230aa5ad7e677b996d4c0");
		assertThat(hex(SavedPlaceVisitDigests.upsertPlan(
				OWNER, CARD, LocalDate.parse("2026-09-05"), null)))
				.isEqualTo("52afcf30344eafff1756633da18103559d964d1b9e2052306410e65b16e74932");
		assertThat(hex(SavedPlaceVisitDigests.upsertPlan(
				OWNER, CARD, LocalDate.parse("2026-09-06"), new Version(PLAN, 3))))
				.isEqualTo("c74f94d79d1f396b5b1b3d51719365fc576bd088070972e4a365bff40c47e1c2");
		assertThat(hex(SavedPlaceVisitDigests.cancelPlan(
				OWNER, CARD, new Version(PLAN, 3))))
				.isEqualTo("dcb0c17bd3c3c92e4e964f0eaba582c3e587c2a3edee8c694f94205c55345ddd");
		assertThat(hex(SavedPlaceVisitDigests.markVisited(OWNER, CARD)))
				.isEqualTo("e91bc2ce161375865acb33dc1950b562e5dc3efd8fd9426a45194195884e9ae4");
	}

	@Test
	void bindsEveryRequestDimensionAndDistinguishesNullFromEmpty() {
		byte[] baseline = SavedPlaceVisitDigests.upsertPlan(
				OWNER, CARD, LocalDate.parse("2026-09-06"), new Version(PLAN, 3));

		assertThat(SavedPlaceVisitDigests.upsertPlan(
				UUID.randomUUID(), CARD, LocalDate.parse("2026-09-06"), new Version(PLAN, 3)))
				.isNotEqualTo(baseline);
		assertThat(SavedPlaceVisitDigests.upsertPlan(
				OWNER, UUID.randomUUID(), LocalDate.parse("2026-09-06"), new Version(PLAN, 3)))
				.isNotEqualTo(baseline);
		assertThat(SavedPlaceVisitDigests.upsertPlan(
				OWNER, CARD, LocalDate.parse("2026-09-07"), new Version(PLAN, 3)))
				.isNotEqualTo(baseline);
		assertThat(SavedPlaceVisitDigests.upsertPlan(
				OWNER, CARD, LocalDate.parse("2026-09-06"), new Version(UUID.randomUUID(), 3)))
				.isNotEqualTo(baseline);
		assertThat(SavedPlaceVisitDigests.upsertPlan(
				OWNER, CARD, LocalDate.parse("2026-09-06"), new Version(PLAN, 4)))
				.isNotEqualTo(baseline);
		assertThat(SavedPlaceVisitDigests.upsertPlan(
				OWNER, CARD, LocalDate.parse("2026-09-06"), null))
				.isNotEqualTo(baseline);
		assertThat(SavedPlaceVisitDigests.cancelPlan(OWNER, CARD, new Version(PLAN, 3)))
				.isNotEqualTo(baseline);
		assertThat(SavedPlaceVisitDigests.markVisited(OWNER, CARD)).isNotEqualTo(baseline);

		List<String> nullSlot = new ArrayList<>(List.of("ctx"));
		nullSlot.add(null);
		assertThat(SavedPlaceVisitDigests.framedBytes(nullSlot))
				.isNotEqualTo(SavedPlaceVisitDigests.framedBytes(List.of("ctx", "")));
		assertThat(SavedPlaceVisitDigests.framedBytes(List.of("ctx", "ab", "c")))
				.isNotEqualTo(SavedPlaceVisitDigests.framedBytes(List.of("ctx", "a", "bc")));
	}

	@Test
	void rejectsNonVersionFourIdempotencyKeys() {
		assertThatThrownBy(() -> SavedPlaceVisitDigests.idempotency(
				UUID.fromString("01890f2e-b844-1e9f-a4d2-2f9a1a79c03b")))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static String hex(byte[] value) {
		return HexFormat.of().formatHex(value);
	}

}
