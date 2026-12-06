package com.pinpop.placeenrichment.domain.persistence;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Validates the exact, already-canonical {@code place-enrichment-citation-url.v1} output. */
final class CitationUrlValidator {

	private static final Set<String> EXACT_DENIED_HOSTS = Set.of(
			"localhost", "localhost.localdomain", "metadata",
			"metadata.google.internal", "instance-data");

	private static final List<String> DENIED_SUFFIXES = List.of(
			".localhost", ".local", ".internal", ".home", ".lan", ".test",
			".example", ".invalid");

	private CitationUrlValidator() {
	}

	static void validate(String value) {
		require(value.getBytes(StandardCharsets.UTF_8).length <= 2_048,
				"citation URL exceeds its persistence bound");
		require(value.chars().noneMatch(character -> character <= 0x20 || character == 0x7f),
				"citation URL contains ASCII whitespace or control");
		require(value.indexOf('\\') < 0, "citation URL contains a backslash");
		URI uri;
		try {
			uri = new URI(value);
		}
		catch (URISyntaxException exception) {
			throw new IllegalArgumentException("citation URL is not an absolute RFC 3986 URI", exception);
		}
		require(uri.isAbsolute() && uri.getRawUserInfo() == null && uri.getRawFragment() == null,
				"citation URL contains forbidden authority or fragment bytes");
		require(value.equals(uri.toASCIIString()), "citation URL must contain canonical ASCII bytes");
		String scheme = uri.getScheme();
		require("http".equals(scheme) || "https".equals(scheme),
				"citation URL scheme must be canonical http or https");
		String rawAuthority = uri.getRawAuthority();
		require(rawAuthority != null && !rawAuthority.isEmpty(), "citation URL requires a host");
		Authority authority = authority(rawAuthority);
		require(authority.port() == -1 || authority.port() >= 1 && authority.port() <= 65_535,
				"citation URL port is outside its bound");
		require(!("http".equals(scheme) && authority.port() == 80)
				&& !("https".equals(scheme) && authority.port() == 443),
				"citation URL must omit its default port");
		if (authority.ipv6()) {
			validateIpv6(authority.host());
		}
		else {
			validateDnsOrIpv4(authority.host());
		}

		String rawPath = uri.getRawPath();
		require(rawPath != null && rawPath.startsWith("/") && !rawPath.isEmpty(),
				"citation URL requires a canonical absolute path");
		for (String segment : rawPath.split("/", -1)) {
			require(!segment.equals(".") && !segment.equals(".."),
					"citation URL path contains a dot segment");
		}
		require(rawPath.equals(uri.normalize().getRawPath()),
				"citation URL path contains a dot segment");
		validatePercentEncoding(rawPath);
		String rawQuery = uri.getRawQuery();
		require(rawQuery == null || !rawQuery.isEmpty(),
				"citation URL must omit an empty query");
		if (rawQuery != null) {
			validatePercentEncoding(rawQuery);
		}
	}

	private static Authority authority(String rawAuthority) {
		if (rawAuthority.startsWith("[")) {
			int end = rawAuthority.indexOf(']');
			require(end > 1, "citation URL has an invalid IPv6 authority");
			String remainder = rawAuthority.substring(end + 1);
			int port = remainder.isEmpty() ? -1 : parsePort(remainder);
			return new Authority(rawAuthority.substring(1, end), port, true);
		}
		int separator = rawAuthority.lastIndexOf(':');
		String host = separator < 0 ? rawAuthority : rawAuthority.substring(0, separator);
		int port = separator < 0 ? -1 : parsePort(rawAuthority.substring(separator));
		return new Authority(host, port, false);
	}

	private static int parsePort(String value) {
		require(value.matches(":[1-9][0-9]{0,4}"), "citation URL has a noncanonical port");
		return Integer.parseInt(value.substring(1));
	}

