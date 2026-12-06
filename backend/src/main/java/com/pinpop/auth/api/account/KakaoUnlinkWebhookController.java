package com.pinpop.auth.api.account;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthResponseSecurity;
import com.pinpop.auth.application.port.in.account.AcceptUnlinkWebhookUseCase;
import com.pinpop.auth.bootstrap.account.KakaoAdminCredential;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Body-empty legacy Kakao unlink ingress with exact Admin-key and form validation. */
@RestController
public final class KakaoUnlinkWebhookController {

	private static final Logger LOGGER =
			LoggerFactory.getLogger(KakaoUnlinkWebhookController.class);

	private static final int BODY_CAP = 4_096;

	private static final Set<String> REQUIRED = Set.of("app_id", "user_id", "referrer_type");

	private final AuthRuntimeSettings settings;

	private final AuthRequestSecurity security;

	private final ObjectProvider<KakaoAdminCredential> adminCredential;

	private final ObjectProvider<AcceptUnlinkWebhookUseCase> useCase;

	public KakaoUnlinkWebhookController(AuthRuntimeSettings settings,
			AuthRequestSecurity security, ObjectProvider<KakaoAdminCredential> adminCredential,
			ObjectProvider<AcceptUnlinkWebhookUseCase> useCase) {
		this.settings = settings;
		this.security = security;
		this.adminCredential = adminCredential;
		this.useCase = useCase;
	}

	@PostMapping("/api/v1/auth/providers/kakao/unlink-events")
	public ResponseEntity<Void> accept(HttpServletRequest request,
			HttpServletResponse response) {
		long requestStartedNanos = System.nanoTime();
		AuthResponseSecurity.providerBoundary(response);
		if (!this.settings.unlinkIngressEnabled()) {
			return ResponseEntity.status(503).build();
		}
		KakaoAdminCredential configured = this.adminCredential.getIfAvailable();
		String authorization;
		CanonicalKakaoSubject subject;
		UnlinkReferrer referrer;
		try {
			authorization = this.security.header(request, "Authorization").orElse(null);
		}
		catch (RuntimeException failure) {
			return ResponseEntity.status(401).build();
		}
		if (configured == null || !authorized(authorization, configured.bytes())) {
			return ResponseEntity.status(401).build();
		}
		try {
			if (request.getQueryString() != null) {
				throw new WebhookRequestException(400, "query not allowed");
			}
			String contentType;
			try {
				contentType = this.security.header(request, "Content-Type").orElse(null);
			}
			catch (RuntimeException failure) {
				throw new WebhookRequestException(415, "duplicate content type");
			}
			Map<String, String> form = parseForm(request, contentType);
			if (!form.keySet().containsAll(REQUIRED)
					|| !(form.size() == 3 || form.size() == 4
							&& form.containsKey("group_user_token"))
					|| !this.settings.kakaoAppId().equals(form.get("app_id"))) {
				throw new WebhookRequestException(400, "invalid unlink form");
			}
			subject = new CanonicalKakaoSubject(form.get("user_id"));
			referrer = UnlinkReferrer.canonicalize(form.get("referrer_type"));
		}
		catch (WebhookRequestException failure) {
			return ResponseEntity.status(failure.status()).build();
		}
		catch (RuntimeException | IOException failure) {
			return ResponseEntity.badRequest().build();
		}

		AcceptUnlinkWebhookUseCase handler = this.useCase.getIfAvailable();
		boolean durable = false;
		if (handler != null) {
			try {
				durable = handler.accept(subject, referrer, requestStartedNanos).durable();
			}
			catch (RuntimeException ignored) {
				// Valid Kakao delivery is protocol-acknowledged even when neither durable
				// path succeeds. Production ingress remains default-off until PP-123.
			}
		}
		if (!durable) {
			LOGGER.error("auth unlink webhook durable handoff unavailable");
		}
		return ResponseEntity.ok().build();
	}

	private static boolean authorized(String header, byte[] expected) {
		if (header == null || !header.startsWith("KakaoAK ")
				|| header.length() == "KakaoAK ".length()) {
			return false;
		}
		String value = header.substring("KakaoAK ".length());
		if (value.chars().anyMatch(character -> character < 0x21 || character > 0x7e)) {
			return false;
		}
		return MessageDigest.isEqual(value.getBytes(StandardCharsets.US_ASCII), expected);
	}

	private static Map<String, String> parseForm(HttpServletRequest request,
			String contentType) throws IOException {
		requireFormMediaType(contentType);
		if (request.getContentLengthLong() > BODY_CAP) {
			throw new WebhookRequestException(413, "unlink form exceeds cap");
		}
		byte[] bytes = request.getInputStream().readNBytes(BODY_CAP + 1);
		if (bytes.length > BODY_CAP) {
			throw new WebhookRequestException(413, "unlink form exceeds cap");
		}
		if (bytes.length == 0) {
			throw new WebhookRequestException(400, "empty unlink form");
		}
		String wire = decodeUtf8(bytes);
		Map<String, String> result = new LinkedHashMap<>();
		for (String pair : wire.split("&", -1)) {
			int equals = pair.indexOf('=');
			if (equals <= 0) {
				throw new IllegalArgumentException("invalid unlink form field");
			}
			String name = percentDecode(pair.substring(0, equals));
			String value = percentDecode(pair.substring(equals + 1));
			if (!Set.of("app_id", "user_id", "referrer_type", "group_user_token")
					.contains(name) || result.putIfAbsent(name, value) != null) {
				throw new IllegalArgumentException("duplicate or unknown unlink form field");
			}
		}
		return Map.copyOf(result);
	}

	private static String percentDecode(String value) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		for (int index = 0; index < value.length();) {
			char character = value.charAt(index);
			if (character == '+') {
				bytes.write(' ');
				index++;
			}
			else if (character == '%') {
				if (index + 2 >= value.length()) {
					throw new IllegalArgumentException("invalid percent encoding");
				}
				int high = Character.digit(value.charAt(index + 1), 16);
				int low = Character.digit(value.charAt(index + 2), 16);
				if (high < 0 || low < 0) {
					throw new IllegalArgumentException("invalid percent encoding");
				}
				bytes.write(high << 4 | low);
				index += 3;
			}
			else {
				if (character > 0x7f) {
					throw new IllegalArgumentException("non-ASCII form wire");
				}
				bytes.write(character);
				index++;
			}
		}
		return decodeUtf8(bytes.toByteArray());
	}

	private static String decodeUtf8(byte[] bytes) {
		try {
			return StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(bytes)).toString();
		}
		catch (CharacterCodingException failure) {
			throw new IllegalArgumentException("invalid UTF-8 form", failure);
		}
	}

	private static void requireFormMediaType(String contentType) {
		if (contentType == null) {
			throw new WebhookRequestException(415, "missing form media type");
		}
		String[] parts = contentType.split(";", -1);
		if (!"application/x-www-form-urlencoded".equalsIgnoreCase(parts[0].trim())
				|| parts.length > 2) {
			throw new WebhookRequestException(415, "invalid form media type");
		}
		if (parts.length == 2) {
			String parameter = parts[1].toLowerCase(Locale.ROOT).replace(" ", "");
			if (!("charset=utf-8".equals(parameter) || "charset=\"utf-8\"".equals(parameter))) {
				throw new WebhookRequestException(415, "invalid form charset");
			}
		}
	}

	private static final class WebhookRequestException extends IllegalArgumentException {

		private final int status;

		private WebhookRequestException(int status, String message) {
			super(message);
			this.status = status;
		}

		private int status() {
			return this.status;
		}
	}
}
