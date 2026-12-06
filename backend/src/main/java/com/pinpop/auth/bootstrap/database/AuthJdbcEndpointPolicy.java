package com.pinpop.auth.bootstrap.database;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.core.env.Environment;

/**
 * Decides whether the configured endpoint may be used at all, and on what transport, before a
 * connection is ever attempted.
 *
 * <p>Every rejection here happens while the DataSource bean is being built, which is before the
 * listener is ready and before the driver is handed anything. A malformed endpoint therefore fails
 * the boot rather than failing the first request.
 *
 * <p>The URL must be the exact queryless form. That single rule is what keeps schema selection and
 * transport out of the URL: {@code currentSchema}, {@code search_path} and the {@code ssl}/
 * {@code sslmode} parameters are all query parameters, and the pattern anchors immediately after
 * the database name so none of them can appear. Schema selection belongs to the role's
 * database-scoped search path, and transport is applied below as a driver property.
 *
 * <p>No rejection message repeats the configured value. The URL names a private endpoint and sits
 * next to the credential, so the message states the required shape instead.
 */
final class AuthJdbcEndpointPolicy {

	private static final Pattern URL_PATTERN = Pattern.compile(
			"^jdbc:postgresql://(?<host>\\[[0-9A-Fa-f:.]{2,45}]|[A-Za-z0-9._-]+):(?<port>[0-9]{1,5})/pinpop$");

	private static final Pattern ALL_DIGITS_AND_DOTS = Pattern.compile("^[0-9.]+$");

	private static final Pattern IPV6_GROUP = Pattern.compile("^[0-9A-Fa-f]{1,4}$");

	private static final String LOCAL_COMPOSE_PROFILE = "local-compose";

	private static final String LOCAL_COMPOSE_URL = "jdbc:postgresql://postgres:5432/pinpop";

	private static final String LOCAL_COMPOSE_USERNAME = "pinpop_auth_runtime";

	private AuthJdbcEndpointPolicy() {
	}

	/**
	 * The outcome of validation. {@code requiresTls} is the transport the DataSource must then
	 * configure through driver properties.
	 */
	record Decision(boolean requiresTls) {
	}

	static Decision validate(AuthDatabaseProperties properties, Environment environment) {
		String url = properties.getJdbcUrl();
		requireNonBlank(url, "pinpop.auth.db.jdbc-url");
		requireNonBlank(properties.getUsername(), "pinpop.auth.db.username");
		requireNonBlank(properties.getPassword(), "pinpop.auth.db.password");

		Matcher matcher = URL_PATTERN.matcher(url);
		if (!matcher.matches()) {
			throw new IllegalStateException(
					"pinpop.auth.db.jdbc-url must be the exact queryless form "
							+ "jdbc:postgresql://host:port/pinpop with no query parameter, no embedded "
							+ "credential and no other database name");
		}
		requireCanonicalPort(matcher.group("port"));
		requireHostLiteral(matcher.group("host"));

		boolean localComposeProfile = environment.matchesProfiles(LOCAL_COMPOSE_PROFILE);
		if (localComposeProfile) {
			// The profile is the deployment's claim that this is the local Compose graph, so the
			// endpoint and the role it names are pinned rather than merely permitted. A profile
			// that is on while either half differs is a misconfiguration, not a looser rule.
			if (!LOCAL_COMPOSE_URL.equals(url) || !LOCAL_COMPOSE_USERNAME.equals(properties.getUsername())) {
				throw new IllegalStateException(
						"the " + LOCAL_COMPOSE_PROFILE + " profile permits only the exact local Compose "
								+ "database endpoint and runtime role");
			}
			return new Decision(false);
		}

		// Loopback cannot be reached from off the host, so plaintext there exposes nothing beyond
		// the process itself. That is the only other place the transport may be omitted.
		if (isLoopback(matcher.group("host"))) {
			return new Decision(false);
		}

		return new Decision(true);
	}

	private static void requireNonBlank(String value, String key) {
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(key + " must be configured with a non-blank value");
		}
	}

	private static void requireCanonicalPort(String port) {
		int parsed = Integer.parseInt(port);
		if (parsed < 1 || parsed > 65535 || !port.equals(Integer.toString(parsed))) {
			throw new IllegalStateException(
					"pinpop.auth.db.jdbc-url must carry a canonical decimal port between 1 and 65535");
		}
	}

	/**
	 * Rejects a host that no resolver could ever answer for.
	 *
	 * <p>The shape pattern above only says which characters may appear. It cannot tell
	 * {@code 999.999.999.999} or {@code [:::]} from a real address, and the loopback test below
	 * reads those as merely "not loopback", which quietly promotes a typo to a remote endpoint and
	 * hands it to the driver. The contract wants a configuration mistake to be refused before any
	 * connection is attempted, so the syntax is decided here.
	 *
	 * <p>This is a question of whether the text can be a host at all, not of whether it is written
	 * canonically. Normalization of an endpoint that resolves belongs to whoever deploys it.
	 */
	private static void requireHostLiteral(String host) {
		boolean valid;
		if (host.startsWith("[")) {
			valid = isIpv6Literal(host.substring(1, host.length() - 1));
		}
		else if (ALL_DIGITS_AND_DOTS.matcher(host).matches()) {
			// Every label numeric means this is meant as an address, so it has to be one.
			valid = isDottedQuad(host);
		}
		else {
			valid = isDnsName(host);
		}
		if (!valid) {
			throw new IllegalStateException(
					"pinpop.auth.db.jdbc-url must name a host that is a DNS name, a dotted-quad IPv4"
							+ " address or a bracketed IPv6 address");
		}
	}

	private static boolean isIpv6Literal(String text) {
		int compression = text.indexOf("::");
		if (compression < 0) {
			return countGroups(text) == 8;
		}
		if (text.indexOf("::", compression + 1) >= 0) {
			// A second run of colons has no defined expansion, so [:::] and friends are not
			// addresses that were written carelessly; they are not addresses.
			return false;
		}
		int head = countGroups(text.substring(0, compression));
		int tail = countGroups(text.substring(compression + 2));
		// The compression has to stand for at least one group, so a full eight cannot appear here.
		return head >= 0 && tail >= 0 && head + tail <= 7;
	}

	private static int countGroups(String segment) {
		if (segment.isEmpty()) {
			return 0;
		}
		int groups = 0;
		for (String group : segment.split(":", -1)) {
			if (!IPV6_GROUP.matcher(group).matches()) {
				return -1;
			}
			groups++;
		}
		return groups;
	}

	private static boolean isDottedQuad(String host) {
		String[] parts = host.split("\\.", -1);
		if (parts.length != 4) {
			return false;
		}
		for (String part : parts) {
			if (part.isEmpty() || part.length() > 3) {
				return false;
			}
			int octet = Integer.parseInt(part);
			if (octet > 255 || !part.equals(Integer.toString(octet))) {
				return false;
			}
		}
		return true;
	}

	private static boolean isDnsName(String host) {
		if (host.length() > 253) {
			return false;
		}
		for (String label : host.split("\\.", -1)) {
			if (label.isEmpty() || label.length() > 63
					|| label.startsWith("-") || label.endsWith("-")) {
				return false;
			}
		}
		return true;
	}

	private static boolean isLoopback(String host) {
		if ("localhost".equalsIgnoreCase(host)) {
			return true;
		}
		if ("[::1]".equals(host)) {
			return true;
		}
		// Already known to be a well-formed host by the time this runs, so the only question left
		// is which network it names.
		return isDottedQuad(host) && Integer.parseInt(host.split("\\.")[0]) == 127;
	}

}