	private static void validateDnsOrIpv4(String host) {
		require(!host.isEmpty() && host.equals(host.toLowerCase(Locale.ROOT))
				&& !host.endsWith("."), "citation host is not canonical lowercase DNS");
		if (host.chars().allMatch(character -> character == '.' || Character.isDigit(character))) {
			validateIpv4(host);
			return;
		}
		require(!host.matches("(?i)(?:(?:0x[0-9a-f]+|[0-9]+)\\.)*(?:0x[0-9a-f]+|[0-9]+)"),
				"citation URL contains an ambiguous numeric host");
		require(host.getBytes(StandardCharsets.US_ASCII).length <= 253,
				"citation DNS host exceeds 253 bytes");
		String[] labels = host.split("\\.", -1);
		for (String label : labels) {
			require(!label.isEmpty() && label.getBytes(StandardCharsets.US_ASCII).length <= 63,
					"citation DNS label is outside its bound");
			try {
				require(IDN.toASCII(label, IDN.USE_STD3_ASCII_RULES).equals(label),
						"citation DNS label is not canonical IDNA ASCII");
			}
			catch (IllegalArgumentException exception) {
				throw new IllegalArgumentException("citation DNS label is invalid", exception);
			}
		}
		require(!EXACT_DENIED_HOSTS.contains(host)
				&& DENIED_SUFFIXES.stream().noneMatch(host::endsWith),
				"citation URL uses a denied local hostname");
	}

	private static void validateIpv4(String host) {
		String[] parts = host.split("\\.", -1);
		require(parts.length == 4, "citation URL requires dotted-quad IPv4");
		int[] address = new int[4];
		for (int index = 0; index < parts.length; index++) {
			require(parts[index].matches("0|[1-9][0-9]{0,2}"),
					"citation IPv4 octet is not canonical decimal");
			address[index] = Integer.parseInt(parts[index]);
			require(address[index] <= 255, "citation IPv4 octet exceeds 255");
		}
		long numeric = ((long) address[0] << 24) | ((long) address[1] << 16)
				| ((long) address[2] << 8) | address[3];
		require(!inIpv4(numeric, 0x00000000L, 8) && !inIpv4(numeric, 0x0a000000L, 8)
				&& !inIpv4(numeric, 0x64400000L, 10) && !inIpv4(numeric, 0x7f000000L, 8)
				&& !inIpv4(numeric, 0xa9fe0000L, 16) && !inIpv4(numeric, 0xac100000L, 12)
				&& !inIpv4(numeric, 0xc0000000L, 24) && !inIpv4(numeric, 0xc0000200L, 24)
				&& !inIpv4(numeric, 0xc0a80000L, 16) && !inIpv4(numeric, 0xc6120000L, 15)
				&& !inIpv4(numeric, 0xc6336400L, 24) && !inIpv4(numeric, 0xcb007100L, 24)
				&& !inIpv4(numeric, 0xe0000000L, 4) && !inIpv4(numeric, 0xf0000000L, 4),
				"citation URL uses a denied IPv4 range");
	}

	private static boolean inIpv4(long address, long network, int prefix) {
		long mask = prefix == 0 ? 0 : 0xffffffffL << (32 - prefix) & 0xffffffffL;
		return (address & mask) == network;
	}

	private static void validateIpv6(String host) {
		require(host.equals(host.toLowerCase(Locale.ROOT)) && host.indexOf('.') < 0
				&& host.indexOf('%') < 0, "citation IPv6 literal is not canonical");
		int[] groups = parseIpv6(host);
		require(host.equals(formatIpv6(groups)), "citation IPv6 literal is not RFC 5952 canonical");
		boolean allZero = true;
		for (int group : groups) {
			allZero &= group == 0;
		}
		require(!allZero && !(groups[0] == 0 && groups[1] == 0 && groups[2] == 0
				&& groups[3] == 0 && groups[4] == 0 && groups[5] == 0
				&& groups[6] == 0 && groups[7] == 1), "citation URL uses a denied IPv6 host");
		require(!(groups[0] == 0 && groups[1] == 0 && groups[2] == 0 && groups[3] == 0
				&& groups[4] == 0 && groups[5] == 0xffff), "citation URL uses mapped IPv6");
		require(!(groups[0] == 0x0100 && groups[1] == 0 && groups[2] == 0 && groups[3] == 0),
				"citation URL uses discard IPv6");
		require(!(groups[0] == 0x2001 && groups[1] == 0x0002 && groups[2] == 0),
				"citation URL uses benchmark IPv6");
		require(!(groups[0] == 0x2001 && groups[1] == 0x0db8),
				"citation URL uses documentation IPv6");
		require((groups[0] & 0xfe00) != 0xfc00 && (groups[0] & 0xffc0) != 0xfe80
				&& (groups[0] & 0xff00) != 0xff00, "citation URL uses nonpublic IPv6");
	}

