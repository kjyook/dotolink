package com.pinpop.auth.api.security;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects route-level credential conflicts before PP-127 can perform a login,
 * ticket or continuation lookup. Request bodies are replayable downstream.
 */
public final class CredentialRoutePrecheckFilter extends OncePerRequestFilter {

	public static final String CHANNEL_ATTRIBUTE =
			"com.pinpop.auth.prechecked-channel";

	private static final String CURRENT =
			"/api/v1/auth/signup-continuations/current";

	private static final String COMPLETE =
			"/api/v1/auth/signup-continuations/complete";

	private static final String CANCEL =
			"/api/v1/auth/signup-continuations/cancel";

	private static final String LOGIN = "/api/v1/auth/kakao/login-attempts";

	private static final String EXCHANGE = "/api/v1/auth/native-tickets/exchange";

	private static final String CALLBACK = "/api/v1/auth/kakao/callback";

	private final AuthSecurityCookies cookies;

	private final AuthRuntimeSettings settings;

	private final AuthRequestSecurity security;

	private final AuthProblemWriter problems;

	private final ObjectMapper mapper = JsonMapper.builder(JsonFactory.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();

	public CredentialRoutePrecheckFilter(AuthRuntimeSettings settings,
			AuthSecurityCookies cookies,
			AuthRequestSecurity security, AuthProblemWriter problems) {
		this.settings = settings;
		this.cookies = cookies;
		this.security = security;
		this.problems = problems;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		String path = request.getRequestURI();
		String method = request.getMethod();
		return !("GET".equals(method) && (CURRENT.equals(path) || CALLBACK.equals(path))
				|| "POST".equals(method) && (COMPLETE.equals(path) || CANCEL.equals(path)
						|| LOGIN.equals(path) || EXCHANGE.equals(path)));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		if (CALLBACK.equals(request.getRequestURI())) {
			AuthResponseSecurity.providerBoundary(response);
		}
		try {
			if (!this.settings.enabled()) {
				throw failure(Code.AUTH_DISABLED);
			}
			if (!this.settings.loginEnabled() && (LOGIN.equals(request.getRequestURI())
                    || CALLBACK.equals(request.getRequestURI()) || CURRENT.equals(request.getRequestURI()))) {
				throw failure(Code.AUTH_DISABLED);
			}
			if (CALLBACK.equals(request.getRequestURI())) {
				precheckCallback(request);
				chain.doFilter(request, response);
				return;
			}
			if (request.getQueryString() != null) {
				throw failure(Code.AUTH_REQUEST_INVALID);
			}
			if (CURRENT.equals(request.getRequestURI())) {
				precheckCurrent(request);
				chain.doFilter(request, response);
				return;
			}
			if (EXCHANGE.equals(request.getRequestURI())) {
				this.security.rejectNativeAmbient(request);
				chain.doFilter(request, response);
				return;
			}

			BufferedRequest buffered = buffer(request,
					LOGIN.equals(request.getRequestURI()) ? 4_096 : 2_048);
			String channel = channel(buffered.body());
			buffered.setAttribute(CHANNEL_ATTRIBUTE, channel);
			if ("native".equals(channel)) {
				this.security.rejectNativeAmbient(request);
			}
			else if (LOGIN.equals(request.getRequestURI())) {
				rejectAuthorization(request);
				this.security.requireWebMutation(request);
			}
			else {
				precheckWebContinuation(request);
			}
			chain.doFilter(buffered, response);
		}
		catch (AuthSessionException failure) {
			this.problems.write(request, response, failure);
		}
	}

	private void precheckCurrent(HttpServletRequest request) throws IOException {
		if (!"GET".equals(request.getMethod()) || request.getContentLengthLong() > 0
				|| request.getInputStream().read() != -1) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		this.security.requireSameOriginFetch(request);
		rejectAuthorization(request);
		this.cookies.selected(request, AuthSecurityCookies.SIGNUP)
				.orElseThrow(() -> failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID));
	}

