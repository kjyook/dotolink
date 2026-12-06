package com.pinpop.savedplacecourse.bootstrap;

import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;
import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.CredentialSource;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecourse.api.SavedPlaceCoursePrincipal;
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

/** Delegates Auth authority unchanged; never reads a feature body, query or database. */
public final class SavedPlaceCourseAuthenticationFilter extends OncePerRequestFilter {
    static final Pattern ROUTES=Pattern.compile("^/api/v1/(?:saved-place-(?:courses|schedules)|day-itineraries)(?:/[^/]+)?$");
    private final AuthRuntimeSettings settings;
    private final ObjectProvider<ResolveSessionUseCase> sessions;
    private final AuthSecurityCookies cookies;
    private final AuthRequestSecurity security;
    private final AuthProblemWriter problems;
    private final AuthCookieWriter cookieWriter;
    public SavedPlaceCourseAuthenticationFilter(AuthRuntimeSettings settings,ObjectProvider<ResolveSessionUseCase> sessions,
            AuthSecurityCookies cookies,AuthRequestSecurity security,AuthProblemWriter problems,AuthCookieWriter cookieWriter) {
        this.settings=settings;this.sessions=sessions;this.cookies=cookies;this.security=security;this.problems=problems;this.cookieWriter=cookieWriter;
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) { return !ROUTES.matcher(request.getRequestURI()).matches(); }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
        CredentialSource source=null;
        try {
            if (!settings.enabled()) throw new AuthSessionException(Code.AUTH_DISABLED);
            String cookie=cookies.selected(request,AuthSecurityCookies.ACCESS).orElse(null);
            String authorization=cookies.singleHeader(request,"Authorization").orElse(null);
            if (cookie!=null && authorization!=null) throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
            String credential;
            if (cookie!=null) { source=CredentialSource.COOKIE;credential=cookie; }
            else if (authorization!=null) {
                if (!authorization.startsWith("Bearer ") || authorization.length()<=7 || authorization.substring(7).contains(" "))
                    throw new AuthSessionException(Code.AUTH_CREDENTIAL_MALFORMED);
                if (cookies.hasAnyCookie(request)) throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
                source=CredentialSource.BEARER;credential=authorization.substring(7);
            } else throw new AuthSessionException(Code.AUTH_ACCESS_MISSING);
            boolean unsafe=!List.of("GET","HEAD","OPTIONS").contains(request.getMethod());
            String csrf=source==CredentialSource.COOKIE && unsafe ? security.requireWebMutation(request) : null;
            ResolveSessionUseCase resolver=sessions.getIfAvailable();
            if (resolver==null) throw new AuthSessionException(Code.AUTH_DISABLED);
            var session=resolver.resolve(new ResolveAccessCommand(credential,source,csrf!=null,csrf));
            if (session.state()!=ResolveSessionUseCase.State.ACTIVE) throw new AuthSessionException(Code.AUTH_SESSION_CONFIRMATION_REQUIRED);
            if (session.policyAcceptanceRequired()) throw new AuthSessionException(Code.AUTH_POLICY_ACCEPTANCE_REQUIRED);
            var authentication=UsernamePasswordAuthenticationToken.authenticated(
                new SavedPlaceCoursePrincipal(session.principal().userId(),source==CredentialSource.COOKIE),null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
            SecurityContextHolder.getContext().setAuthentication(authentication);
            chain.doFilter(request,response);
        } catch (AuthSessionException failure) {
            if (source==CredentialSource.COOKIE && terminal(failure.code())) cookieWriter.clearAll(response);
            problems.write(request, response,failure);
        } catch (DataAccessException | TransactionException failure) { problems.write(request, response,Code.AUTH_INTERNAL_RETRYABLE); }
    }
    private static boolean terminal(Code code) {
        return switch(code) {
            case AUTH_SESSION_REVOKED,AUTH_REFRESH_REUSED,AUTH_REFRESH_AMBIGUOUS_EXPIRED,AUTH_REFRESH_EXPIRED,AUTH_ACCOUNT_DISABLED -> true;
            default -> false;
        };
    }
}
