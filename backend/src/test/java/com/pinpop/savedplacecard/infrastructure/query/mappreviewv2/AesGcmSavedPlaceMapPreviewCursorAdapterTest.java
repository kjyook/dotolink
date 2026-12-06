package com.pinpop.savedplacecard.infrastructure.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewCursorPort.Verification;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy.KeysetPosition;
import org.junit.jupiter.api.Test;

class AesGcmSavedPlaceMapPreviewCursorAdapterTest {

	private static final UUID OWNER =
			UUID.fromString("15600000-0000-4000-8000-000000000001");
	private static final UUID OTHER =
			UUID.fromString("15600000-0000-4000-8000-000000000002");
	private static final Instant NOW = Instant.parse("2026-09-11T00:00:00Z");

    @Test void neutralEpochAndCategoryContextCannotBeReplayedAcrossLegacyOrAnotherEpoch(){
        var adapter=adapter(keyring(),NOW);var position=new KeysetPosition(NOW.minusSeconds(1),UUID.randomUUID());var epoch=UUID.randomUUID();
        var neutral=adapter.issue(OWNER,position,true,true,true,epoch);assertThat(adapter.verify(neutral,OWNER,true,true,true,epoch)).isEqualTo(new Verification.Verified(position));
        assertThat(adapter.verify(neutral,OWNER,true,true,true)).isInstanceOf(Verification.Invalid.class);
        assertThat(adapter.verify(adapter.issue(OWNER,position,true,true,true),OWNER,true,true,true,epoch)).isInstanceOf(Verification.Invalid.class);
        assertThat(adapter.verify(neutral,OWNER,true,true,true,UUID.randomUUID())).isInstanceOf(Verification.Invalid.class);
        assertThat(adapter.verify(neutral,OTHER,true,true,true,epoch)).isInstanceOf(Verification.Invalid.class);
        assertThat(adapter.verify(neutral,OWNER,true,false,true,epoch)).isInstanceOf(Verification.Invalid.class);
    }

	@Test
	void roundTripsAndRejectsTamperWrongOwnerExpiryAndOtherEndpointWire() {
		SavedPlaceMapPreviewCursorKeyring keyring = keyring();
		AesGcmSavedPlaceMapPreviewCursorAdapter adapter = adapter(keyring, NOW);
		KeysetPosition position = new KeysetPosition(
				Instant.parse("2026-09-10T01:02:03.456789Z"),
				UUID.fromString("15610000-0000-4000-8000-000000000001"));
		String cursor = adapter.issue(OWNER, position);

		assertThat(cursor).startsWith("ppmp1.map.");
		assertThat(adapter.verify(cursor, OWNER))
				.isEqualTo(new Verification.Verified(position));
		assertThat(adapter.verify(cursor, OTHER)).isInstanceOf(Verification.Invalid.class);
		char replacement = cursor.charAt(cursor.length() - 1) == 'A' ? 'B' : 'A';
		String tampered = cursor.substring(0, cursor.length() - 1) + replacement;
		assertThat(adapter.verify(tampered, OWNER))
				.isInstanceOf(Verification.Invalid.class);
		assertThat(adapter(keyring, NOW.plusSeconds(900)).verify(cursor, OWNER))
				.isInstanceOf(Verification.Invalid.class);
		assertThat(adapter.verify("ppcq2.map.AA.AA", OWNER))
				.isInstanceOf(Verification.Invalid.class);
	}

    @Test void bindsMapOptInIndependentlyFromPersonalAndWireVersion() {
        var codec = adapter(keyring(),NOW);
        var position = new KeysetPosition(NOW.minusSeconds(1),OWNER);
        for (boolean personal : new boolean[]{false,true}) for (boolean maps : new boolean[]{false,true}) {
            var token = codec.issue(OWNER,position,personal,true,maps);
            for (boolean otherPersonal : new boolean[]{false,true}) for (boolean otherMaps : new boolean[]{false,true}) {
                var result = codec.verify(token,OWNER,otherPersonal,true,otherMaps);
                if (personal == otherPersonal && maps == otherMaps) assertThat(result).isInstanceOf(Verification.Verified.class);
                else assertThat(result).isInstanceOf(Verification.Invalid.class);
            }
        }
    }

	private static AesGcmSavedPlaceMapPreviewCursorAdapter adapter(
			SavedPlaceMapPreviewCursorKeyring keyring, Instant now) {
		return new AesGcmSavedPlaceMapPreviewCursorAdapter(
				keyring, Clock.fixed(now, ZoneOffset.UTC), () -> new byte[12]);
	}

	private static SavedPlaceMapPreviewCursorKeyring keyring() {
		byte[] bytes = new byte[32];
		Arrays.fill(bytes, (byte) 7);
		return SavedPlaceMapPreviewCursorKeyring.parse(
				"map=" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), "map");
	}
    @Test void bindsWireVersionAndCollectionModeIncludingPrefixTampering() {
        var adapter = adapter(keyring(), NOW);
        var position = new KeysetPosition(NOW.minusSeconds(1), OWNER);
        for (boolean address : new boolean[] {false, true}) for (boolean inclusive : new boolean[] {false, true}) {
            var token = adapter.issue(OWNER, position, inclusive, address);
            assertThat(token).startsWith(address ? "ppmp2." : "ppmp1.");
            assertThat(adapter.verify(token, OWNER, inclusive, address)).isEqualTo(new Verification.Verified(position));
            assertThat(adapter.verify(token, OWNER, !inclusive, address)).isInstanceOf(Verification.Invalid.class);
            assertThat(adapter.verify(token, OWNER, inclusive, !address)).isInstanceOf(Verification.Invalid.class);
            var changed = token.replaceFirst(address ? "ppmp2" : "ppmp1", address ? "ppmp1" : "ppmp2");
            assertThat(adapter.verify(changed, OWNER, inclusive, !address)).isInstanceOf(Verification.Invalid.class);
            assertThat(adapter.verify(token, OTHER, inclusive, address)).isInstanceOf(Verification.Invalid.class);
            assertThat(adapter(keyring(), NOW.plusSeconds(900)).verify(token, OWNER, inclusive, address)).isInstanceOf(Verification.Invalid.class);
        }
        assertThat(adapter.issue(OWNER, position)).isEqualTo(adapter.issue(OWNER, position, false, false));
    }

}
