package com.pinpop.savedplacecard.infrastructure.persistence;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.pinpop.extractionjob.domain.CanonicalSlotFrame;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardV3ReplayVerifierPort;

/** In-memory active/retiring HMAC keyring; raw proof and unkeyed proof digest are never retained. */
public final class HmacSavedPlaceCardV3ReplayVerifier
		implements SavedPlaceCardV3ReplayVerifierPort {

	private static final String PURPOSE = "pinpop.saved-place-card.v3-committed-replay.v1";
	private final Map<String, byte[]> keys;
	private final String activeKeyId;

	public HmacSavedPlaceCardV3ReplayVerifier(String encodedKeyring) {
		Map<String, byte[]> parsed = new LinkedHashMap<>();
		String active = null;
		if (encodedKeyring == null || encodedKeyring.isEmpty()
				|| encodedKeyring.chars().anyMatch(Character::isWhitespace)) {
			throw new IllegalArgumentException("saved replay keyring is missing or malformed");
		}
		for (String entry : encodedKeyring.split(",", -1)) {
			int separator = entry.indexOf('=');
			if (separator < 1 || separator != entry.lastIndexOf('=')) throw malformed();
			String keyId = entry.substring(0, separator);
			String wire = entry.substring(separator + 1);
			if (!keyId.matches("[a-z0-9][a-z0-9_-]{0,31}")
					|| !wire.matches("[A-Za-z0-9_-]{43}")) throw malformed();
			byte[] key;
			try { key = Base64.getUrlDecoder().decode(wire); }
			catch (IllegalArgumentException failure) { throw malformed(); }
			if (key.length != 32
					|| !Base64.getUrlEncoder().withoutPadding().encodeToString(key).equals(wire)
					|| parsed.put(keyId, key) != null) throw malformed();
			if (active == null) active = keyId;
		}
		if (parsed.isEmpty() || parsed.size() > 3) throw malformed();
		this.keys = Map.copyOf(parsed);
		this.activeKeyId = active;
	}

	@Override public boolean available() { return true; }

	@Override
	public Binding bind(Input input) {
		return new Binding(this.activeKeyId, calculate(this.activeKeyId, input));
	}

	@Override
	public boolean matches(String keyId, byte[] expected, Input input) {
		if (expected == null || expected.length != 32 || !this.keys.containsKey(keyId)) return false;
        if (input.mixedRequestSlots() != null) return MessageDigest.isEqual(expected, calculate(keyId, input));
		boolean legacy = MessageDigest.isEqual(expected, calculate(keyId,
                new Input(input.ownerId(), input.idempotencyKey(), input.saveProof(), input.selectedCandidateIds(), 3)));
        boolean successor = MessageDigest.isEqual(expected, calculate(keyId,
                new Input(input.ownerId(), input.idempotencyKey(), input.saveProof(), input.selectedCandidateIds(), 4)));
        return legacy | successor;
	}

	private byte[] calculate(String keyId, Input input) {
		Objects.requireNonNull(input, "input");
		List<String> slots = new ArrayList<>();
		slots.add(input.mixedRequestSlots() != null ? "pinpop.saved-place-card.mixed-batch.v2-committed-replay.v1" : input.proofVersion() == 4 ? "pinpop.saved-place-card.v4-committed-replay.v1" : PURPOSE);
		slots.add(input.ownerId().toString());
		slots.add(input.idempotencyKey());
		slots.add(input.saveProof());
		slots.add(Integer.toString(input.selectedCandidateIds().size()));
		slots.addAll(input.selectedCandidateIds());
        if (input.mixedRequestSlots() != null) slots.addAll(input.mixedRequestSlots());
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(this.keys.get(keyId), "HmacSHA256"));
			return mac.doFinal(CanonicalSlotFrame.encode(slots));
		}
		catch (GeneralSecurityException failure) {
			throw new IllegalStateException("HmacSHA256 is unavailable", failure);
		}
	}

	private static IllegalArgumentException malformed() {
		return new IllegalArgumentException("saved replay keyring is malformed");
	}
}
