package com.pinpop.auth.domain.session;

import java.util.Base64;

/** Exact 128-bit client-generated refresh request identifier. */
public record RefreshRequestId(String value) {

	private static final String PREFIX = "pp_rq_v1.";

	public RefreshRequestId {
		if (value == null || !value.startsWith(PREFIX) || value.length() != PREFIX.length() + 22) {
			throw new IllegalArgumentException("invalid refresh request id");
		}
		String encoded = value.substring(PREFIX.length());
		try {
			byte[] decoded = Base64.getUrlDecoder().decode(encoded);
			if (decoded.length != 16
					|| !Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(encoded)) {
				throw new IllegalArgumentException("invalid refresh request id");
			}
		}
		catch (IllegalArgumentException failure) {
			throw new IllegalArgumentException("invalid refresh request id", failure);
		}
	}
}