	private static int[] parseIpv6(String value) {
		require(value.indexOf("::") == value.lastIndexOf("::"),
				"citation IPv6 has multiple compression markers");
		String[] sides = value.split("::", -1);
		List<Integer> left = parseGroups(sides[0]);
		List<Integer> right = sides.length == 1 ? List.of() : parseGroups(sides[1]);
		int missing = 8 - left.size() - right.size();
		require((sides.length == 1 && missing == 0) || (sides.length == 2 && missing >= 1),
				"citation IPv6 has the wrong group count");
		int[] result = new int[8];
		int index = 0;
		for (int group : left) {
			result[index++] = group;
		}
		index += missing;
		for (int group : right) {
			result[index++] = group;
		}
		return result;
	}

	private static List<Integer> parseGroups(String value) {
		if (value.isEmpty()) {
			return List.of();
		}
		List<Integer> result = new ArrayList<>();
		for (String group : value.split(":", -1)) {
			require(group.matches("[0-9a-f]{1,4}"), "citation IPv6 group is invalid");
			result.add(Integer.parseInt(group, 16));
		}
		return result;
	}

	private static String formatIpv6(int[] groups) {
		int bestStart = -1;
		int bestLength = 1;
		for (int start = 0; start < groups.length;) {
			if (groups[start] != 0) {
				start++;
				continue;
			}
			int end = start;
			while (end < groups.length && groups[end] == 0) {
				end++;
			}
			if (end - start > bestLength) {
				bestStart = start;
				bestLength = end - start;
			}
			start = end;
		}
		StringBuilder result = new StringBuilder();
		for (int index = 0; index < groups.length; index++) {
			if (index == bestStart) {
				result.append("::");
				index += bestLength - 1;
				continue;
			}
			if (!result.isEmpty() && result.charAt(result.length() - 1) != ':') {
				result.append(':');
			}
			result.append(Integer.toHexString(groups[index]));
		}
		return result.toString();
	}

	private static void validatePercentEncoding(String value) {
		for (int index = 0; index < value.length(); index++) {
			char current = value.charAt(index);
			require(current >= 0x21 && current <= 0x7e && current != '[' && current != ']'
					&& current != '{' && current != '}',
					"citation URL path/query contains a noncanonical character");
			if (current != '%') {
				continue;
			}
			require(index + 2 < value.length() && isUpperHex(value.charAt(index + 1))
					&& isUpperHex(value.charAt(index + 2)),
					"citation URL percent triplet is not uppercase hexadecimal");
			int decoded = Integer.parseInt(value.substring(index + 1, index + 3), 16);
			require(!isUnreserved(decoded),
					"citation URL percent-encodes an unreserved ASCII character");
			index += 2;
		}
	}

	private static boolean isUpperHex(char value) {
		return value >= '0' && value <= '9' || value >= 'A' && value <= 'F';
	}

	private static boolean isUnreserved(int value) {
		return value >= 'a' && value <= 'z' || value >= 'A' && value <= 'Z'
				|| value >= '0' && value <= '9' || value == '-' || value == '.'
				|| value == '_' || value == '~';
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}

	private record Authority(String host, int port, boolean ipv6) {
	}
}
