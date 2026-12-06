package com.pinpop.savedplacecard.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardV3ReplayVerifierPort;
import org.junit.jupiter.api.Test;

class HmacMixedSavedPlaceReplayVerifierTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000210");
	private static final String KEY = "00000000-0000-4000-8000-000000000211";

	@Test
	void privateFieldsAndSourceChoiceAreBoundToTheExactCommittedReplay() {
		var verifier = verifier();
		var original = input(privateSlots("이지지커피", "대구 중구 동덕로 84-7",
				"128.1", "35.8", "아기자기한 내부"));
		var binding = verifier.bind(original);
		assertThat(verifier.matches(binding.keyId(), binding.verifier(), original)).isTrue();

		for (int index = 4; index <= 9; index++) {
			List<String> changed = new ArrayList<>(original.mixedRequestSlots());
			changed.set(index, changed.get(index) + "-changed");
			assertThat(verifier.matches(binding.keyId(), binding.verifier(), input(changed)))
					.as("private slot %s", index).isFalse();
		}

		var choice = input(List.of("https://www.instagram.com/p/source/", "PROOF", "1",
				"KAKAO_VERIFIED", "kc-1", OWNER.toString(), "7", "KEEP_EXISTING"));
		var choiceBinding = verifier.bind(choice);
		for (int index = 5; index <= 7; index++) {
			List<String> changed = new ArrayList<>(choice.mixedRequestSlots());
			changed.set(index, changed.get(index) + (index == 6 ? "1" : "-changed"));
			assertThat(verifier.matches(choiceBinding.keyId(), choiceBinding.verifier(), input(changed)))
					.as("source choice slot %s", index).isFalse();
		}
	}

	private static List<String> privateSlots(String name, String address, String longitude,
			String latitude, String note) {
		return List.of("https://www.instagram.com/p/source/", "NO_PROOF", "1",
				"USER_CONFIRMED", "00000000-0000-4000-8000-000000000212",
				name, address, longitude, latitude, note);
	}

	private static SavedPlaceCardV3ReplayVerifierPort.Input input(List<String> slots) {
		return new SavedPlaceCardV3ReplayVerifierPort.Input(OWNER, KEY, "", List.of(), 4, slots);
	}

	private static HmacSavedPlaceCardV3ReplayVerifier verifier() {
		byte[] key = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
		return new HmacSavedPlaceCardV3ReplayVerifier(
				"active=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key));
	}
}
