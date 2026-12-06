package com.pinpop.savedplacecard.bootstrap.libraryux;

import java.io.IOException;
import java.util.List;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.AccessSession;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.CredentialSource;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestPrincipal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

/** Library-only bridge from existing cookie/bearer sessions to an owner UUID. */
final class SavedPlaceLibraryUxAuthenticationFilter extends OncePerRequestFilter {
	private final AuthRuntimeSettings settings;
	private final ObjectProvider<ResolveSessionUseCase> resolvers;
	private final AuthSecurityCookies cookies;
	private final AuthRequestSecurity requestSecurity;
	private final AuthProblemWriter problems;
	private final AuthCookieWriter cookieWriter;

	SavedPlaceLibraryUxAuthenticationFilter(AuthRuntimeSettings settings,
			ObjectProvider<ResolveSessionUseCase> resolvers, AuthSecurityCookies cookies,
			AuthRequestSecurity requestSecurity, AuthProblemWriter problems,
			AuthCookieWriter cookieWriter) {
		this.settings = settings;
		this.resolvers = resolvers;
		this.cookies = cookies;
		this.requestSecurity = requestSecurity;
		this.problems = problems;
		this.cookieWriter = cookieWriter;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !request.getRequestURI().equals(SavedPlaceLibraryUxBootstrapConfiguration.COLLECTION)
				&& !request.getRequestURI().equals(SavedPlaceLibraryUxBootstrapConfiguration.RECENT_VISITS)
				&& !request.getRequestURI().startsWith(
						SavedPlaceLibraryUxBootstrapConfiguration.CARD_PREFIX);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		CredentialSource source = null;
		try {
			if (!this.settings.enabled()) throw new AuthSessionException(Code.AUTH_DISABLED);
			String cookie = this.cookies.selected(request, AuthSecurityCookies.ACCESS).orElse(null);
			String authorization = this.cookies.singleHeader(request, "Authorization").orElse(null);
			if (cookie != null && authorization != null) {
				throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
			}
			String credential;
			if (cookie != null) {
				source = CredentialSource.COOKIE;
				credential = cookie;
			}
			else if (authorization != null) {
				if (!authorization.startsWith("Bearer ")
						|| authorization.length() <= 7 || authorization.substring(7).contains(" ")) {
					throw new AuthSessionException(Code.AUTH_CREDENTIAL_MALFORMED);
				}
				if (this.cookies.hasAnyCookie(request)) {
					throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
				}
				source = CredentialSource.BEARER;
				credential = authorization.substring(7);
			}
			else throw new AuthSessionException(Code.AUTH_ACCESS_MISSING);
			boolean unsafe = !List.of("GET", "HEAD", "OPTIONS").contains(request.getMethod());
			String csrf = source == CredentialSource.COOKIE && unsafe
					? this.requestSecurity.requireWebMutation(request) : null;
			ResolveSessionUseCase sessions = this.resolvers.getIfAvailable();
			if (sessions == null) throw new AuthSessionException(Code.AUTH_DISABLED);
			AccessSession session = sessions.resolve(
					new ResolveAccessCommand(credential, source, csrf != null, csrf));
			if (session.state() != ResolveSessionUseCase.State.ACTIVE) {
				throw new AuthSessionException(Code.AUTH_SESSION_CONFIRMATION_REQUIRED);
			}
			if (session.policyAcceptanceRequired()) {
				throw new AuthSessionException(Code.AUTH_POLICY_ACCEPTANCE_REQUIRED);
			}
			SecurityContextHolder.getContext().setAuthentication(
					UsernamePasswordAuthenticationToken.authenticated(
							new SavedPlaceLibraryRequestPrincipal(session.principal().userId()), null,
							List.of(new SimpleGrantedAuthority("ROLE_USER"))));
			chain.doFilter(request, response);
		}
		catch (AuthSessionException failure) {
			if (source == CredentialSource.COOKIE && terminal(failure.code())) {
				this.cookieWriter.clearAll(response);
			}
			this.problems.write(request, response, failure);
		}
		catch (DataAccessException | TransactionException failure) {
			this.problems.write(request, response, Code.AUTH_INTERNAL_RETRYABLE);
		}
	}

	private static boolean terminal(Code code) {
		return switch (code) {
			case AUTH_SESSION_REVOKED, AUTH_REFRESH_REUSED,
					AUTH_REFRESH_AMBIGUOUS_EXPIRED, AUTH_REFRESH_EXPIRED,
					AUTH_ACCOUNT_DISABLED -> true;
			default -> false;
		};
	}
}
