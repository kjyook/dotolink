package com.pinpop.auth.domain.account;

import java.util.regex.Pattern;

/** Canonical five known Kakao referrers plus a discarded-raw-value OTHER sink. */
public enum UnlinkReferrer {
	ACCOUNT_DELETE,
	FORCED_ACCOUNT_DELETE,
	UNLINK_FROM_APPS,
	UNLINK_FROM_ADMIN,
	INCOMPLETE_SIGN_UP,
	OTHER;

	private static final Pattern FUTURE = Pattern.compile("^[A-Z][A-Z0-9_]{0,63}$");

	public static UnlinkReferrer canonicalize(String raw) {
		if (raw == null || !FUTURE.matcher(raw).matches()) {
			throw new IllegalArgumentException("invalid Kakao unlink referrer");
		}
		try {
			return valueOf(raw);
		}
		catch (IllegalArgumentException ignored) {
			return OTHER;
		}
	}
}
