package com.pinpop.placeenrichment.domain.research;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Exact {@code place-enrichment-citation-url.v1} syntax and local-target policy. */
public final class CitationUrlCanonicalizer {

	private static final String HEX = "0123456789ABCDEF";

	private static final Set<String> DENIED_HOSTS = Set.of(
			"localhost", "localhost.localdomain", "metadata",
			"metadata.google.internal", "instance-data");

	private static final List<String> DENIED_SUFFIXES = List.of(
			".localhost", ".local", ".internal", ".home", ".lan", ".test",
			".example", ".invalid");

	private CitationUrlCanonicalizer() {
	}

	public static CanonicalUrl canonicalize(String input) {
		require(input != null && !input.isEmpty(), "citation URL must be present");
		require(input.codePoints().noneMatch(codePoint -> codePoint <= 0x20 || codePoint == 0x7f),
				"citation URL contains ASCII whitespace or control");
		require(input.indexOf('\\') < 0, "citation URL contains a backslash");
		URI uri;
		try {
			uri = new URI(input);
		}
		catch (URISyntaxException exception) {
			throw new IllegalArgumentException("citation URL is not an RFC 3986 URI", exception);
		}
		require(uri.isAbsolute() && uri.getRawAuthority() != null,
				"citation URL must be absolute");
		require(uri.getRawUserInfo() == null, "citation URL must not contain userinfo");

		String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
		require("http".equals(scheme) || "https".equals(scheme),
				"citation URL scheme must be http or https");
		Authority authority = authority(uri.getRawAuthority());
		String host = authority.ipv6()
				? canonicalIpv6(authority.host()) : canonicalDnsOrIpv4(authority.host());
		int port = authority.port();
		require(port == -1 || port >= 1 && port <= 65_535,
				"citation URL port is outside its bound");
		if (("http".equals(scheme) && port == 80)
				|| ("https".equals(scheme) && port == 443)) {
			port = -1;
		}

		String path = normalizeComponent(uri.getRawPath(), true);
		path = removeDotSegments(path.isEmpty() ? "/" : path);
		String query = uri.getRawQuery();
		query = query == null || query.isEmpty() ? null : normalizeComponent(query, false);
		String displayHost = authority.ipv6() ? "[" + host + "]" : host;
		String output = scheme + "://" + displayHost + (port == -1 ? "" : ":" + port)
				+ path + (query == null ? "" : "?" + query);
		require(output.getBytes(StandardCharsets.UTF_8).length <= 2_048,
				"citation URL exceeds 2,048 bytes");
		return new CanonicalUrl(output, host);
	}

	public record CanonicalUrl(String value, String host) {
	}

	private static Authority authority(String rawAuthority) {
		require(rawAuthority.indexOf('@') < 0 && rawAuthority.indexOf('%') < 0,
				"citation authority contains forbidden bytes");
		if (rawAuthority.startsWith("[")) {
			int end = rawAuthority.indexOf(']');
			require(end > 1 && rawAuthority.indexOf('[', 1) < 0,
					"citation URL has an invalid IPv6 authority");
			String remainder = rawAuthority.substring(end + 1);
			return new Authority(rawAuthority.substring(1, end), parsePort(remainder), true);
		}
		require(rawAuthority.indexOf('[') < 0 && rawAuthority.indexOf(']') < 0,
				"citation URL has an invalid authority");
		int colon = rawAuthority.lastIndexOf(':');
		String host = colon < 0 ? rawAuthority : rawAuthority.substring(0, colon);
		String remainder = colon < 0 ? "" : rawAuthority.substring(colon);
		require(host.indexOf(':') < 0, "IPv6 citation hosts must be bracketed");
		return new Authority(host, parsePort(remainder), false);
	}

	private static int parsePort(String remainder) {
		if (remainder.isEmpty()) {
			return -1;
		}
		require(remainder.matches(":[1-9][0-9]{0,4}"),
				"citation URL contains a noncanonical port");
		return Integer.parseInt(remainder.substring(1));
	}

