package com.pinpop.auth.api.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;

import jakarta.servlet.http.HttpServletRequest;

/** Selects only the named security cookie/header and rejects duplicate authority. */
public final class AuthSecurityCookies {

	public static final String ACCESS = "__Host-pinpop_access";

	public static final String REFRESH = "__Host-pinpop_refresh";

	public static final String CSRF = "__Host-pinpop_csrf";

	public static final String LOGIN = "__Host-pinpop_login";

	public static final String SIGNUP = "__Host-pinpop_signup";

	public Optional<String> selected(HttpServletRequest request, String name) {
		Selection selection = inspect(request, name);
		if (selection.malformed()) {
			throw new AuthSessionException(Code.AUTH_CREDENTIAL_MALFORMED);
		}
		return selection.value();
	}

	/** Distinguishes one malformed occurrence from duplicate cookie authority. */
	public Selection inspect(HttpServletRequest request, String name) {
		List<String> values = new ArrayList<>();
		int occurrences = 0;
		boolean malformed = false;
		for (String header : headers(request, "Cookie")) {
			for (String segment : header.split(";", -1)) {
				int start = 0;
				while (start < segment.length()
						&& (segment.charAt(start) == ' ' || segment.charAt(start) == '\t')) {
					start++;
				}
				String candidate = segment.substring(start);
				int separator = candidate.indexOf('=');
				if (separator < 0) {
					if (candidate.equals(name) || candidate.strip().equals(name)) {
						occurrences++;
						malformed = true;
					}
					continue;
				}
				String selectedName = candidate.substring(0, separator);
				if (selectedName.equals(name)) {
					occurrences++;
					String value = candidate.substring(separator + 1);
					if (value.isEmpty() || value.chars().anyMatch(character -> character <= 0x20
							|| character >= 0x7f || character == ';' || character == ',')) {
						malformed = true;
						continue;
					}
					values.add(value);
				}
				else if (selectedName.strip().equals(name)) {
					occurrences++;
					malformed = true;
				}
			}
		}
		if (occurrences > 1) {
			throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
		}
		return new Selection(values.stream().findFirst(), malformed);
	}

	public Optional<String> singleHeader(HttpServletRequest request, String name) {
		List<String> values = headers(request, name);
		if (values.size() > 1) {
			throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
		}
		return values.stream().findFirst();
	}

	public boolean hasAnyCookie(HttpServletRequest request) {
		return !headers(request, "Cookie").isEmpty();
	}

	public boolean constantTimeEquals(String first, String second) {
		return first != null && second != null && MessageDigest.isEqual(
				first.getBytes(StandardCharsets.UTF_8), second.getBytes(StandardCharsets.UTF_8));
	}

	/** Exact unpadded base64url encoding of 32 bytes, including canonical tail bits. */
	public static boolean canonicalOpaque32(String value) {
		if (value == null || value.length() != 43
				|| !value.matches("^[A-Za-z0-9_-]{43}$")) {
			return false;
		}
		try {
			byte[] decoded = Base64.getUrlDecoder().decode(value);
			return decoded.length == 32 && value.equals(
					Base64.getUrlEncoder().withoutPadding().encodeToString(decoded));
		}
		catch (IllegalArgumentException failure) {
			return false;
		}
	}

	public static boolean canonicalCredential(String value, String prefix) {
		return value != null && prefix != null && value.startsWith(prefix)
				&& canonicalOpaque32(value.substring(prefix.length()));
	}

	private static List<String> headers(HttpServletRequest request, String name) {
		Enumeration<String> headers = request.getHeaders(name);
		return headers == null ? List.of() : Collections.list(headers);
	}

	public record Selection(Optional<String> value, boolean malformed) {

		public Selection {
			value = value == null ? Optional.empty() : value;
			if (malformed && value.isPresent()) {
				throw new IllegalArgumentException("malformed cookie cannot carry a value");
			}
		}

		@Override
		public String toString() {
			return "Selection[value=redacted, malformed=" + this.malformed + "]";
		}
	}
}
