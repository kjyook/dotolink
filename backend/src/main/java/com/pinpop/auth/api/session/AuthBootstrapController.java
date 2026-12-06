package com.pinpop.auth.api.session;

import java.io.IOException;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthResponseSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Credential-free initialization handshake; it never probes membership or a provider. */
@RestController
public final class AuthBootstrapController {

	private final AuthRuntimeSettings settings;

	private final AuthRequestSecurity security;

	private final AuthCookieWriter cookies;

	public AuthBootstrapController(AuthRuntimeSettings settings, AuthRequestSecurity security,
			AuthCookieWriter cookies) {
		this.settings = settings;
		this.security = security;
		this.cookies = cookies;
	}

	@GetMapping("/api/v1/auth/bootstrap")
	public Object bootstrap(HttpServletRequest request, HttpServletResponse response)
			throws IOException {
		AuthResponseSecurity.noStore(response);
		String query = request.getQueryString();
		String[] channelValues = request.getParameterValues("channel");
		if (!("channel=web".equals(query) || "channel=native".equals(query))
				|| query.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 64
				|| request.getParameterMap().size() != 1 || channelValues == null
				|| channelValues.length != 1
				|| !("web".equals(channelValues[0]) || "native".equals(channelValues[0]))
				|| this.security.header(request, "Authorization").isPresent()
				|| request.getContentLengthLong() > 0
				|| request.getInputStream().read() != -1) {
			throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
		}
		if (!this.settings.enabled()) {
			return new DisabledBootstrap("1", "kakao", false, null, false);
		}
		boolean ready = this.settings.loginEnabled()
				&& ("web".equals(channelValues[0]) || this.settings.nativeEnabled());
		if ("web".equals(channelValues[0])) {
			var refresh = this.security.cookie(request, AuthSecurityCookies.REFRESH);
			if (refresh.isPresent() && !AuthSecurityCookies.canonicalCredential(
					refresh.get(), "pp_rt_v1.")) {
				throw new AuthSessionException(Code.AUTH_CREDENTIAL_MALFORMED);
			}
			var csrf = this.security.inspectCookie(request, AuthSecurityCookies.CSRF);
			if (refresh.isEmpty()) {
				if (csrf.malformed() || csrf.value().isPresent()
						&& !AuthSecurityCookies.canonicalOpaque32(csrf.value().get())) {
					throw new AuthSessionException(Code.AUTH_CREDENTIAL_MALFORMED);
				}
				if (csrf.value().isEmpty()) {
					this.cookies.setAnonymousCsrf(response);
				}
			}
		}
		return new EnabledBootstrap("1", "kakao", true,
				new PolicyMetadata(this.settings.termsVersion(), this.settings.privacyVersion(),
						"/legal/terms/" + this.settings.termsVersion(),
						"/legal/privacy/" + this.settings.privacyVersion()), ready);
	}

	public record DisabledBootstrap(String schemaVersion, String provider, boolean enabled,
			Object policy, boolean channelReady) {
	}

	public record EnabledBootstrap(String schemaVersion, String provider, boolean enabled,
			PolicyMetadata policy, boolean channelReady) {
	}

	public record PolicyMetadata(String termsVersion, String privacyVersion,
			String termsPath, String privacyPath) {
	}
}
