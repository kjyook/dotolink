package com.pinpop.auth.bootstrap.operations;

import java.util.LinkedHashSet;
import java.util.Set;

import org.springframework.core.env.Environment;

/** Parses and immediately discards key material, retaining only non-active PII key IDs. */
final class AuthKeyringIds {

	private AuthKeyringIds() {
	}

	static Inventory pii(Environment environment) {
		String raw = environment.getProperty("pinpop.auth.pii-keys", "");
		String active = environment.getProperty("pinpop.auth.pii-active-kid", "");
		if (!active.matches("^[a-z0-9][a-z0-9_-]{0,31}$")) {
			throw new IllegalArgumentException("invalid active PII key ID");
		}
		Set<String> keyIds = new LinkedHashSet<>();
		for (String entry : raw.split(",", -1)) {
			int separator = entry.indexOf('=');
			String keyId = separator < 1 ? "" : entry.substring(0, separator);
			if (!keyId.matches("^[a-z0-9][a-z0-9_-]{0,31}$") || !keyIds.add(keyId)) {
				throw new IllegalArgumentException("invalid PII keyring ID inventory");
			}
		}
		if (!keyIds.remove(active)) {
			throw new IllegalArgumentException("active PII key ID is absent from keyring");
		}
		return new Inventory(active, Set.copyOf(keyIds));
	}

    static Inventory apple(Environment environment) {
        String raw = environment.getProperty("pinpop.auth.apple-provider-token-keys", environment.getProperty("PINPOP_AUTH_APPLE_PROVIDER_TOKEN_KEYS", ""));
        String active = environment.getProperty("pinpop.auth.apple-provider-token-active-kid", environment.getProperty("PINPOP_AUTH_APPLE_PROVIDER_TOKEN_ACTIVE_KID", ""));
        if (raw.isEmpty() && active.isEmpty()) return new Inventory(null, Set.of());
        if (!active.matches("^[a-z0-9][a-z0-9_-]{0,31}$")) throw new IllegalArgumentException("invalid Apple key inventory");
        Set<String> keys = new LinkedHashSet<>();
        for (String entry : raw.split(",", -1)) {
            int separator = entry.indexOf('=');
            String id = separator < 1 ? "" : entry.substring(0, separator);
            if (!id.matches("^[a-z0-9][a-z0-9_-]{0,31}$") || !keys.add(id)) throw new IllegalArgumentException("invalid Apple key inventory");
        }
        if (!keys.remove(active)) throw new IllegalArgumentException("invalid Apple key inventory");
        return new Inventory(active, Set.copyOf(keys));
    }

    record Inventory(String active, Set<String> retiring) {
        Set<String> readable() {
            Set<String> ids = new LinkedHashSet<>(retiring);
            if (active != null) ids.add(active);
            return Set.copyOf(ids);
        }
    }
}
