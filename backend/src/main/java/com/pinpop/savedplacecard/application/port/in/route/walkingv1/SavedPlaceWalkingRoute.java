package com.pinpop.savedplacecard.application.port.in.route.walkingv1;

import java.nio.charset.StandardCharsets;
import java.util.List;

public record SavedPlaceWalkingRoute(
		long distanceMeters,
		long durationSeconds,
		List<Coordinate> coordinates,
		String attributionDisplayText) {

	public static final long JAVASCRIPT_SAFE_INTEGER_MAX = 9_007_199_254_740_991L;

	public SavedPlaceWalkingRoute {
		if (distanceMeters < 0 || distanceMeters > JAVASCRIPT_SAFE_INTEGER_MAX
				|| durationSeconds < 0 || durationSeconds > JAVASCRIPT_SAFE_INTEGER_MAX) {
			throw new IllegalArgumentException("route metrics must be JavaScript-safe");
		}
		coordinates = List.copyOf(coordinates);
		if (coordinates.size() < 2) {
			throw new IllegalArgumentException("route requires at least two coordinates");
		}
		if (!safeAttribution(attributionDisplayText)) {
			throw new IllegalArgumentException("route attribution is invalid");
		}
	}

	private static boolean safeAttribution(String value) {
		if (value == null || value.isEmpty() || !ecmaTrimmed(value)
				|| value.getBytes(StandardCharsets.UTF_8).length > 256) {
			return false;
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

	public record Coordinate(double longitude, double latitude) {

		public Coordinate {
			coordinate(longitude, -180, 180, "longitude");
			coordinate(latitude, -90, 90, "latitude");
		}

		private static void coordinate(
				double value, double minimum, double maximum, String label) {
			if (!Double.isFinite(value)
					|| Double.doubleToRawLongBits(value)
							== Double.doubleToRawLongBits(-0.0d)
					|| value < minimum || value > maximum) {
				throw new IllegalArgumentException(label + " is invalid");
			}
		}
	}
}
