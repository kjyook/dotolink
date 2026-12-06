package com.pinpop.auth.api.login;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import com.pinpop.auth.api.security.AuthJsonRequestDecoder;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthResponseSecurity;
import com.pinpop.auth.api.session.AuthBootstrapController.DisabledBootstrap;
import com.pinpop.auth.api.session.AuthBootstrapController.EnabledBootstrap;
import com.pinpop.auth.api.session.AuthBootstrapController.PolicyMetadata;
import com.pinpop.auth.application.port.in.login.AppleNativeLoginUseCase;
import com.pinpop.auth.application.port.in.login.AppleRevocationReadiness;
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
public final class AppleLoginController {
    private final HttpSettings settings;
    private final AuthRequestSecurity security;
    private final AuthJsonRequestDecoder json;
    private final ObjectProvider<AppleNativeLoginUseCase> useCase;
    public AppleLoginController(HttpSettings settings, AuthRequestSecurity security,
            AuthJsonRequestDecoder json, ObjectProvider<AppleNativeLoginUseCase> useCase) {
        this.settings = settings; this.security = security; this.json = json;
        this.useCase = useCase;
    }
    @GetMapping("/api/v1/auth/apple/bootstrap")
    public Object bootstrap(HttpServletRequest request, HttpServletResponse response) throws IOException {
        AuthResponseSecurity.noStore(response);
        if (request.getQueryString() != null || request.getContentLengthLong() > 0 || request.getInputStream().read() != -1) {
            throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
        }
        this.security.rejectNativeAmbient(request);
        if (!this.settings.enabled()) return new DisabledBootstrap("1", "apple", false, null, false);
        return new EnabledBootstrap("1", "apple", true, new PolicyMetadata(this.settings.termsVersion(), this.settings.privacyVersion(),
                "/legal/terms/" + this.settings.termsVersion(), "/legal/privacy/" + this.settings.privacyVersion()), ready());
    }
    @PostMapping("/api/v1/auth/apple/login-attempts")
    public ResponseEntity<?> start(HttpServletRequest request, HttpServletResponse response) {
        boundary(request, response);
        var root = this.json.object(request, 4096, Set.of("channel", "returnTarget", "nativeTicketChallenge"));
        if (!"native".equals(this.json.text(root, "channel"))) throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
        var started = this.useCase.getObject().start(this.json.text(root, "returnTarget"), this.json.text(root, "nativeTicketChallenge"));
        return ResponseEntity.status(201).body(Map.of("schemaVersion", "1", "provider", "apple", "state", started.state(),
                "nonce", started.nonce(), "expiresAt", started.expiresAt()));
    }
    @PostMapping("/api/v1/auth/apple/login-attempts/complete")
    public Object complete(HttpServletRequest request, HttpServletResponse response) {
        boundary(request, response);
        var root = this.json.object(request, 32768, Set.of("state", "verifier", "authorizationCode", "identityToken"));
        var completed = this.useCase.getObject().complete(new AppleNativeLoginUseCase.Complete(this.json.text(root, "state"),
                this.json.text(root, "verifier"), this.json.text(root, "authorizationCode"), this.json.text(root, "identityToken")));
        return Map.of("schemaVersion", "1", "kind", completed.membership() ? "membership-ticket" : "signup-policy-required",
                completed.membership() ? "ticket" : "signupTicket", completed.ticket(), "expiresAt", completed.expiresAt(),
                "returnTarget", completed.returnTarget());
    }
    private void boundary(HttpServletRequest request, HttpServletResponse response) {
        AuthResponseSecurity.noStore(response);
        if (request.getQueryString() != null) throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
        this.security.rejectNativeAmbient(request);
        if (!this.settings.enabled() || !this.settings.appleEnabled()) throw new AuthSessionException(Code.AUTH_DISABLED);
        if (!this.settings.nativeEnabled()) throw new AuthSessionException(Code.AUTH_CHANNEL_DISABLED);
        if (!ready()) throw new AuthSessionException(Code.AUTH_DISABLED);
    }
    private boolean ready() {
        return this.settings.nativeEnabled() && this.settings.appleEnabled() && this.useCase.getIfAvailable() != null
                && this.settings.revocationReady().getAsBoolean();
    }
    public record HttpSettings(boolean enabled, boolean nativeEnabled, boolean appleEnabled,
            String termsVersion, String privacyVersion, java.util.function.BooleanSupplier revocationReady) { }
}