	private static String canonicalDnsOrIpv4(String rawHost) {
		require(!rawHost.isEmpty() && rawHost.indexOf('%') < 0,
				"citation DNS host must be present and unescaped");
		String host = rawHost;
		if (host.endsWith(".")) {
			host = host.substring(0, host.length() - 1);
		}
		require(!host.isEmpty() && !host.endsWith("."),
				"citation DNS host has repeated terminal dots");
		if (host.chars().allMatch(character -> character == '.' || Character.isDigit(character))) {
			validateIpv4(host);
			return host;
		}
		require(!host.matches("(?i)(?:(?:0x[0-9a-f]+|[0-9]+)\\.)*(?:0x[0-9a-f]+|[0-9]+)"),
				"citation URL contains an ambiguous numeric host");
		List<String> labels = new ArrayList<>();
		for (String label : host.split("\\.", -1)) {
			require(!label.isEmpty(), "citation DNS host contains an empty label");
			try {
				String ascii = IDN.toASCII(label, IDN.USE_STD3_ASCII_RULES)
						.toLowerCase(Locale.ROOT);
				require(!ascii.isEmpty() && ascii.length() <= 63 && ascii.indexOf('.') < 0,
						"citation DNS label is outside its bound");
				labels.add(ascii);
			}
			catch (IllegalArgumentException exception) {
				throw new IllegalArgumentException("citation DNS label is invalid", exception);
			}
		}
		String canonical = String.join(".", labels);
		require(canonical.getBytes(StandardCharsets.US_ASCII).length <= 253,
				"citation DNS host exceeds 253 bytes");
		if (canonical.chars()
				.allMatch(character -> character == '.' || Character.isDigit(character))) {
			validateIpv4(canonical);
			return canonical;
		}
		require(!canonical.matches(
				"(?i)(?:(?:0x[0-9a-f]+|[0-9]+)\\.)*(?:0x[0-9a-f]+|[0-9]+)"),
				"citation URL contains an ambiguous numeric host");
		require(!DENIED_HOSTS.contains(canonical)
				&& DENIED_SUFFIXES.stream().noneMatch(canonical::endsWith),
				"citation URL uses a denied local hostname");
		return canonical;
	}

	private static void validateIpv4(String host) {
		String[] parts = host.split("\\.", -1);
		require(parts.length == 4, "citation URL requires dotted-quad IPv4");
		long address = 0;
		for (String part : parts) {
			require(part.matches("0|[1-9][0-9]{0,2}"),
					"citation IPv4 octet is not canonical decimal");
			int value = Integer.parseInt(part);
			require(value <= 255, "citation IPv4 octet exceeds 255");
			address = address << 8 | value;
		}
		require(!inIpv4(address, 0x00000000L, 8) && !inIpv4(address, 0x0a000000L, 8)
				&& !inIpv4(address, 0x64400000L, 10) && !inIpv4(address, 0x7f000000L, 8)
				&& !inIpv4(address, 0xa9fe0000L, 16) && !inIpv4(address, 0xac100000L, 12)
				&& !inIpv4(address, 0xc0000000L, 24) && !inIpv4(address, 0xc0000200L, 24)
				&& !inIpv4(address, 0xc0a80000L, 16) && !inIpv4(address, 0xc6120000L, 15)
				&& !inIpv4(address, 0xc6336400L, 24) && !inIpv4(address, 0xcb007100L, 24)
				&& !inIpv4(address, 0xe0000000L, 4) && !inIpv4(address, 0xf0000000L, 4),
				"citation URL uses a denied IPv4 range");
	}

	private static boolean inIpv4(long address, long network, int prefix) {
		long mask = 0xffffffffL << (32 - prefix) & 0xffffffffL;
		return (address & mask) == network;
	}

	private static String canonicalIpv6(String rawHost) {
		require(rawHost.indexOf('%') < 0 && rawHost.indexOf('.') < 0,
				"citation IPv6 cannot contain a zone or embedded IPv4");
		int[] groups = parseIpv6(rawHost.toLowerCase(Locale.ROOT));
		boolean zero = true;
		for (int group : groups) {
			zero &= group == 0;
		}
		require(!zero && !(groups[0] == 0 && groups[1] == 0 && groups[2] == 0
				&& groups[3] == 0 && groups[4] == 0 && groups[5] == 0
				&& groups[6] == 0 && groups[7] == 1),
				"citation URL uses unspecified or loopback IPv6");
		require(!(groups[0] == 0 && groups[1] == 0 && groups[2] == 0 && groups[3] == 0
				&& groups[4] == 0 && groups[5] == 0xffff),
				"citation URL uses mapped IPv6");
		require(!(groups[0] == 0x0100 && groups[1] == 0 && groups[2] == 0
				&& groups[3] == 0), "citation URL uses discard IPv6");
		require(!(groups[0] == 0x2001 && groups[1] == 0x0002 && groups[2] == 0),
				"citation URL uses benchmark IPv6");
		require(!(groups[0] == 0x2001 && groups[1] == 0x0db8),
				"citation URL uses documentation IPv6");
		require((groups[0] & 0xfe00) != 0xfc00 && (groups[0] & 0xffc0) != 0xfe80
				&& (groups[0] & 0xff00) != 0xff00,
				"citation URL uses nonpublic IPv6");
		return formatIpv6(groups);
	}

