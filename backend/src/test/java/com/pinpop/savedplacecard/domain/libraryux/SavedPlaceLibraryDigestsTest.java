package com.pinpop.savedplacecard.domain.libraryux;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HexFormat;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class SavedPlaceLibraryDigestsTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000195");
	private static final UUID CARD = UUID.fromString("10000000-0000-4000-8000-000000000195");

	@Test
	void matchesTheApprovedIdempotencyKeyDigestVector() {
		byte[] digest = SavedPlaceLibraryDigests.idempotencyKey(
				UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b"));

		assertThat(HexFormat.of().formatHex(digest)).isEqualTo(
				"a2deb6225a1dcad185a42ab4ab21fbd8a45e5d40937fb7b2a67e686e53c7e090");
	}

	@Test
	void matchesTheApprovedFavoriteAndRemoveCommandDigestVectors() {
		byte[] favorite = SavedPlaceLibraryDigests.command(
				SavedPlaceLibraryDigests.Action.SET_FAVORITE, OWNER, CARD, 7, true);
		byte[] remove = SavedPlaceLibraryDigests.command(
				SavedPlaceLibraryDigests.Action.REMOVE_CARD, OWNER, CARD, 7, null);

		assertThat(HexFormat.of().formatHex(favorite)).isEqualTo(
				"465320443ae40a99142eba8905e3bc33e92d6ba4cf97358669e284854f6bde93");
		assertThat(HexFormat.of().formatHex(remove)).isEqualTo(
				"a49aae82e60bc340c188e2daa721fbbe193f79e6ae88fecd1ab3158c5dd3024c");
	}
}
