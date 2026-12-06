package com.pinpop.extraction.bootstrap;

import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase;
import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase.Result;
import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase.Status;
import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState;
import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState.Rights;
import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState.SessionStatus;
import com.pinpop.extraction.infrastructure.youtube.YoutubeSessionSecret.Version;
import com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** One pinned Secret version per globally serialized Worker attempt. */
final class YoutubeSessionRuntime implements YoutubeWorkerSession {
    @FunctionalInterface
    interface AcquisitionFactory {
        YoutubeAskAcquisitionUseCase create(Version version, AcquisitionContext context, Runnable bootstrapConfirmed,
                BooleanSupplier normalizationAllowed);
    }

    private record Scope(UUID owner, String videoId) { }

    private final YoutubeRuntimeState state;
    private final Supplier<Optional<Version>> secrets;
    private final AcquisitionFactory acquisition;
    private final Clock clock;

    YoutubeSessionRuntime(YoutubeRuntimeState state, Supplier<Optional<Version>> secrets,
            AcquisitionFactory acquisition, Clock clock) {
        this.state = state;
        this.secrets = secrets;
        this.acquisition = acquisition;
        this.clock = clock;
    }

    @Override public Optional<Attempt> open() {
        try {
            var approval = state.rights().filter(rights -> rights.active(clock.instant()));
            if (approval.isEmpty()) return Optional.empty();
            return secrets.get().flatMap(version -> {
                var status = state.status(version.generation());
                if (status != SessionStatus.NEW && status != SessionStatus.READY) return Optional.empty();
                return Optional.of(new ActiveAttempt(version, status, approval.orElseThrow().authorizationRef()));
            });
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    private final class ActiveAttempt implements Attempt {
        private final Version version;
        private final SessionStatus initialStatus;
        private final String authorizationRef;
        private boolean used;
        private boolean bootstrapConfirmed;
        private boolean sessionExpired;
        private volatile boolean rightsLost;
        private Scope scope;

        private ActiveAttempt(Version version, SessionStatus initialStatus, String authorizationRef) {
            this.version = version;
            this.initialStatus = initialStatus;
            this.authorizationRef = authorizationRef;
        }

        @Override public String policyVersion() { return POLICY_VERSION; }

        @Override public boolean permits(UUID owner, Instant acceptedAt, String videoId) {
            var requested = new Scope(owner, videoId);
            if ((scope != null && !scope.equals(requested)) || authorized(requested).isEmpty()) return false;
            scope = requested;
            return true;
        }

        private Optional<Rights> authorized(Scope requested) {
            if (sessionExpired || rightsLost) return Optional.empty();
            var allowed = readAuthorization(requested);
            // An attempt that observed a revoked or unreadable policy cannot resume after a later read.
            if (scope != null && allowed.isEmpty()) rightsLost = true;
            return rightsLost ? Optional.empty() : allowed;
        }

        private Optional<Rights> readAuthorization(Scope requested) {
            try {
                return state.rights().filter(rights -> Objects.equals(authorizationRef, rights.authorizationRef())
                        && rights.allows(requested.owner(), clock.instant()) && rights.allowsVideo(requested.videoId()));
            } catch (RuntimeException unavailable) {
                return Optional.empty();
            }
        }

        private boolean normalizationAllowed() {
            return scope != null && authorized(scope).filter(Rights::normalizeText).isPresent();
        }

        @Override public boolean unrestrictedAccess(String videoId) {
            return scope != null && Objects.equals(scope.videoId(), videoId) && authorized(scope).isPresent();
        }

        @Override public YoutubeAskAcquisitionUseCase acquisition(AcquisitionContext context) {
            return command -> {
                if (used || !context.permitted().getAsBoolean() || context.cancelled().getAsBoolean()) return unavailable();
                used = true;
                String attempt = UUID.randomUUID().toString();
                try {
                    if (!state.begin(version.generation(), initialStatus, attempt)) return unavailable();
                    if (!context.permitted().getAsBoolean() || context.cancelled().getAsBoolean()) {
                        state.finish(version.generation(), attempt, initialStatus);
                        return unavailable();
                    }
                    var result = acquisition.create(version, context, () -> bootstrapConfirmed = true,
                            this::normalizationAllowed).acquire(command);
                    sessionExpired = result.status() == Status.SESSION_EXPIRED;
                    var outcome = sessionExpired ? SessionStatus.EXPIRED : bootstrapConfirmed ? SessionStatus.READY : initialStatus;
                    // An unconfirmed terminal write keeps the durable dispatch marker and closes this version.
                    return state.finish(version.generation(), attempt, outcome) ? result : unavailable();
                } catch (RuntimeException unavailable) {
                    return unavailable();
                }
            };
        }

        @Override public void expired() {
            // The pinned acquisition commits expiration before yielding the existing Worker slot.
        }
    }

    private static Result unavailable() { return new Result(Status.UNAVAILABLE, List.of()); }
}
