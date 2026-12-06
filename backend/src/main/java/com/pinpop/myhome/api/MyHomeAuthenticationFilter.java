package com.pinpop.myhome.api;

import com.pinpop.myhome.application.port.in.MyHomeAccessUseCase;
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
import static com.pinpop.myhome.application.port.in.MyHomeAccessUseCase.Code.*;

public final class MyHomeAuthenticationFilter extends OncePerRequestFilter {
    private final MyHomeAccessUseCase access;
    public MyHomeAuthenticationFilter(MyHomeAccessUseCase access) { this.access = access; }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws IOException, ServletException {
        try {
            var headers = Collections.list(request.getHeaders("Authorization"));
            if (request.getHeader("Cookie") != null) throw new MyHomeAccessUseCase.Denied(AUTH_CREDENTIAL_CONFLICT);
            if (headers.isEmpty()) throw new MyHomeAccessUseCase.Denied(AUTH_ACCESS_MISSING);
            if (headers.size() != 1 || !headers.getFirst().matches("Bearer [A-Za-z0-9._~-]{1,2048}"))
                throw new MyHomeAccessUseCase.Denied(AUTH_CREDENTIAL_MALFORMED);
            var owner = access.resolve(headers.getFirst().substring(7));
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(owner, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
            SecurityContextHolder.setContext(context);
            chain.doFilter(request, response);
        } catch (MyHomeAccessUseCase.Denied failure) { problem(request, response, failure.code()); }
        finally { SecurityContextHolder.clearContext(); }
    }
    public static void problem(HttpServletResponse response, MyHomeAccessUseCase.Code code) throws IOException {
        problem(null, response, code);
    }
    public static void problem(HttpServletRequest request, HttpServletResponse response, MyHomeAccessUseCase.Code code) throws IOException {
        int status = switch (code) {
            case AUTH_CREDENTIAL_MALFORMED -> 400;
            case AUTH_ACCOUNT_DELETION_PENDING -> 409;
            case AUTH_SESSION_CONFIRMATION_REQUIRED, AUTH_POLICY_ACCEPTANCE_REQUIRED, AUTH_FORBIDDEN -> 403;
            case AUTH_DISABLED, AUTH_CHANNEL_DISABLED, AUTH_INTERNAL_RETRYABLE -> 503;
            default -> 401;
        };
        if (request != null) request.setAttribute(com.pinpop.myhome.application.port.in.HttpOutcome.class.getName(),
            status >= 500 ? com.pinpop.myhome.application.port.in.HttpOutcome.Result.BAD
                : com.pinpop.myhome.application.port.in.HttpOutcome.Result.EXCLUDED);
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
