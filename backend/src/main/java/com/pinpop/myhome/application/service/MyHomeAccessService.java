package com.pinpop.myhome.application.service;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.myhome.application.port.in.MyHomeAccessUseCase;
import java.util.UUID;
import static com.pinpop.myhome.application.port.in.MyHomeAccessUseCase.Code.*;

public final class MyHomeAccessService implements MyHomeAccessUseCase {
    private final ResolveSessionUseCase sessions;
    public MyHomeAccessService(ResolveSessionUseCase sessions) { this.sessions = sessions; }
    @Override public UUID resolve(String bearer) {
        try {
            var session = sessions.resolve(new ResolveSessionUseCase.ResolveAccessCommand(
                bearer, ResolveSessionUseCase.CredentialSource.BEARER, false, null));
            if (session.channel() != ResolveSessionUseCase.Channel.NATIVE) throw new Denied(AUTH_CREDENTIAL_CONFLICT);
            if (session.state() != ResolveSessionUseCase.State.ACTIVE) throw new Denied(AUTH_SESSION_CONFIRMATION_REQUIRED);
            if (session.policyAcceptanceRequired()) throw new Denied(AUTH_POLICY_ACCEPTANCE_REQUIRED);
            return session.principal().userId();
        } catch (AuthSessionException failure) {
            Code code;
            try { code = Code.valueOf(failure.code().name()); }
            catch (IllegalArgumentException unexpected) { code = AUTH_INTERNAL_RETRYABLE; }
            throw new Denied(code);
        }
    }
}
