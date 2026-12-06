package com.pinpop.auth.api.login;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import com.pinpop.auth.api.security.AuthJsonRequestDecoder;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthResponseSecurity;
import com.pinpop.auth.application.port.in.login.KakaoNativeLoginUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class KakaoNativeLoginController {
    private final HttpSettings settings;
    private final AuthRequestSecurity security;
    private final AuthJsonRequestDecoder json;
    private final ObjectProvider<KakaoNativeLoginUseCase> useCase;
    public KakaoNativeLoginController(HttpSettings settings, AuthRequestSecurity security,
            AuthJsonRequestDecoder json, ObjectProvider<KakaoNativeLoginUseCase> useCase) {
        this.settings = settings; this.security = security; this.json = json; this.useCase = useCase;
    }
    @GetMapping("/api/v1/auth/kakao/native-capabilities")
    public Object capabilities(HttpServletRequest request, HttpServletResponse response) throws IOException {
        AuthResponseSecurity.noStore(response);
        if (request.getQueryString() != null || request.getContentLengthLong() > 0 || request.getInputStream().read() != -1)
            throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
        rejectAmbient(request);
        return Map.of("schemaVersion", "1", "provider", "kakao", "enabled", ready());
    }
    @PostMapping("/api/v1/auth/kakao/native-login-attempts")
    public ResponseEntity<?> start(HttpServletRequest request, HttpServletResponse response) {
        boundary(request, response);
        var root = this.json.object(request, 4096, Set.of("channel", "returnTarget", "nativeTicketChallenge"));
        if (!"native".equals(this.json.text(root, "channel"))) throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
        var started = this.useCase.getObject().start(this.json.text(root, "returnTarget"), this.json.text(root, "nativeTicketChallenge"));
        return ResponseEntity.status(201).body(Map.of("schemaVersion", "1", "provider", "kakao", "state", started.state(),
                "authorizationUrl", started.authorizationUrl(), "expiresAt", started.expiresAt()));
    }
    @PostMapping("/api/v1/auth/kakao/native-login-attempts/complete")
    public Object complete(HttpServletRequest request, HttpServletResponse response) {
        boundary(request, response);
        var root = this.json.object(request, 4096, Set.of("state", "verifier", "accessToken"));
        var result = this.useCase.getObject().complete(new KakaoNativeLoginUseCase.Complete(this.json.text(root, "state"),
                this.json.text(root, "verifier"), this.json.text(root, "accessToken")));
        return Map.of("schemaVersion", "1", "kind", result.membership() ? "membership-ticket" : "signup-policy-required",
                result.membership() ? "ticket" : "signupTicket", result.ticket(), "expiresAt", result.expiresAt(),
                "returnTarget", result.returnTarget());
    }
    private void boundary(HttpServletRequest request, HttpServletResponse response) {
        AuthResponseSecurity.noStore(response);
        if (request.getQueryString() != null) throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
        rejectAmbient(request);
        if (!this.settings.enabled()) throw new AuthSessionException(Code.AUTH_DISABLED);
        if (!this.settings.nativeEnabled()) throw new AuthSessionException(Code.AUTH_CHANNEL_DISABLED);
        if (!ready()) throw new AuthSessionException(Code.AUTH_DISABLED);
    }
    private boolean ready() {
        return this.settings.enabled() && this.settings.nativeEnabled()
                && this.useCase.getIfAvailable() != null;
    }
    private void rejectAmbient(HttpServletRequest request) {
        this.security.rejectNativeAmbient(request);
        if (request.getHeader("Origin") != null) throw new AuthSessionException(Code.AUTH_CREDENTIAL_CONFLICT);
    }
    public record HttpSettings(boolean enabled, boolean nativeEnabled) { }
}
