package com.pinpop.savedplacecard.bootstrap.route.walkingv1;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.springframework.core.env.Environment;

/** Fail-closed source settings; readiness is never projected to a client preflight. */
public final class SavedPlaceWalkingRouteSettings {

	private static final String DISABLE_RETRY_CONNECT =
			"jdk.httpclient.disableRetryConnect";
	private static final String REDIRECT_RETRY_LIMIT =
			"jdk.httpclient.redirects.retrylimit";

	private final boolean ready;
	private final String key;
	private final String attribution;
	private final Duration deadline;
	private final int requestBodyMaxBytes;
	private final int successBodyMaxBytes;
	private final int providerBodyMaxBytes;
	private final int geometryCoordinateMax;
	private final int principalHourlyLimit;
	private final int principalActiveLimit;
	private final int principalCapacity;

	private SavedPlaceWalkingRouteSettings(
			boolean ready,
			String key,
			String attribution,
			Duration deadline,
			int requestBodyMaxBytes,
			int successBodyMaxBytes,
			int providerBodyMaxBytes,
			int geometryCoordinateMax,
			int principalHourlyLimit,
			int principalActiveLimit,
			int principalCapacity) {
		this.ready = ready;
		this.key = key;
		this.attribution = attribution;
		this.deadline = deadline;
		this.requestBodyMaxBytes = requestBodyMaxBytes;
		this.successBodyMaxBytes = successBodyMaxBytes;
		this.providerBodyMaxBytes = providerBodyMaxBytes;
		this.geometryCoordinateMax = geometryCoordinateMax;
		this.principalHourlyLimit = principalHourlyLimit;
		this.principalActiveLimit = principalActiveLimit;
		this.principalCapacity = principalCapacity;
	}

	public static SavedPlaceWalkingRouteSettings from(Environment environment) {
		return from(environment, Boolean.getBoolean(DISABLE_RETRY_CONNECT),
				Integer.getInteger(REDIRECT_RETRY_LIMIT, -1));
	}

	static SavedPlaceWalkingRouteSettings from(
			Environment environment, boolean automaticConnectionRetryDisabled) {
		return from(environment, automaticConnectionRetryDisabled, 1);
	}

	static SavedPlaceWalkingRouteSettings from(
			Environment environment,
			boolean automaticConnectionRetryDisabled,
			int retryAttemptLimit) {
		String enabled = environment.getProperty(
				"pinpop.saved-place-walking-route.enabled", "false");
		String key = environment.getProperty(
				"pinpop.saved-place-walking-route.kakao-maps.rest-api-key", "");
		String attribution = environment.getProperty(
				"pinpop.saved-place-walking-route.attribution-display-text", "");
		Duration deadline = duration(environment,
				"pinpop.saved-place-walking-route.request-deadline", Duration.ofSeconds(10));
		int requestCap = integer(environment,
				"pinpop.saved-place-walking-route.request-body-max-bytes", 512);
		int successCap = integer(environment,
				"pinpop.saved-place-walking-route.success-body-max-bytes", 1_048_576);
		int providerCap = integer(environment,
				"pinpop.saved-place-walking-route.provider-body-max-bytes", 1_048_576);
		int geometryCap = integer(environment,
				"pinpop.saved-place-walking-route.geometry-coordinate-max", 20_000);
		int principalHourly = integer(environment,
				"pinpop.saved-place-walking-route.principal-hourly-limit", 10);
		int principalActive = integer(environment,
				"pinpop.saved-place-walking-route.principal-active-limit", 1);
		int principalCapacity = integer(environment,
				"pinpop.saved-place-walking-route.principal-capacity", 10_000);
		boolean safe = "true".equals(enabled)
				&& safeKey(key) && safeAttribution(attribution)
				&& automaticConnectionRetryDisabled && retryAttemptLimit == 1
				&& validDeadline(deadline)
				&& within(requestCap, 1, 65_536)
				&& within(successCap, 256, 2_097_152)
				&& within(providerCap, 256, 2_097_152)
				&& within(geometryCap, 2, 20_000)
				&& within(principalHourly, 1, 100_000)
				&& within(principalActive, 1, 100)
				&& within(principalCapacity, 1, 1_000_000);
		if (!"true".equals(enabled) && !"false".equals(enabled)) {
			safe = false;
		}
		return new SavedPlaceWalkingRouteSettings(
				safe, safeKey(key) ? key : "", safeAttribution(attribution) ? attribution : "",
				validDeadline(deadline) ? deadline : Duration.ofSeconds(10),
				within(requestCap, 1, 65_536) ? requestCap : 512,
				within(successCap, 256, 2_097_152) ? successCap : 1_048_576,
				within(providerCap, 256, 2_097_152) ? providerCap : 1_048_576,
				within(geometryCap, 2, 20_000) ? geometryCap : 20_000,
				within(principalHourly, 1, 100_000) ? principalHourly : 10,
				within(principalActive, 1, 100) ? principalActive : 1,
				within(principalCapacity, 1, 1_000_000) ? principalCapacity : 10_000);
	}

