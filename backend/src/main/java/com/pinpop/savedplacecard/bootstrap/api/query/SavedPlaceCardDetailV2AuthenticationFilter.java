package com.pinpop.savedplacecard.bootstrap.api.query;

import java.io.IOException;
import java.util.List;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.AccessSession;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.CredentialSource;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

/** V2 route adapter for the existing opaque cookie-XOR-Bearer session authority. */
final class SavedPlaceCardDetailV2AuthenticationFilter extends OncePerRequestFilter {

	private final AuthSecurityCookies cookies;
	private final ResolveSessionUseCase sessions;
	private final AuthProblemWriter problems;
	private final AuthCookieWriter cookieWriter;

	SavedPlaceCardDetailV2AuthenticationFilter(
			AuthSecurityCookies cookies, ResolveSessionUseCase sessions,
			AuthProblemWriter problems, AuthCookieWriter cookieWriter) {
		this.cookies = cookies;
		this.sessions = sessions;
		this.problems = problems;
		this.cookieWriter = cookieWriter;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		CredentialSource source = null;
		try {
			String cookie = this.cookies.selected(request, AuthSecurityCookies.ACCESS)
					.orElse(null);
			String authorization = this.cookies.singleHeader(request, "Authorization")
					.orElse(null);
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
						|| authorization.length() <= "Bearer ".length()
						|| authorization.substring("Bearer ".length()).contains(" ")) {
					throw new AuthSessionException(Code.AUTH_CREDENTIAL_MALFORMED);
				}
				if (this.cookies.hasAnyCookie(request)) {
					throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
				}
				source = CredentialSource.BEARER;
				credential = authorization.substring("Bearer ".length());
			}
			else {
				throw new AuthSessionException(Code.AUTH_ACCESS_MISSING);
			}
			AccessSession session = this.sessions.resolve(
					new ResolveAccessCommand(credential, source, false, null));
			if (session.state() != ResolveSessionUseCase.State.ACTIVE) {
				throw new AuthSessionException(Code.AUTH_SESSION_CONFIRMATION_REQUIRED);
			}
			if (session.policyAcceptanceRequired()) {
				throw new AuthSessionException(Code.AUTH_POLICY_ACCEPTANCE_REQUIRED);
			}
			var authenticated = UsernamePasswordAuthenticationToken.authenticated(
					session.principal(), null,
					List.of(new SimpleGrantedAuthority("ROLE_USER")));
			authenticated.setDetails(session);
			SecurityContextHolder.getContext().setAuthentication(authenticated);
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