	private static int[] parseIpv6(String value) {
		require(value.indexOf("::") == value.lastIndexOf("::"),
				"citation IPv6 has multiple compression markers");
		String[] sides = value.split("::", -1);
		require(sides.length <= 2, "citation IPv6 is invalid");
		List<Integer> left = parseGroups(sides[0]);
		List<Integer> right = sides.length == 1 ? List.of() : parseGroups(sides[1]);
		int missing = 8 - left.size() - right.size();
		require((sides.length == 1 && missing == 0) || (sides.length == 2 && missing >= 1),
				"citation IPv6 has the wrong group count");
		int[] groups = new int[8];
		int index = 0;
		for (int group : left) {
			groups[index++] = group;
		}
		index += missing;
		for (int group : right) {
			groups[index++] = group;
		}
		return groups;
	}

	private static List<Integer> parseGroups(String value) {
		if (value.isEmpty()) {
			return List.of();
		}
		List<Integer> groups = new ArrayList<>();
		for (String group : value.split(":", -1)) {
			require(group.matches("[0-9a-fA-F]{1,4}"), "citation IPv6 group is invalid");
			groups.add(Integer.parseInt(group, 16));
		}
		return groups;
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
		StringBuilder output = new StringBuilder();
		for (int index = 0; index < groups.length; index++) {
			if (index == bestStart) {
				output.append("::");
				index += bestLength - 1;
				continue;
			}
			if (!output.isEmpty() && output.charAt(output.length() - 1) != ':') {
				output.append(':');
			}
			output.append(Integer.toHexString(groups[index]));
		}
		return output.toString();
	}

	private static String normalizeComponent(String raw, boolean path) {
		if (raw == null || raw.isEmpty()) {
			return "";
		}
		StringBuilder output = new StringBuilder();
		for (int index = 0; index < raw.length();) {
			char current = raw.charAt(index);
			if (current == '%') {
				require(index + 2 < raw.length() && hex(raw.charAt(index + 1)) >= 0
						&& hex(raw.charAt(index + 2)) >= 0,
						"citation URL contains invalid percent encoding");
				int octet = hex(raw.charAt(index + 1)) * 16 + hex(raw.charAt(index + 2));
				if (unreserved(octet)) {
					output.append((char) octet);
				}
				else {
					appendPercent(output, octet);
				}
				index += 3;
				continue;
			}
			int codePoint = raw.codePointAt(index);
			if (codePoint <= 0x7f) {
				output.append((char) codePoint);
			}
			else {
				byte[] bytes = new String(Character.toChars(codePoint))
						.getBytes(StandardCharsets.UTF_8);
				for (byte value : bytes) {
					appendPercent(output, value & 0xff);
				}
			}
			index += Character.charCount(codePoint);
		}
		if (path) {
			require(output.isEmpty() || output.charAt(0) == '/',
					"citation URL path must be absolute");
		}
		return output.toString();
	}

	private static String removeDotSegments(String path) {
		boolean leading = path.startsWith("/");
		boolean trailing = path.endsWith("/") || path.endsWith("/.") || path.endsWith("/..");
		List<String> output = new ArrayList<>();
		for (String segment : path.split("/", -1)) {
			if (segment.equals(".")) {
				continue;
			}
			if (segment.equals("..")) {
				if (output.size() > 1) {
					output.remove(output.size() - 1);
				}
				continue;
			}
			output.add(segment);
		}
		String result = String.join("/", output);
		if (leading && !result.startsWith("/")) {
			result = "/" + result;
		}
		if (trailing && !result.endsWith("/")) {
			result += "/";
		}
		return result.isEmpty() ? "/" : result;
	}

	private static boolean unreserved(int octet) {
		return octet >= 'A' && octet <= 'Z' || octet >= 'a' && octet <= 'z'
				|| octet >= '0' && octet <= '9' || octet == '-' || octet == '.'
				|| octet == '_' || octet == '~';
	}

	private static void appendPercent(StringBuilder output, int octet) {
		output.append('%').append(HEX.charAt(octet >>> 4)).append(HEX.charAt(octet & 15));
	}

	private static int hex(char value) {
		if (value >= '0' && value <= '9') {
			return value - '0';
		}
		if (value >= 'A' && value <= 'F') {
			return value - 'A' + 10;
		}
		if (value >= 'a' && value <= 'f') {
			return value - 'a' + 10;
		}
		return -1;
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}

	private record Authority(String host, int port, boolean ipv6) {
	}
}
