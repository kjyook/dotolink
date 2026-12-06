package com.pinpop.auth.api.session;

import java.io.IOException;
import java.util.Set;

import com.pinpop.auth.api.security.AuthApiExceptionHandler;
import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthJsonRequestDecoder;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthResponseSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.account.AccountWithdrawalUseCase;
import com.pinpop.auth.application.port.in.session.AcceptPolicyUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.ConfirmNativeSessionUseCase;
import com.pinpop.auth.application.port.in.session.LogoutSessionUseCase;
import com.pinpop.auth.application.port.in.session.LogoutSessionUseCase.Scope;
import com.pinpop.auth.application.port.in.session.RebindCsrfUseCase;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase.Channel;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase.RefreshCommand;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase.RefreshGrant;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.AccessSession;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.State;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Exact session, policy, logout and account-withdrawal HTTP projections. */
@RestController
public final class AuthSessionController {

	private final AuthRuntimeSettings settings;

    private final ObjectProvider<com.pinpop.auth.application.port.in.session.ReadAccountProviderUseCase> accountProvider;

	private final AuthRequestSecurity security;

	private final AuthJsonRequestDecoder json;

	private final AuthCookieWriter cookies;

	private final ObjectProvider<RefreshSessionUseCase> refresh;

	private final ObjectProvider<RebindCsrfUseCase> csrf;

	private final ObjectProvider<ConfirmNativeSessionUseCase> confirm;

	private final ObjectProvider<LogoutSessionUseCase> logout;

	private final ObjectProvider<AcceptPolicyUseCase> policy;

	private final ObjectProvider<AccountWithdrawalUseCase> withdrawal;

	public AuthSessionController(AuthRuntimeSettings settings, AuthRequestSecurity security,
			AuthJsonRequestDecoder json, AuthCookieWriter cookies,
			ObjectProvider<RefreshSessionUseCase> refresh,
			ObjectProvider<RebindCsrfUseCase> csrf,
			ObjectProvider<ConfirmNativeSessionUseCase> confirm,
			ObjectProvider<LogoutSessionUseCase> logout,
			ObjectProvider<AcceptPolicyUseCase> policy,
			ObjectProvider<AccountWithdrawalUseCase> withdrawal,
            ObjectProvider<com.pinpop.auth.application.port.in.session.ReadAccountProviderUseCase> accountProvider) {
		this.settings = settings;
		this.security = security;
		this.json = json;
		this.cookies = cookies;
		this.refresh = refresh;
		this.csrf = csrf;
		this.confirm = confirm;
		this.logout = logout;
		this.policy = policy;
		this.withdrawal = withdrawal;
        this.accountProvider = accountProvider;
	}

	@GetMapping("/api/v1/auth/me")
	public AuthenticatedAccount me(Authentication authentication, HttpServletRequest request,
			HttpServletResponse response)
			throws IOException {
		requireEmptyEnvelope(request);
		AuthResponseSecurity.noStore(response);
		return new AuthenticatedAccount("1", "authenticated", require(this.accountProvider)
                .provider(principal(authentication)), access(authentication).policyAcceptanceRequired());
	}

	@PostMapping("/api/v1/auth/session/refresh")
	public Object refresh(HttpServletRequest request, HttpServletResponse response)
			throws IOException {
		requireNoQuery(request);
		requireEnabled();
		RefreshGrant grant;
		if (request.getContentType() == null) {
			if (!emptyBody(request)) {
				throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
			}
			String csrfValue = this.security.requireWebMutation(request);
			if (this.security.header(request, "Authorization").isPresent()) {
				throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
			}
			request.setAttribute(AuthApiExceptionHandler.WEB_REFRESH_PROJECTION, true);
			String token = this.security.cookie(request, AuthSecurityCookies.REFRESH)
					.orElseThrow(() -> new AuthSessionException(Code.AUTH_REFRESH_MISSING));
			String requestId = this.security.header(request, "X-PinPop-Refresh-Request-Id")
					.orElseThrow(() -> new AuthSessionException(Code.AUTH_REQUEST_INVALID));
			grant = require(this.refresh).refresh(new RefreshCommand(
					Channel.WEB, token, requestId, csrfValue));
			this.cookies.setRefresh(response, grant);
			AuthResponseSecurity.noStore(response);
			return account(grant.policyAcceptanceRequired());
		}
		this.security.rejectNativeAmbient(request);
		JsonNode root = this.json.object(request, 2_048, Set.of("refreshToken", "requestId"));
		grant = require(this.refresh).refresh(new RefreshCommand(Channel.NATIVE,
				this.json.text(root, "refreshToken"), this.json.text(root, "requestId"), null));
		AuthResponseSecurity.noStore(response);
		return nativeTokens(grant);
	}

