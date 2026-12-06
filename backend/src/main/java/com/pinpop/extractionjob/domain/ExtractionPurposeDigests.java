package com.pinpop.extractionjob.domain;

import java.security.GeneralSecurityException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Closed purpose-framed HMAC helper for V11 credentials, locators and mutations. */
public final class ExtractionPurposeDigests {

	private ExtractionPurposeDigests() {}

	public static byte[] hmac(byte[] key, String purpose, String... slots) {
		if (key == null || key.length != 32 || purpose == null) {
			throw new IllegalArgumentException("invalid extraction digest input");
		}
		String[] framed = new String[slots.length + 1];
		framed[0] = purpose;
		System.arraycopy(slots, 0, framed, 1, slots.length);
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key, "HmacSHA256"));
			return mac.doFinal(CanonicalSlotFrame.encode(java.util.Arrays.asList(framed)));
		}
		catch (GeneralSecurityException exception) {
			throw new IllegalStateException("HmacSHA256 unavailable", exception);
		}
	}
}
