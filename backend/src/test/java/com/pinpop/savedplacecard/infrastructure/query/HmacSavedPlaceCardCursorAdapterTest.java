package com.pinpop.savedplacecard.infrastructure.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort.Context;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort.Position;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardCursorPort.Verification;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;

import org.junit.jupiter.api.Test;

class HmacSavedPlaceCardCursorAdapterTest {

	private static final String KEY =
			"AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";

	private static final UUID OWNER =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final UUID CARD =
			UUID.fromString("12890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	private static final Instant ISSUED_AT = Instant.ofEpochSecond(1_700_000_000L);

	private static final Instant SAVED_AT =
			Instant.ofEpochSecond(1_699_999_999L, 123_456_000L);

	private static final String VECTOR = "ppcq1.k1."
			+ "AQAAAABlU_EAAAAAAGVT9IQABgokGBDgABKJDy64RE6fpNIvmhp5wDs."
			+ "kvdfBmFaJ-ktmX1Jfz9mfXe4M5y5WwkNxmrD733Drqs";

	@Test
	void emitsTheIndependentFullTagVectorAndRoundTripsCanonicalPosition() {
		HmacSavedPlaceCardCursorAdapter cursor = adapter("k1=" + KEY, "k1", ISSUED_AT);
		Context context = context(OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU, 20);

		String issued = cursor.issue(context, new Position(SAVED_AT, CARD));

		assertThat(issued).isEqualTo(VECTOR);
		assertThat(cursor.verify(issued, context))
				.isEqualTo(new Verification.Verified(new Position(SAVED_AT, CARD)));
	}

	@Test
	void acceptsExactTtlBoundaryAndRejectsExpiryAndEveryBoundContextChange() {
		Context context = context(OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU, 20);
		assertThat(adapter("k1=" + KEY, "k1", ISSUED_AT)
				.verify(VECTOR, context)).isInstanceOf(Verification.Verified.class);
		assertThat(adapter("k1=" + KEY, "k1", ISSUED_AT.plusSeconds(899))
				.verify(VECTOR, context)).isInstanceOf(Verification.Verified.class);
		assertThat(adapter("k1=" + KEY, "k1", ISSUED_AT.plusSeconds(900))
				.verify(VECTOR, context)).isEqualTo(new Verification.Invalid());

		for (Context changed : List.of(
				context(UUID.fromString("21890f2e-b844-4e9f-a4d2-2f9a1a79c03b"),
						"CE7", SavedPlaceCardRegion.Code.DAEGU, 20),
				context(OWNER, "FD6", SavedPlaceCardRegion.Code.DAEGU, 20),
				context(OWNER, "CE7", SavedPlaceCardRegion.Code.SEOUL, 20),
				context(OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU, 21))) {
			assertThat(adapter("k1=" + KEY, "k1", ISSUED_AT).verify(VECTOR, changed))
					.isEqualTo(new Verification.Invalid());
		}
	}

	@Test
	void retainedOldKeyVerifiesAndRemovalOrHostileWireFailsClosed() {
		String otherKey = "Hh8cHRobGBcWFRQTEhEQDw4NDAsKCQgHBgUEAwIBAAA";
		HmacSavedPlaceCardCursorAdapter retained = adapter(
				"k1=" + KEY + ",k2=" + otherKey, "k2", ISSUED_AT);
		assertThat(retained.verify(VECTOR,
				context(OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU, 20)))
				.isInstanceOf(Verification.Verified.class);
		assertThat(adapter("k2=" + otherKey, "k2", ISSUED_AT).verify(VECTOR,
				context(OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU, 20)))
				.isEqualTo(new Verification.Invalid());

		for (String hostile : List.of(
				"", "ppcq2.k1.a.b", "ppcq1.k1.a.b", VECTOR + "=", VECTOR + ".x",
				VECTOR.replace("kvdf", "lvdf"), "ppcq1.키.a.b", "x".repeat(513))) {
			assertThat(retained.verify(hostile,
					context(OWNER, "CE7", SavedPlaceCardRegion.Code.DAEGU, 20)))
					.as(hostile).isEqualTo(new Verification.Invalid());
		}
	}

	@Test
	void keyringRejectsAbsentMalformedDuplicateNoncanonicalAndMissingActiveKey() {
		for (String entries : List.of(
				"", " k1=" + KEY, "k1=" + KEY + " ", "k1=" + KEY + ",k1=" + KEY,
				"k1=" + KEY + "=", "k1=abcd", "k1=" + KEY + ",", "a=" + KEY
						+ ",b=" + KEY + ",c=" + KEY + ",d=" + KEY + ",e=" + KEY)) {
			assertThatThrownBy(() -> SavedPlaceCardCursorKeyring.parse(entries, "k1"))
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessage("invalid saved-place query cursor keyring");
		}
		assertThatThrownBy(() -> SavedPlaceCardCursorKeyring.parse("k1=" + KEY, "k2"))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void issuerRejectsPrecisionThatTheCanonicalPayloadCannotRepresent() {
		HmacSavedPlaceCardCursorAdapter cursor = adapter("k1=" + KEY, "k1", ISSUED_AT);
		assertThatThrownBy(() -> cursor.issue(
				context(OWNER, null, null, 20),
				new Position(Instant.ofEpochSecond(1, 1), CARD)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("microsecond");
	}

	private static Context context(
			UUID owner, String category, SavedPlaceCardRegion.Code region, int limit) {
		return new Context(owner, category, region, limit);
	}

	private static HmacSavedPlaceCardCursorAdapter adapter(
			String entries, String activeKid, Instant now) {
		return new HmacSavedPlaceCardCursorAdapter(
				SavedPlaceCardCursorKeyring.parse(entries, activeKid),
				Clock.fixed(now, ZoneOffset.UTC));
	}
}