	private static void precheckCallback(HttpServletRequest request) throws IOException {
		String query = request.getQueryString();
		if (!"GET".equals(request.getMethod()) || query == null
				|| query.getBytes(StandardCharsets.UTF_8).length > 2_048
				|| request.getContentLengthLong() > 0
				|| request.getInputStream().read() != -1) {
			throw failure(Code.AUTH_LOGIN_STATE_INVALID);
		}
	}

	/**
	 * Called by PP-127 after a non-locking state lookup reveals the immutable channel and
	 * strictly before the PENDING attempt is claimed.
	 */
	public String callbackBindingBeforeClaim(HttpServletRequest request,
			CallbackChannel channel) {
		if (channel == CallbackChannel.NATIVE) {
			// Native callbacks are bound only by the server-side state/attempt. Browser
			// Cookie and Authorization headers are ambient input and are deliberately
			// ignored rather than selected or rejected.
			return null;
		}
		if (this.cookies.singleHeader(request, "Authorization").isPresent()) {
			throw failure(Code.AUTH_CREDENTIAL_CONFLICT);
		}
		return this.cookies.selected(request, AuthSecurityCookies.LOGIN)
				.orElseThrow(() -> failure(Code.AUTH_LOGIN_BINDING_INVALID));
	}

	public enum CallbackChannel {
		WEB,
		NATIVE
	}

	private void precheckWebContinuation(HttpServletRequest request) {
		rejectAuthorization(request);
		this.cookies.selected(request, AuthSecurityCookies.SIGNUP)
				.orElseThrow(() -> failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID));
		this.security.requireWebMutation(request);
	}

	private void rejectAuthorization(HttpServletRequest request) {
		if (this.cookies.singleHeader(request, "Authorization").isPresent()) {
			throw failure(Code.AUTH_CREDENTIAL_CONFLICT);
		}
	}

	private BufferedRequest buffer(HttpServletRequest request, int cap) throws IOException {
		AuthJsonRequestDecoder.requireJsonContentType(request);
		if (request.getContentLengthLong() > cap) {
			throw failure(Code.AUTH_REQUEST_TOO_LARGE);
		}
		byte[] body = request.getInputStream().readNBytes(cap + 1);
		if (body.length == 0) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		if (body.length > cap) {
			throw failure(Code.AUTH_REQUEST_TOO_LARGE);
		}
		return new BufferedRequest(request, body);
	}

	private String channel(byte[] body) {
		try (var parser = this.mapper.createParser(body)) {
			JsonNode root = this.mapper.readTree(parser);
			JsonNode value = root == null ? null : root.get("channel");
			if (root == null || !root.isObject() || value == null || !value.isTextual()
					|| parser.nextToken() != null
					|| !("web".equals(value.asText()) || "native".equals(value.asText()))) {
				throw failure(Code.AUTH_REQUEST_INVALID);
			}
			return value.asText();
		}
		catch (AuthSessionException failure) {
			throw failure;
		}
		catch (RuntimeException failure) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}

	private static final class BufferedRequest extends HttpServletRequestWrapper {

		private final byte[] body;

		private BufferedRequest(HttpServletRequest request, byte[] body) {
			super(request);
			this.body = body.clone();
		}

		private byte[] body() {
			return this.body.clone();
		}

		@Override
		public int getContentLength() {
			return this.body.length;
		}

		@Override
		public long getContentLengthLong() {
			return this.body.length;
		}

		@Override
		public ServletInputStream getInputStream() {
			ByteArrayInputStream input = new ByteArrayInputStream(this.body);
			return new ServletInputStream() {
				@Override
				public boolean isFinished() {
					return input.available() == 0;
				}

				@Override
				public boolean isReady() {
					return true;
				}

				@Override
				public void setReadListener(ReadListener listener) {
					throw new UnsupportedOperationException("async body read is unsupported");
				}

				@Override
				public int read() {
					return input.read();
				}
			};
		}

		@Override
		public BufferedReader getReader() {
			return new BufferedReader(new InputStreamReader(getInputStream(),
					StandardCharsets.UTF_8));
		}
	}
}
