package com.pinpop.community.application.service;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.community.application.port.in.CommunityAccessUseCase;
import java.util.UUID;
import static com.pinpop.community.application.port.in.CommunityAccessUseCase.Code.*;

/** Active, confirmed Native session with accepted policies; anything else is a closed auth problem. */
public final class CommunityAccessService implements CommunityAccessUseCase {
    private final ResolveSessionUseCase sessions;

    public CommunityAccessService(ResolveSessionUseCase sessions) { this.sessions = sessions; }

    @Override public UUID resolve(String bearer) {
        try {
            var session = sessions.resolve(new ResolveSessionUseCase.ResolveAccessCommand(bearer, ResolveSessionUseCase.CredentialSource.BEARER, false, null));
            if (session.channel() != ResolveSessionUseCase.Channel.NATIVE) throw new Denied(AUTH_CREDENTIAL_CONFLICT);
            if (session.state() != ResolveSessionUseCase.State.ACTIVE) throw new Denied(AUTH_SESSION_CONFIRMATION_REQUIRED);
            if (session.policyAcceptanceRequired()) throw new Denied(AUTH_POLICY_ACCEPTANCE_REQUIRED);
            return session.principal().userId();
        } catch (AuthSessionException failure) {
            Code code;
            try { code = Code.valueOf(failure.code().name()); } catch (IllegalArgumentException unexpected) { code = AUTH_INTERNAL_RETRYABLE; }
            throw new Denied(code);
        }
    }
}