	public boolean ready() { return this.ready; }
	public String key() { return this.key; }
	public String attribution() { return this.attribution; }
	public Duration deadline() { return this.deadline; }
	public int requestBodyMaxBytes() { return this.requestBodyMaxBytes; }
	public int successBodyMaxBytes() { return this.successBodyMaxBytes; }
	public int providerBodyMaxBytes() { return this.providerBodyMaxBytes; }
	public int geometryCoordinateMax() { return this.geometryCoordinateMax; }
	public int principalHourlyLimit() { return this.principalHourlyLimit; }
	public int principalActiveLimit() { return this.principalActiveLimit; }
	public int principalCapacity() { return this.principalCapacity; }

	private static int integer(Environment environment, String key, int fallback) {
		try {
			return environment.getProperty(key, Integer.class, fallback);
		}
		catch (RuntimeException invalid) {
			return -1;
		}
	}

	private static Duration duration(
			Environment environment, String key, Duration fallback) {
		try {
			return environment.getProperty(key, Duration.class, fallback);
		}
		catch (RuntimeException invalid) {
			return Duration.ZERO;
		}
	}

	private static boolean safeKey(String value) {
		return value != null && !value.isEmpty() && value.equals(value.trim())
				&& value.length() <= 512
				&& value.chars().allMatch(character -> character >= 0x21 && character <= 0x7e);
	}

	private static boolean safeAttribution(String value) {
		if (value == null || value.isEmpty() || !ecmaTrimmed(value)
				|| value.getBytes(StandardCharsets.UTF_8).length > 256) {
			return false;
		}
		for (int index = 0; index < value.length(); index++) {
			if (Character.isSurrogate(value.charAt(index))) {
				if (!Character.isHighSurrogate(value.charAt(index))
						|| index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(++index))) {
					return false;
				}
			}
		}
		return value.codePoints().noneMatch(codePoint -> codePoint <= 0x1f
				|| codePoint >= 0x7f && codePoint <= 0x9f
				|| codePoint == 0x2028 || codePoint == 0x2029);
	}

	private static boolean ecmaTrimmed(String value) {
		return !ecmaWhitespace(value.codePointAt(0))
				&& !ecmaWhitespace(value.codePointBefore(value.length()));
	}

	private static boolean ecmaWhitespace(int codePoint) {
		return codePoint >= 0x0009 && codePoint <= 0x000d
				|| codePoint == 0x0020 || codePoint == 0x00a0 || codePoint == 0x1680
				|| codePoint >= 0x2000 && codePoint <= 0x200a
				|| codePoint == 0x2028 || codePoint == 0x2029 || codePoint == 0x202f
				|| codePoint == 0x205f || codePoint == 0x3000 || codePoint == 0xfeff;
	}

	private static boolean validDeadline(Duration duration) {
		return duration != null && !duration.isNegative() && !duration.isZero()
				&& duration.compareTo(Duration.ofMinutes(1)) <= 0;
	}

	private static boolean within(int value, int minimum, int maximum) {
		return value >= minimum && value <= maximum;
	}
}
