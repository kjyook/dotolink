package com.pinpop.community.api;

import com.pinpop.community.application.port.in.CommunityAccessUseCase;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import static com.pinpop.community.application.port.in.CommunityAccessUseCase.Code.*;

/** Native Bearer only: cookies conflict, and every failure is the shared auth problem body. */
public final class CommunityAuthenticationFilter extends OncePerRequestFilter {
    private final CommunityAccessUseCase access;

    public CommunityAuthenticationFilter(CommunityAccessUseCase access) { this.access = access; }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws IOException, ServletException {
        try {
            var headers = Collections.list(request.getHeaders("Authorization"));
            if (request.getHeader("Cookie") != null) throw new CommunityAccessUseCase.Denied(AUTH_CREDENTIAL_CONFLICT);
            if (headers.isEmpty()) throw new CommunityAccessUseCase.Denied(AUTH_ACCESS_MISSING);
            if (headers.size() != 1 || !headers.getFirst().matches("Bearer [A-Za-z0-9._~-]{1,2048}")) throw new CommunityAccessUseCase.Denied(AUTH_CREDENTIAL_MALFORMED);
            var owner = access.resolve(headers.getFirst().substring(7));
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(owner, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
            SecurityContextHolder.setContext(context);
            chain.doFilter(request, response);
        } catch (CommunityAccessUseCase.Denied failure) { problem(response, failure.code()); }
        finally { SecurityContextHolder.clearContext(); }
    }

    public static void problem(HttpServletResponse response, CommunityAccessUseCase.Code code) throws IOException {
        int status = switch (code) {
            case AUTH_CREDENTIAL_MALFORMED -> 400;
            case AUTH_ACCOUNT_DELETION_PENDING -> 409;
            case AUTH_SESSION_CONFIRMATION_REQUIRED, AUTH_POLICY_ACCEPTANCE_REQUIRED, AUTH_FORBIDDEN -> 403;
            case AUTH_DISABLED, AUTH_CHANNEL_DISABLED, AUTH_INTERNAL_RETRYABLE -> 503;
            default -> 401;
        };
        boolean retryable = switch (code) {
            case AUTH_DISABLED, AUTH_CHANNEL_DISABLED, AUTH_INTERNAL_RETRYABLE, AUTH_ACCOUNT_DELETION_PENDING,
                AUTH_ACCESS_MISSING, AUTH_ACCESS_INVALID, AUTH_ACCESS_EXPIRED, AUTH_SESSION_CONFIRMATION_REQUIRED -> true;
            default -> false;
        };
        byte[] body = ("{\"type\":\"https://pinpop.example/problems/auth\",\"title\":\"Authentication request failed\",\"status\":" + status
            + ",\"code\":\"" + code.name() + "\",\"retryable\":" + retryable + "}").getBytes(StandardCharsets.UTF_8);
        response.setStatus(status); response.setHeader("Cache-Control", "no-store"); response.setContentType("application/problem+json");
        response.setContentLength(body.length); response.getOutputStream().write(body);
    }
}
