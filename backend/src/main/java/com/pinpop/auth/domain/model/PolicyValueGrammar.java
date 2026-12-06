package com.pinpop.auth.domain.model;

import java.util.regex.Pattern;

/** Closed syntax shared by persisted policy evidence and login-attempt descriptors. */
public final class PolicyValueGrammar {

	private static final Pattern VERSION =
			Pattern.compile("\\A[A-Za-z0-9][A-Za-z0-9._-]{0,63}\\z");

	private static final Pattern KAKAO_TAG =
			Pattern.compile("\\A[A-Za-z0-9_-]{1,64}\\z");

	private PolicyValueGrammar() {
	}

	public static boolean isVersion(String value) {
		return value != null && VERSION.matcher(value).matches();
	}

	public static boolean isKakaoTag(String value) {
		return value != null && KAKAO_TAG.matcher(value).matches();
	}
}
