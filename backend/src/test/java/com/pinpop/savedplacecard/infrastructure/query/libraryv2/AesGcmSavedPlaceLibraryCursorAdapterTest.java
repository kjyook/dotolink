package com.pinpop.savedplacecard.infrastructure.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryCursorPort;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.WeekWindow;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CategoryFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CursorContext;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.ExecutionFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.KeysetPosition;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.QueryState;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;
import org.junit.jupiter.api.Test;

class AesGcmSavedPlaceLibraryCursorAdapterTest {

	private static final HexFormat HEX = HexFormat.of();
	private static final byte[] SECRET = HEX.parseHex(
			"000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
	private static final byte[] NONCE = HEX.parseHex("000102030405060708090a0b");
	private static final Instant NOW = Instant.parse("2026-09-07T00:00:00Z");
	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000191");
	private static final KeysetPosition POSITION = new KeysetPosition(
			Instant.parse("2026-09-05T12:34:56.123000Z"),
			UUID.fromString("10000000-0000-4000-8000-000000000191"));
	private static final String TOKEN = "ppcq2.k1.AAECAwQFBgcICQoL."
			+ "M94BDcZN17270f44QhxaRW0nNnVZZ-v8eU9j2YzRB2gUhGkLM0QQn7FATNe_"
			+ "BY_c47TdcVvWBkSNlszizg";

    @Test void neutralOtherFilterEpochAndReaderCannotReuseLegacyOrOtherNeutralCursors(){
        var codec=new AesGcmSavedPlaceLibraryCursorAdapter(keyring("k1",SECRET),Clock.fixed(NOW,ZoneOffset.UTC));var epoch=UUID.randomUUID();
        var read=new com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext(epoch,com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.Reader.CARD_LIST_V2);
        var query=new com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.EffectiveQuery(OWNER,null,CategoryFilter.OTHER,ExecutionFilter.ALL,20,true,true,read);var context=query.cursorContext();
        assertThat(context.categoryPolicy()).isEqualTo("saved-place-library-category.v2");var token=codec.issue(context,WeekWindow.fromStart(LocalDate.of(2026,9,7)),POSITION);assertThat(codec.verify(token,context)).isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Verified.class);
        var old=context(OWNER,null,CategoryFilter.ALL,ExecutionFilter.ALL,20);assertThat(codec.verify(token,old)).isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);assertThat(codec.verify(TOKEN,context)).isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
        for(var other:java.util.List.of(new com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext(UUID.randomUUID(),read.reader()),new com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext(epoch,com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.Reader.CARD_LIST_V1))){
            var changed=new com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.EffectiveQuery(OWNER,null,CategoryFilter.OTHER,ExecutionFilter.ALL,20,true,true,other).cursorContext();assertThat(codec.verify(token,changed)).isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
        }
        assertThatThrownBy(()->new com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.EffectiveQuery(OWNER,null,CategoryFilter.OTHER,ExecutionFilter.ALL,20,true,true).cursorContext()).isInstanceOf(IllegalArgumentException.class);
    }

	@Test
	void matchesTheApprovedHkdfAadAndCiphertextGoldenVector() throws Exception {
		SavedPlaceLibraryCursorKeyring keyring = keyring("k1", SECRET);
		CursorContext context = context(OWNER, "카페", CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, 20);
		AesGcmSavedPlaceLibraryCursorAdapter adapter =
				new AesGcmSavedPlaceLibraryCursorAdapter(keyring,
						Clock.fixed(NOW, ZoneOffset.UTC), () -> NONCE.clone());

		assertThat(HEX.formatHex(AesGcmSavedPlaceLibraryCursorAdapter
				.derivedKeyBytes(keyring.activeKey())))
				.isEqualTo("40c34133cc4a9fceb07c8cb6572515e06f89f684bb31efd683377f4fe4f77737");
		assertThat(HEX.formatHex(AesGcmSavedPlaceLibraryCursorAdapter.queryDigest(context)))
				.isEqualTo("affb3a5683ac96aa1cf195d5c77bba00c3df1264e34e9d5cf297ee65e9d8ecc3");
		assertThat(HEX.formatHex(java.security.MessageDigest.getInstance("SHA-256")
				.digest(AesGcmSavedPlaceLibraryCursorAdapter.aad(context, "k1", NONCE))))
				.isEqualTo("b71031666d3621a355645408b845dccdad619ef67f3f847fff4b298311938a76");
		assertThat(adapter.issue(context, WeekWindow.fromStart(LocalDate.of(2026, 9, 7)),
				POSITION)).isEqualTo(TOKEN);
		assertThat(adapter.verify(TOKEN, context)).isEqualTo(
				new SavedPlaceLibraryCursorPort.Verification.Verified(
						WeekWindow.fromStart(LocalDate.of(2026, 9, 7)), POSITION));
	}

	@Test
	void rejectsTamperContextExpiryAndRemovedKeysWithoutExposingPlaintext() {
		SavedPlaceLibraryCursorKeyring keyring = keyring("k1", SECRET);
		CursorContext context = context(OWNER, "카페", CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, 20);
		AesGcmSavedPlaceLibraryCursorAdapter adapter =
				new AesGcmSavedPlaceLibraryCursorAdapter(keyring,
						Clock.fixed(NOW, ZoneOffset.UTC), () -> NONCE.clone());

		assertThat(adapter.verify(TOKEN.substring(0, TOKEN.length() - 1) + "A", context))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		assertThat(adapter.verify(TOKEN, context(OWNER, "카페", CategoryFilter.FOOD,
				ExecutionFilter.THIS_WEEK, 20)))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		assertThat(adapter.verify(TOKEN, context(
				UUID.fromString("00000000-0000-4000-8000-000000000192"), "카페",
				CategoryFilter.CAFE, ExecutionFilter.THIS_WEEK, 20)))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		assertThat(adapter.verify(TOKEN, context(OWNER, "카페", CategoryFilter.CAFE,
				ExecutionFilter.VISITED, 20)))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		assertThat(adapter.verify(TOKEN, context(OWNER, "카페", CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, 21)))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		assertThat(adapter.verify(TOKEN, context(OWNER, null, CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, 20)))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		assertThat(new AesGcmSavedPlaceLibraryCursorAdapter(keyring,
				Clock.fixed(NOW.minusSeconds(1), ZoneOffset.UTC))
				.verify(TOKEN, context))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		assertThat(new AesGcmSavedPlaceLibraryCursorAdapter(keyring,
				Clock.fixed(NOW.plusSeconds(899), ZoneOffset.UTC))
				.verify(TOKEN, context))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Verified.class);
		assertThat(new AesGcmSavedPlaceLibraryCursorAdapter(keyring,
				Clock.fixed(NOW.plusSeconds(900), ZoneOffset.UTC))
				.verify(TOKEN, context))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		SavedPlaceLibraryCursorKeyring removed = keyring("k2", SECRET);
		assertThat(new AesGcmSavedPlaceLibraryCursorAdapter(
				removed, Clock.fixed(NOW, ZoneOffset.UTC)).verify(TOKEN, context))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		assertThat(TOKEN).doesNotContain(OWNER.toString(), "2026-09-07", "2026-09-05");
	}

	@Test
	void rejectsEveryNoncanonicalOuterWireBeforeAuthenticatedPlaintextParsing() {
		AesGcmSavedPlaceLibraryCursorAdapter adapter = new AesGcmSavedPlaceLibraryCursorAdapter(
				keyring("k1", SECRET), Clock.fixed(NOW, ZoneOffset.UTC));
		CursorContext context = context(OWNER, "카페", CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, 20);

		for (String wire : new String[] {
				null, "", "ppcq2", "ppcq2.k1..", "ppcq2.k1.AAECAwQFBgcICQoL",
				"other.k1.AAECAwQFBgcICQoL." + TOKEN.substring(TOKEN.lastIndexOf('.') + 1),
				TOKEN.replace(".AAECAwQFBgcICQoL.", ".AAECAwQFBgcICQoL=."),
				TOKEN + ".extra", "ppcq2.%6b1.AAECAwQFBgcICQoL.abc",
				"가" + TOKEN, "a".repeat(513) }) {
			assertThat(adapter.verify(wire, context)).as(String.valueOf(wire))
					.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
		}
	}

	@Test
	void everyIssuedContinuationUsesTheActiveKidAndAFreshNonce() {
		byte[] secondSecret = SECRET.clone();
		secondSecret[0] = 99;
		String entries = "k1=" + encoded(SECRET) + ",k2=" + encoded(secondSecret);
		SavedPlaceLibraryCursorKeyring keyring =
				SavedPlaceLibraryCursorKeyring.parse(entries, "k2");
		AtomicInteger sequence = new AtomicInteger();
		AesGcmSavedPlaceLibraryCursorAdapter adapter =
				new AesGcmSavedPlaceLibraryCursorAdapter(keyring,
						Clock.fixed(NOW, ZoneOffset.UTC), () -> {
							byte[] nonce = new byte[12];
							nonce[11] = (byte) sequence.incrementAndGet();
							return nonce;
						});
		CursorContext context = context(OWNER, null, CategoryFilter.ALL,
				ExecutionFilter.ALL, 20);
		String retainedOldKeyToken = new AesGcmSavedPlaceLibraryCursorAdapter(
				keyring("k1", SECRET), Clock.fixed(NOW, ZoneOffset.UTC),
				() -> NONCE.clone()).issue(context,
						WeekWindow.fromStart(LocalDate.of(2026, 9, 7)), POSITION);

		String first = adapter.issue(context,
				WeekWindow.fromStart(LocalDate.of(2026, 9, 7)), POSITION);
		String second = adapter.issue(context,
				WeekWindow.fromStart(LocalDate.of(2026, 9, 7)), POSITION);

		assertThat(first).startsWith("ppcq2.k2.").isNotEqualTo(second);
		assertThat(second).startsWith("ppcq2.k2.");
		assertThat(adapter.verify(first, context))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Verified.class);
		assertThat(adapter.verify(second, context))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Verified.class);
		assertThat(adapter.verify(retainedOldKeyToken, context))
				.isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Verified.class);
	}

	@Test
	void nonceOrClockFailuresRemainInternalInsteadOfBecomingInvalidCursor() {
		SavedPlaceLibraryCursorKeyring keyring = keyring("k1", SECRET);
		CursorContext context = context(OWNER, null, CategoryFilter.ALL,
				ExecutionFilter.ALL, 20);
		AesGcmSavedPlaceLibraryCursorAdapter badNonce =
				new AesGcmSavedPlaceLibraryCursorAdapter(keyring,
						Clock.fixed(NOW, ZoneOffset.UTC), () -> new byte[11]);

		assertThatThrownBy(() -> badNonce.issue(context,
				WeekWindow.fromStart(LocalDate.of(2026, 9, 7)), POSITION))
				.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> new AesGcmSavedPlaceLibraryCursorAdapter(
				keyring, Clock.fixed(Instant.parse("1969-12-31T23:59:59Z"), ZoneOffset.UTC))
				.issue(context, WeekWindow.fromStart(LocalDate.of(2026, 9, 7)), POSITION))
				.isInstanceOf(IllegalStateException.class);
	}

    @Test void bindsAllFourIndependentMapAndPersonalModes() {
        var codec = new AesGcmSavedPlaceLibraryCursorAdapter(keyring("active",new byte[32]),Clock.fixed(NOW,ZoneOffset.UTC));
        var week = WeekWindow.fromStart(LocalDate.of(2026,9,7));
        var position = new KeysetPosition(NOW.minusSeconds(1),POSITION.cardId());
        for (boolean personal : new boolean[]{false,true}) for (boolean maps : new boolean[]{false,true}) {
            var query = new com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.EffectiveQuery(OWNER,null,CategoryFilter.ALL,ExecutionFilter.ALL,20,personal,maps);
            var token = codec.issue(query.cursorContext(),week,position);
            for (boolean otherPersonal : new boolean[]{false,true}) for (boolean otherMaps : new boolean[]{false,true}) {
                var other = new com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.EffectiveQuery(OWNER,null,CategoryFilter.ALL,ExecutionFilter.ALL,20,otherPersonal,otherMaps);
                var result = codec.verify(token,other.cursorContext());
                if (personal == otherPersonal && maps == otherMaps) assertThat(result).isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Verified.class);
                else assertThat(result).isInstanceOf(SavedPlaceLibraryCursorPort.Verification.Invalid.class);
            }
        }
    }

	private static SavedPlaceLibraryCursorKeyring keyring(String kid, byte[] secret) {
		return SavedPlaceLibraryCursorKeyring.parse(kid + "=" + encoded(secret), kid);
	}

	private static String encoded(byte[] secret) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
	}

	private static CursorContext context(
			UUID owner, String query, CategoryFilter category,
			ExecutionFilter execution, int limit) {
		return new CursorContext(owner,
				query == null ? QueryState.ABSENT : QueryState.PRESENT, query,
				category, execution, SavedPlaceLibraryExecutionPolicy.TIME_ZONE,
				SavedPlaceLibrarySearchNormalizer.POLICY,
				SavedPlaceLibraryCategoryPolicy.POLICY,
				SavedPlaceLibraryExecutionPolicy.POLICY,
				limit, "lastSavedAt.desc,cardId.desc");
	}
}
