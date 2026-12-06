package com.pinpop.savedplacecard.infrastructure.query.libraryv2;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** Feature-local parser for the existing PP-149 cursor key configuration. */
public final class SavedPlaceLibraryCursorKeyring {

	private static final Pattern KID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

	private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9_-]{43}");

	private final Map<String, SecretKey> keys;

	private final String activeKid;

	private SavedPlaceLibraryCursorKeyring(Map<String, SecretKey> keys, String activeKid) {
		this.keys = Map.copyOf(keys);
		this.activeKid = activeKid;
	}

	public static SavedPlaceLibraryCursorKeyring parse(String entries, String activeKid) {
		if (entries == null || activeKid == null || !KID.matcher(activeKid).matches()) {
			throw invalid();
		}
		String[] parts = entries.split(",", -1);
		if (parts.length < 1 || parts.length > 4) {
			throw invalid();
		}
		Map<String, SecretKey> parsed = new LinkedHashMap<>();
		for (String part : parts) {
			int separator = part.indexOf('=');
			if (separator < 1 || separator != part.lastIndexOf('=')) {
				throw invalid();
			}
			String kid = part.substring(0, separator);
			String value = part.substring(separator + 1);
			if (!KID.matcher(kid).matches() || !VALUE.matcher(value).matches()
					|| parsed.containsKey(kid)) {
				throw invalid();
			}
			byte[] decoded;
			try {
				decoded = Base64.getUrlDecoder().decode(value);
			}
			catch (IllegalArgumentException failure) {
				throw invalid();
			}
			if (decoded.length != 32
					|| !Base64.getUrlEncoder().withoutPadding().encodeToString(decoded)
							.equals(value)) {
				throw invalid();
			}
			parsed.put(kid, new SecretKeySpec(decoded, "HmacSHA256"));
		}
		if (!parsed.containsKey(activeKid)) {
			throw invalid();
		}
		return new SavedPlaceLibraryCursorKeyring(parsed, activeKid);
	}

	String activeKid() {
		return this.activeKid;
	}

	SecretKey activeKey() {
		return this.keys.get(this.activeKid);
	}

	SecretKey key(String kid) {
		return this.keys.get(kid);
	}

	int size() {
		return this.keys.size();
	}

	private static IllegalArgumentException invalid() {
		return new IllegalArgumentException("invalid saved-place query cursor keyring");
	}
}