	@PostMapping("/api/v1/auth/csrf")
	public ResponseEntity<Void> csrf(HttpServletRequest request, HttpServletResponse response)
			throws IOException {
		requireNoQuery(request);
		requireEnabled();
		this.security.requireRebind(request);
		if (this.security.header(request, "Authorization").isPresent() || !emptyBody(request)) {
			throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
		}
		request.setAttribute(AuthApiExceptionHandler.WEB_REFRESH_PROJECTION, true);
		String token = this.security.cookie(request, AuthSecurityCookies.REFRESH)
				.orElseThrow(() -> new AuthSessionException(Code.AUTH_REFRESH_MISSING));
		RebindCsrfUseCase.CsrfGrant grant = require(this.csrf).rebind(token);
		this.cookies.setCsrfUntil(response, grant.csrfToken(), grant.databaseNow(),
				grant.sessionAbsoluteExpiresAt());
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/api/v1/auth/native-sessions/confirm")
	public ResponseEntity<Void> confirm(Authentication authentication,
			HttpServletRequest request) throws IOException {
		requireEmptyEnvelope(request);
		AccessSession access = access(authentication);
		if (access.channel() != com.pinpop.auth.application.port.in.session
				.ResolveSessionUseCase.Channel.NATIVE) {
			throw new AuthSessionException(Code.AUTH_FORBIDDEN);
		}
		if (access.state() == State.PENDING_CONFIRMATION) {
			require(this.confirm).confirm(principal(authentication));
		}
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/api/v1/auth/policy-acceptances")
	public ResponseEntity<Void> policy(Authentication authentication, HttpServletRequest request) {
		requireNoQuery(request);
		JsonNode root = this.json.object(request, 1_024,
				Set.of("termsVersion", "privacyVersion", "accepted"));
		require(this.policy).accept(principal(authentication),
				this.json.text(root, "termsVersion"), this.json.text(root, "privacyVersion"),
				this.json.literalTrue(root, "accepted"));
		return ResponseEntity.noContent().build();
	}

	@DeleteMapping("/api/v1/auth/sessions/current")
	public ResponseEntity<Void> logoutCurrent(Authentication authentication,
			HttpServletRequest request, HttpServletResponse response) throws IOException {
		requireEmptyEnvelope(request);
		require(this.logout).logout(principal(authentication), Scope.CURRENT);
		if (access(authentication).channel() == com.pinpop.auth.application.port.in.session
				.ResolveSessionUseCase.Channel.WEB) {
			this.cookies.clearAll(response);
		}
		return ResponseEntity.noContent().build();
	}

	@DeleteMapping("/api/v1/auth/sessions")
	public ResponseEntity<Void> logoutAll(Authentication authentication,
			HttpServletRequest request, HttpServletResponse response) throws IOException {
		requireEmptyEnvelope(request);
		require(this.logout).logout(principal(authentication), Scope.ALL);
		if (access(authentication).channel() == com.pinpop.auth.application.port.in.session
				.ResolveSessionUseCase.Channel.WEB) {
			this.cookies.clearAll(response);
		}
		return ResponseEntity.noContent().build();
	}

	@DeleteMapping("/api/v1/auth/account")
	public ResponseEntity<?> deleteAccount(Authentication authentication,
			HttpServletRequest request, HttpServletResponse response) {
		requireNoQuery(request);
		AccessSession access = access(authentication);
		JsonNode root = this.json.object(request, 64, Set.of("confirmed"));
		AccountWithdrawalUseCase.Result result = require(this.withdrawal)
				.withdraw(principal(authentication), this.json.literalTrue(root, "confirmed"));
		if (access.channel() == com.pinpop.auth.application.port.in.session
				.ResolveSessionUseCase.Channel.WEB) {
			this.cookies.clearAll(response);
		}
		else {
			AuthResponseSecurity.noStore(response);
		}
        return switch (result) {
            case DELETED -> ResponseEntity.noContent().build();
            case DELETION_PENDING -> ResponseEntity.accepted().body(new AccountDeletionAccepted("deletion-pending"));
            case DELETED_PROVIDER_ACTION_REQUIRED -> ResponseEntity.ok()
                    .body(new AccountDeletionAccepted("deleted-provider-action-required"));
        };
	}

	private void requireEnabled() {
		if (!this.settings.enabled()) {
			throw new AuthSessionException(Code.AUTH_DISABLED);
		}
	}

	private static boolean emptyBody(HttpServletRequest request) throws IOException {
		if (request.getContentLengthLong() > 0) {
			return false;
		}
		return request.getInputStream().read() == -1;
	}

	private static void requireEmptyEnvelope(HttpServletRequest request) throws IOException {
		requireNoQuery(request);
		if (!emptyBody(request)) {
			throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
		}
	}

	private static void requireNoQuery(HttpServletRequest request) {
		if (request.getQueryString() != null) {
			throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
		}
	}

	private static RequestPrincipal principal(Authentication authentication) {
		if (authentication == null || !(authentication.getPrincipal() instanceof RequestPrincipal p)) {
			throw new AuthSessionException(Code.AUTH_ACCESS_MISSING);
		}
		return p;
	}

	private static AccessSession access(Authentication authentication) {
		if (authentication == null || !(authentication.getDetails() instanceof AccessSession access)) {
			throw new AuthSessionException(Code.AUTH_ACCESS_MISSING);
		}
		return access;
	}

	private static <T> T require(ObjectProvider<T> provider) {
		T value = provider.getIfAvailable();
		if (value == null) {
			throw new AuthSessionException(Code.AUTH_DISABLED);
		}
		return value;
	}

	private static AuthenticatedAccount account(boolean policyRequired) {
		return new AuthenticatedAccount("1", "authenticated", "kakao", policyRequired);
	}

	private static NativeSessionTokens nativeTokens(RefreshGrant grant) {
		return new NativeSessionTokens("session-issued", grant.accessToken(),
				grant.accessExpiresAt().toString(), grant.refreshToken(),
				grant.refreshIdleExpiresAt().toString(),
				grant.sessionAbsoluteExpiresAt().toString());
	}

	public record AuthenticatedAccount(String schemaVersion, String state, String provider,
			boolean policyAcceptanceRequired) {
	}

	public record NativeSessionTokens(String kind, String accessToken, String accessExpiresAt,
			String refreshToken, String refreshIdleExpiresAt, String sessionAbsoluteExpiresAt) {
	}

	public record AccountDeletionAccepted(String state) {
	}
}
