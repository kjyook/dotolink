package com.pinpop.extractionjob.application.service;

import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.application.port.out.YoutubeWorkerSlot;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.PrepareAsyncPlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.YoutubeSelectionSource;

/** One-message orchestration with an explicit response-unknown provider boundary. */
public final class ExtractionJobWorkerService implements RunExtractionJobUseCase {

	private static final Duration PROVIDER_BUDGET = Duration.ofSeconds(120);

	private final ExtractionJobWorkerStore jobs;
	private final PrepareAsyncPlaceCandidatesUseCase preparation;
	private final Clock clock;
    private com.pinpop.extractionjob.application.port.out.WorkerRunAdmission runAdmission =
            com.pinpop.extractionjob.application.port.out.WorkerRunAdmission.unrestricted();
    public ExtractionJobWorkerService withRunAdmission(com.pinpop.extractionjob.application.port.out.WorkerRunAdmission admission) {
        this.runAdmission = Objects.requireNonNull(admission); return this;
    }
    private boolean directAcquisitionEnabled;
    public ExtractionJobWorkerService withDirectAcquisition(boolean enabled) { this.directAcquisitionEnabled=enabled;return this; }
    private TikTokJobAcquisition tiktok;
    private YoutubeWorkerSession youtube;
    private YoutubeWorkerSlot youtubeSlot;

    public ExtractionJobWorkerService withYoutube(YoutubeWorkerSession session, YoutubeWorkerSlot slot) {
        this.youtube = Objects.requireNonNull(session);
        this.youtubeSlot = Objects.requireNonNull(slot);
        return this;
    }

    public ExtractionJobWorkerService withTikTok(TikTokJobAcquisition acquisition) {
        this.tiktok = acquisition;
        return this;
    }
    private boolean instagramOcrEnabled;
    private boolean tiktokOcrEnabled;

    public ExtractionJobWorkerService withTikTokCarouselOcr(boolean enabled) {
        this.tiktokOcrEnabled = enabled;
        return this;
    }
    public ExtractionJobWorkerService withInstagramOcr(boolean enabled) {
        this.instagramOcrEnabled = enabled;
        return this;
    }
    private final com.pinpop.apifycapacity.application.port.in.SharedRunCapacity capacity;
    private ExtractionJobObservation observation = ExtractionJobObservation.noOp();
    public ExtractionJobWorkerService withObservation(ExtractionJobObservation value) { this.observation = Objects.requireNonNull(value); return this; }
    private com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase quality;
    private com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase naver;
    private com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase naverProjection;
    public ExtractionJobWorkerService withNaver(com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase preparation,com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase projection){this.naver=preparation;this.naverProjection=projection;return this;}
    public ExtractionJobWorkerService withQuality(com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase value) { this.quality = value; return this; }

	public ExtractionJobWorkerService(
			ExtractionJobWorkerStore jobs,
			PrepareAsyncPlaceCandidatesUseCase preparation,
			Clock clock) {
        this(jobs, preparation, clock, legacyTestCapacity());
    }

    public ExtractionJobWorkerService(ExtractionJobWorkerStore jobs,
            PrepareAsyncPlaceCandidatesUseCase preparation, Clock clock,
            com.pinpop.apifycapacity.application.port.in.SharedRunCapacity capacity) {
        this.capacity = Objects.requireNonNull(capacity, "capacity");
		this.jobs = Objects.requireNonNull(jobs, "jobs");
		this.preparation = Objects.requireNonNull(preparation, "preparation");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

    /** Explicit compatibility seam for isolated pre-capacity service tests; bootstrap never uses it. */
    private static com.pinpop.apifycapacity.application.port.in.SharedRunCapacity legacyTestCapacity() {
        return new com.pinpop.apifycapacity.application.port.in.SharedRunCapacity() {
            public Mode mode() { return Mode.LEGACY; }
            public UUID awaitWorker(UUID job, Instant deadline) { throw new UnsupportedOperationException(); }
            public boolean armWorker(UUID ticket, UUID job, long fence, UUID lease) { return false; }
            public Permit awaitApi(Duration remaining) { throw new UnsupportedOperationException(); }
            public Permit workerPermit(UUID ticket) { throw new UnsupportedOperationException(); }
            public Permit legacyPermit() { throw new UnsupportedOperationException(); }
            public void cancelBeforeStart(UUID ticket) { }
        };
    }

    @Override public Outcome run(UUID jobId) {
        if (jobId == null) return Outcome.REJECT_NO_REQUEUE;
        try (var run = runAdmission.register()) {
        if (run == null) return Outcome.NACK_REQUEUE;
        return runAdmitted(jobId, run);
        }
    }

    private Outcome runAdmitted(UUID jobId, com.pinpop.extractionjob.application.port.out.WorkerRunAdmission.Run run) {
        var mode=capacity.mode();
        var naverEligibility = directAcquisitionEnabled || tiktok != null || youtube != null ? jobs.eligibility(jobId) : null;
        if (naverEligibility != null && naverEligibility.youtube()) {
            return switch (naverEligibility.kind()) {
                case IGNORE -> Outcome.ACK;
                case DEFER -> Outcome.NACK_REQUEUE;
                case RECONCILE -> reconcile(jobId, run);
                case ELIGIBLE -> runYoutube(jobId, run);
            };
        }
        if (naverEligibility != null && naverEligibility.tiktok()) {
            return switch (naverEligibility.kind()) {
                case IGNORE -> Outcome.ACK;
                case DEFER -> Outcome.NACK_REQUEUE;
                case RECONCILE, ELIGIBLE -> runClaimed(jobId, null, run);
            };
        }
        if (directAcquisitionEnabled) {
            var eligibility = naverEligibility;
            if(eligibility.resultProfile()==ExtractionResultProfile.NAVER_V1) {
                if(eligibility.kind()==ExtractionJobWorkerStore.EligibilityKind.IGNORE)return Outcome.ACK;
                if(eligibility.kind()==ExtractionJobWorkerStore.EligibilityKind.DEFER)return Outcome.NACK_REQUEUE;
                return runClaimed(jobId,null,run,true);
            }
        }
        if (mode==com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.LEGACY)
            return runClaimed(jobId, null, run);
        if (mode!=com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.SHARED)
            return Outcome.NACK_REQUEUE;
        var eligibility=jobs.eligibility(jobId);
        if (eligibility.kind()==ExtractionJobWorkerStore.EligibilityKind.IGNORE) return Outcome.ACK;
        if (eligibility.kind()==ExtractionJobWorkerStore.EligibilityKind.DEFER) return Outcome.NACK_REQUEUE;
        if (eligibility.kind()==ExtractionJobWorkerStore.EligibilityKind.RECONCILE) {
            return reconcile(jobId, run);
        }
        UUID ticket=null;
        try {
            ticket=capacity.awaitWorker(jobId,eligibility.processingDeadlineAt().minus(PROVIDER_BUDGET));
            return ticket==null ? Outcome.NACK_REQUEUE : runClaimed(jobId,ticket,run);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Outcome.NACK_REQUEUE;
        } finally { capacity.cancelBeforeStart(ticket); }
    }

    private Outcome reconcile(UUID jobId, com.pinpop.extractionjob.application.port.out.WorkerRunAdmission.Run run) {
        if (!run.enterClaim()) return Outcome.NACK_REQUEUE;
        var claim = jobs.claim(jobId);
        if (run.cancelled() || claim instanceof ExtractionJobWorkerStore.Defer) return Outcome.NACK_REQUEUE;
        if (claim instanceof ExtractionJobWorkerStore.Execute execute) {
            jobs.failAfterDispatch(execute.lease(), ExtractionJobFailureCode.PROCESSING_DEADLINE_EXCEEDED,
                    !execute.lease().youtube());
        }
        return Outcome.ACK;
    }

    private Outcome runYoutube(UUID jobId, com.pinpop.extractionjob.application.port.out.WorkerRunAdmission.Run run) {
        if (youtube == null || run.cancelled()) return Outcome.NACK_REQUEUE;
        try (var slot = youtubeSlot.tryAcquire()) {
            if (slot == null || run.cancelled()) return Outcome.NACK_REQUEUE;
            var attempt = youtube.open();
            if (attempt.isEmpty()) return Outcome.NACK_REQUEUE;
            return runClaimed(jobId, null, run, false, attempt.orElseThrow(), slot);
        }
    }

    private Outcome runClaimed(UUID jobId, UUID capacityTicket,
            com.pinpop.extractionjob.application.port.out.WorkerRunAdmission.Run run) { return runClaimed(jobId,capacityTicket,run,false); }
    private Outcome runClaimed(UUID jobId, UUID capacityTicket,
            com.pinpop.extractionjob.application.port.out.WorkerRunAdmission.Run run,boolean direct) {
        return runClaimed(jobId, capacityTicket, run, direct, null, null);
    }
    private Outcome runClaimed(UUID jobId, UUID capacityTicket,
            com.pinpop.extractionjob.application.port.out.WorkerRunAdmission.Run run, boolean direct,
            YoutubeWorkerSession.Attempt session, YoutubeWorkerSlot.Lease slot) {
        if (!run.enterClaim()) return Outcome.NACK_REQUEUE;
        long started = System.nanoTime();
        ExtractionJobWorkerStore.Claim claimed = this.jobs.claim(jobId);
        long claimedAt = System.nanoTime();
        if (run.cancelled()) return Outcome.NACK_REQUEUE;
        if (claimed instanceof ExtractionJobWorkerStore.Defer) return Outcome.NACK_REQUEUE;
        if (claimed instanceof ExtractionJobWorkerStore.Ignore) return Outcome.ACK;
        ExtractionJobWorkerStore.Lease lease = ((ExtractionJobWorkerStore.Execute) claimed).lease();
        ExtractionResultProfile profile = lease.resultProfile();
        if ((direct || lease.tiktok() || lease.youtube()) && profile != ExtractionResultProfile.NAVER_V1
                || lease.tiktok() && tiktok == null || lease.youtube() && session == null) {
            jobs.failAfterDispatch(lease,ExtractionJobFailureCode.INFRASTRUCTURE_UNAVAILABLE,true);return Outcome.ACK;
        }
        var youtubeAttempt = lease.youtube() ? new YoutubeJobAcquisition(session, slot, lease) : null;
        if (youtubeAttempt != null && !youtubeAttempt.permitted()) {
            jobs.failAfterDispatch(lease, ExtractionJobFailureCode.SOURCE_UNAVAILABLE, false);
            return Outcome.ACK;
        }
        observe(ExtractionJobObservation.Stage.CLAIM, profile, ExtractionJobObservation.Outcome.ACCEPTED, claimedAt - started);
        if (lease.acceptedAt() != null && lease.claimedAt() != null) {
            long queueNanos = Math.max(0, Duration.between(lease.acceptedAt(), lease.claimedAt()).toNanos());
            observe(ExtractionJobObservation.Stage.QUEUE_WAIT, profile, ExtractionJobObservation.Outcome.ACCEPTED, queueNanos);
        }
        Duration remaining = Duration.between(this.clock.instant(), lease.processingDeadlineAt());
        if (remaining.compareTo(PROVIDER_BUDGET) < 0) {
            this.jobs.failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_DEADLINE_EXCEEDED, true);

            return Outcome.ACK;
        }
        if (run.cancelled()) return Outcome.NACK_REQUEUE;
        long dispatchStarted = System.nanoTime();
        ExtractionJobWorkerStore.DispatchAdmission dispatch = this.jobs.admitProviderDispatch(lease);
        observe(ExtractionJobObservation.Stage.DISPATCH_CHECKPOINT, profile,
                dispatch == ExtractionJobWorkerStore.DispatchAdmission.STARTED ? ExtractionJobObservation.Outcome.ACCEPTED
                        : ExtractionJobObservation.Outcome.REJECTED, System.nanoTime() - dispatchStarted);
        if (dispatch == ExtractionJobWorkerStore.DispatchAdmission.BUDGET_EXHAUSTED) {

            return Outcome.ACK;
        }
        if (dispatch != ExtractionJobWorkerStore.DispatchAdmission.STARTED) return Outcome.NACK_REQUEUE;
        if (run.cancelled()) return Outcome.NACK_REQUEUE;
        // A delayed durable checkpoint cannot silently grant a fresh full provider budget.
        remaining = Duration.between(this.clock.instant(), lease.processingDeadlineAt());
        if (remaining.compareTo(PROVIDER_BUDGET) < 0) {
            this.jobs.failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_DEADLINE_EXCEEDED, true);

            return Outcome.ACK;
        }
        if (capacityTicket != null) {
            var armed=capacity.armWorkerOutcome(capacityTicket,lease.jobId(),lease.processingFence(),lease.leaseToken());
            if (armed != com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.WorkerArmOutcome.ARMED) {
                // The committed V12 reservation and marker are never refunded/reset. Only a
                // definite rejection proves a known nonstart; a lost DB response remains unknown.
                this.jobs.failAfterDispatch(lease,
                        armed == com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.WorkerArmOutcome.REJECTED
                                ? ExtractionJobFailureCode.INFRASTRUCTURE_UNAVAILABLE
                                : ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN,true);
                return Outcome.ACK;
            }
        }
        if (run.cancelled()) return Outcome.NACK_REQUEUE;
        long providerStarted = System.nanoTime();
        Instant pipelineDeadline = clock.instant().plus(PROVIDER_BUDGET);
        var pipelineTiming=profile==ExtractionResultProfile.NAVER_V1
                ?new ExtractionPipelineTiming(lease.jobId(),java.util.UUID.randomUUID(),profile,providerStarted,this.observation):null;
        boolean pipelineObserved = false;
        boolean failureObserved = false;
        long commitStarted = 0;
        ExtractionJobObservation.WorkerPhase phase = ExtractionJobObservation.WorkerPhase.COMMAND_SETUP;
        try (var fallback = new DeferredSourceFallback(capacity,lease,clock,run::cancelled)) {
            var attempted = java.util.EnumSet.noneOf(com.pinpop.placeresolution.application.port.in.PlaceResolutionProgressObserver.Stage.class);
            com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand.CancellationSignal cancellation =
                    lease.youtube() ? () -> run.cancelled() || !jobs.currentForYoutube(lease)
                            || !youtubeAttempt.permitted()
                        : lease.tiktok() ? () -> run.cancelled() || !jobs.currentForTikTok(lease) : run::cancelled;
            var command = new ResolvePlaceCandidatesCommand(capacityTicket == null ? lease.jobId().toString() : capacityTicket.toString(), lease.normalizedUrl(), cancellation,
                    PROVIDER_BUDGET, (stage, nanos) -> observe(switch (stage) {
                        case APIFY -> ExtractionJobObservation.Stage.APIFY;
                        case GEMINI -> ExtractionJobObservation.Stage.GEMINI;
                        case KAKAO -> ExtractionJobObservation.Stage.KAKAO;
                        case CACHE_HIT -> ExtractionJobObservation.Stage.CACHE_HIT;
                        case CACHE_MISS -> ExtractionJobObservation.Stage.CACHE_MISS;
                        case CACHE_WRITE -> ExtractionJobObservation.Stage.CACHE_WRITE;
                    }, profile, ExtractionJobObservation.Outcome.ATTEMPTED, nanos), stage -> {
                        if (!attempted.add(stage)) return;
                        try { this.jobs.recordProgress(lease, com.pinpop.extractionjob.domain.ExtractionProgressStage.valueOf(stage.name())); }
                        catch (RuntimeException observationFailure) {
                            // Optional progress storage cannot change provider outcomes or replay providers.
                        }
                    },pipelineTiming==null?com.pinpop.placeresolution.application.port.in.SourcePipelineObserver.NONE:pipelineTiming);
            ExtractionJobWorkerStore.Completion completed;
            phase = ExtractionJobObservation.WorkerPhase.PREPARATION;
            if (lease.resultProfile() == ExtractionResultProfile.NAVER_V1) {
                if(naver==null||naverProjection==null||lease.dataEpoch()==null)throw new IllegalStateException("Naver worker unavailable");
                com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase.Encoded encoded;
                if (lease.youtube()) {
                    var target = youtubeAttempt.video();
                    var source = new YoutubeSelectionSource("YOUTUBE", target.videoId(), target.canonicalUrl(),
                            "VIDEO", null, null);
                    var prepared = naver.prepareYoutube(lease.ownerId(), lease.dataEpoch(), command,
                            source, youtubeAttempt::acquire);
                    if (prepared.selection() != null && cancellation.isCancelled()) {
                        jobs.failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, false);
                        return Outcome.ACK;
                    }
                    pipelineTiming.finish(run::cancelled);
                    phase = ExtractionJobObservation.WorkerPhase.DURABLE_PROJECTION;
                    encoded = naverProjection.encodeYoutube(prepared);
                } else if (lease.tiktok()) {
                    var photoAdmission = ocrAdmission(lease, run::cancelled);
                    PrepareNaverPlaceCandidatesUseCase.TikTokAcquisition acquire =
                            (active, enterApifyStage) -> tiktok.prepareCaption(lease, pipelineDeadline,
                                    () -> !active.cancellation().isCancelled(), enterApifyStage, photoAdmission != null);
                    var prepared = photoAdmission == null
                            ? naver.prepareTikTok(lease.ownerId(), lease.dataEpoch(), command, acquire)
                            : naver.prepareTikTok(lease.ownerId(), lease.dataEpoch(), command, acquire, photoAdmission);
                    pipelineTiming.finish(run::cancelled);
                    phase = ExtractionJobObservation.WorkerPhase.DURABLE_PROJECTION;
                    encoded = naverProjection.encodeTikTok(lease.dataEpoch(), prepared);
                } else {
                    var prepared = direct ? naver.prepareNaver(lease.ownerId(), lease.dataEpoch(), command,
                            new PrepareNaverPlaceCandidatesUseCase.DirectAcquisition(fallback::acquire,
                                    ocrAdmission(lease, run::cancelled))) : naver.prepareNaver(lease.ownerId(), lease.dataEpoch(), command);
                    pipelineTiming.finish(run::cancelled);
                    phase = ExtractionJobObservation.WorkerPhase.DURABLE_PROJECTION;
                    encoded = naverProjection.encode(lease.dataEpoch(), prepared);
                }
                if(encoded.payload()==null&&java.util.Set.of("PROCESSING_OUTCOME_UNKNOWN","PROCESSING_DEADLINE_EXCEEDED","INFRASTRUCTURE_UNAVAILABLE").contains(encoded.outcome())) {
                    observe(ExtractionJobObservation.Stage.PROVIDER_PIPELINE,profile,ExtractionJobObservation.Outcome.FAILED,System.nanoTime()-providerStarted);
                    this.jobs.failAfterDispatch(lease,ExtractionJobFailureCode.valueOf(encoded.outcome()),encoded.retryable());return Outcome.ACK;
                }
                completed=durableNaver(lease.dataEpoch(),encoded);
            } else if (lease.resultProfile() == ExtractionResultProfile.QUALITY_V2) {
                var prepared = quality.prepareQuality(lease.ownerId(), command);
                phase = ExtractionJobObservation.WorkerPhase.DURABLE_PROJECTION;
                completed = durableQuality(prepared);
            } else {
                var prepared = this.preparation.prepare(command);
                phase = ExtractionJobObservation.WorkerPhase.DURABLE_PROJECTION;
                completed = durable(prepared);
            }
            observe(ExtractionJobObservation.Stage.PROVIDER_PIPELINE, profile, outcome(completed), System.nanoTime() - providerStarted);
            pipelineObserved = true;
            commitStarted = System.nanoTime();
            phase = ExtractionJobObservation.WorkerPhase.RESULT_COMMIT;
            if (run.cancelled()) {
                this.jobs.failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, !lease.youtube());
            } else if (youtubeAttempt != null && (completed.naver() != null || completed.outcome() == ExtractionJobWorkerStore.Outcome.NO_CANDIDATE)
                    ? this.jobs.completeYoutube(lease, completed, () -> !run.cancelled() && youtubeAttempt.permitted())
                    : this.jobs.complete(lease, completed)) {
                observe(ExtractionJobObservation.Stage.RESULT_COMMIT, profile, ExtractionJobObservation.Outcome.ATTEMPTED, System.nanoTime() - commitStarted);

            } else {
                observeFailure(profile, ExtractionJobObservation.WorkerFailure.COMPLETION_REJECTED,
                        phase, ExtractionJobObservation.WorkerCause.STORE_RETURNED_FALSE);
                failureObserved = true;
                this.jobs.failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, !lease.youtube());
                observe(ExtractionJobObservation.Stage.RESULT_COMMIT, profile, ExtractionJobObservation.Outcome.UNKNOWN, System.nanoTime() - commitStarted);

            }
        } catch (PrepareNaverPlaceCandidatesUseCase.InstagramAgeRestricted restricted) {
            if (run.cancelled()) return Outcome.NACK_REQUEUE;
            jobs.completeInstagramAgeRestriction(lease);
        } catch (RuntimeException failure) {
            // Provider cost may already exist. Never turn an unknown response into a retry.
            if (!failureObserved) observeFailure(profile, phase == ExtractionJobObservation.WorkerPhase.RESULT_COMMIT
                    ? ExtractionJobObservation.WorkerFailure.COMPLETION_EXCEPTION
                    : ExtractionJobObservation.WorkerFailure.PREPARATION_EXCEPTION, phase, directCause(failure), failureLocation(failure));
            if (!pipelineObserved)
                observe(ExtractionJobObservation.Stage.PROVIDER_PIPELINE, profile, ExtractionJobObservation.Outcome.UNKNOWN, System.nanoTime() - providerStarted);
            if (commitStarted != 0)
                observe(ExtractionJobObservation.Stage.RESULT_COMMIT, profile, ExtractionJobObservation.Outcome.UNKNOWN, System.nanoTime() - commitStarted);
            this.jobs.failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, !lease.youtube());

        } finally { if(pipelineTiming!=null)pipelineTiming.finish(run::cancelled); }
        return Outcome.ACK;
    }

    private void observeFailure(ExtractionResultProfile profile, ExtractionJobObservation.WorkerFailure reason,
            ExtractionJobObservation.WorkerPhase phase, ExtractionJobObservation.WorkerCause cause) {
        observeFailure(profile, reason, phase, cause, ExtractionJobObservation.FailureLocation.UNKNOWN);
    }
    private void observeFailure(ExtractionResultProfile profile, ExtractionJobObservation.WorkerFailure reason,
            ExtractionJobObservation.WorkerPhase phase, ExtractionJobObservation.WorkerCause cause,
            ExtractionJobObservation.FailureLocation location) {
        try { this.observation.workerFailure(profile, reason, phase, cause, location); }
        catch (RuntimeException ignored) { /* Diagnostics cannot change Job transitions. */ }
    }
    private static ExtractionJobObservation.FailureLocation failureLocation(RuntimeException failure) {
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (!frame.getClassName().startsWith("com.pinpop.")) continue;
            var component = switch (frame.getClassName().substring(frame.getClassName().lastIndexOf('.') + 1).split("\\$", 2)[0]) {
                case "NaverSourceResolutionService" -> ExtractionJobObservation.FailureComponent.NAVER_SOURCE;
                case "NaverEntryDiscoveryService", "NaverDiscoveryDispatcher" -> ExtractionJobObservation.FailureComponent.NAVER_DISCOVERY;
                case "NaverCandidateFactory" -> ExtractionJobObservation.FailureComponent.NAVER_CANDIDATE;
                case "NaverCandidateAuthorityService", "JdbcNeutralIdentityLookupStore" -> ExtractionJobObservation.FailureComponent.NAVER_IDENTITY;
                case "NeutralPlaceAccessService", "NaverExtractionAuthorityFactory" -> ExtractionJobObservation.FailureComponent.NAVER_ACCESS;
                case "NaverDurableSourceService" -> ExtractionJobObservation.FailureComponent.NAVER_DURABLE;
                case "JdbcExtractionJobWorkerStore" -> ExtractionJobObservation.FailureComponent.RESULT_STORE;
                case "NaverResultEnvelopeCodec" -> ExtractionJobObservation.FailureComponent.RESULT_CODEC;
                case "RecoveryJson" -> ExtractionJobObservation.FailureComponent.RECOVERY_CODEC;
                case "PlaceSourceInformation" -> ExtractionJobObservation.FailureComponent.SOURCE_INFORMATION;
                case "NaverPlaceLookup", "NaverPlaceCandidateResolutionResponse" -> ExtractionJobObservation.FailureComponent.LOOKUP_CONTRACT;
                case "NaverPlaceCandidate", "NaverPlaceSelection", "NaverPlaceObservation" -> ExtractionJobObservation.FailureComponent.CANDIDATE_CONTRACT;
                default -> ExtractionJobObservation.FailureComponent.OTHER_APPLICATION;
            };
            return new ExtractionJobObservation.FailureLocation(component, Math.max(0, Math.min(99_999, frame.getLineNumber())));
        }
        return ExtractionJobObservation.FailureLocation.UNKNOWN;
    }

    private static ExtractionJobObservation.WorkerCause directCause(RuntimeException failure) {
        if (failure instanceof java.util.concurrent.CancellationException)
            return ExtractionJobObservation.WorkerCause.CANCELLED;
        if (failure instanceof java.time.DateTimeException)
            return ExtractionJobObservation.WorkerCause.DATE_TIME;
        if (failure instanceof NullPointerException)
            return ExtractionJobObservation.WorkerCause.NULL_REFERENCE;
        if (failure instanceof IllegalArgumentException)
            return ExtractionJobObservation.WorkerCause.INVALID_ARGUMENT;
        if (failure instanceof IllegalStateException)
            return ExtractionJobObservation.WorkerCause.INVALID_STATE;
        return ExtractionJobObservation.WorkerCause.OTHER_RUNTIME;
    }

    private void observe(ExtractionJobObservation.Stage stage, ExtractionResultProfile profile,
            ExtractionJobObservation.Outcome outcome, long nanos) {
        try { this.observation.record(stage, profile, outcome, Math.max(0, nanos)); }
        catch (RuntimeException ignored) { /* A metrics backend cannot change Job transitions. */ }
    }

    private PrepareNaverPlaceCandidatesUseCase.OcrAdmission ocrAdmission(ExtractionJobWorkerStore.Lease lease,
            java.util.function.BooleanSupplier cancelled) {
        if (!(lease.tiktok() ? tiktokOcrEnabled : instagramOcrEnabled) || lease.leaseUntil() == null
                || lease.operation() != ExtractionJobOperation.EXTENSION_CREATE
                    && lease.operation() != ExtractionJobOperation.HOST_CREATE) return null;
        Instant deadline = lease.leaseUntil().isBefore(lease.processingDeadlineAt())
                ? lease.leaseUntil() : lease.processingDeadlineAt();
        return new PrepareNaverPlaceCandidatesUseCase.OcrAdmission(deadline,
                () -> !cancelled.getAsBoolean() && this.clock.instant().isBefore(deadline)
                    && (lease.tiktok() ? jobs.currentForTikTok(lease) : jobs.currentForInstagramOcr(lease)), cancelled);
    }

    private static ExtractionJobObservation.Outcome outcome(ExtractionJobWorkerStore.Completion completed) {
        return switch (completed.outcome()) {
            case READY -> completed.naver()!=null?(completed.naver().partial()?ExtractionJobObservation.Outcome.PARTIAL_READY:ExtractionJobObservation.Outcome.READY):completed.quality() != null && completed.quality().selection().places().stream()
                    .anyMatch(place -> place.lookup().candidates().isEmpty())
                    ? ExtractionJobObservation.Outcome.PARTIAL_READY : ExtractionJobObservation.Outcome.READY;
            case NO_CANDIDATE -> ExtractionJobObservation.Outcome.NO_CANDIDATE;
            default -> ExtractionJobObservation.Outcome.FAILED;
        };
    }

    private static ExtractionJobWorkerStore.Completion durableNaver(UUID epoch,com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase.Encoded encoded) {
        var ref=encoded.snapshotReference();var diagnostic=encoded.failureDiagnostic();
        var snapshot=ref==null?null:new ExtractionJobWorkerStore.SnapshotIdentity(ref.snapshotId(),ref.sourceContentSha256(),ref.extractionContractSha256(),ref.extractionOutputSha256(),encoded.observedAt());
        var data=encoded.payload()==null?null:new ExtractionJobWorkerStore.NaverData(epoch,encoded.payload(),encoded.candidateCount(),encoded.partial(),encoded.rightsBindings().stream()
                .map(r->new ExtractionJobWorkerStore.Right(r.source().name(),r.rightsProfileId(),r.rightsProfileDigest(),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline())).toList());
        return new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.valueOf(encoded.outcome()),encoded.retryable(),null,snapshot,null,data,
                diagnostic==null?null:com.pinpop.extractionjob.domain.NaverFailureDiagnostic.stored(diagnostic.stage().name(),diagnostic.code().name(),diagnostic.retryable()),encoded.autoSaveDecision().name(),
                encoded.captionFallback() == null ? null : durableNaver(epoch, encoded.captionFallback()));
    }

    private static ExtractionJobWorkerStore.Completion durableQuality(
            com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase.Prepared prepared) {
        if (!(prepared.result() instanceof com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase.Resolved resolved))
            return new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.RESULT_INVALID, false, null, null);
        var response = resolved.response();
        // A deadline can expire after some lookups succeeded. Preserve verified candidates
        // as a selectable result, with each failed row unchanged. Without any candidates,
        // accepted descriptions remain recoverable but the job keeps its failure status.
        boolean providerFailure = java.util.List.of("FAILED", "TIMED_OUT", "RATE_LIMITED").contains(response.status());
        boolean lookupFailure = providerFailure && !response.places().isEmpty() && prepared.candidates().isEmpty();
        boolean partialCandidates = providerFailure && !prepared.candidates().isEmpty();
        if (!lookupFailure && !partialCandidates && !java.util.List.of("READY", "PARTIAL", "NO_CANDIDATE", "SOURCE_INCOMPLETE").contains(response.status())) {
            var failed = response.places().stream().anyMatch(p -> java.util.List.of("FAILED", "TIMED_OUT", "RATE_LIMITED").contains(p.lookup().status().name()))
                    ? ExtractionJobWorkerStore.Outcome.PLACE_PROVIDER_UNAVAILABLE : ExtractionJobWorkerStore.Outcome.EXTRACTION_UNAVAILABLE;
            return new ExtractionJobWorkerStore.Completion(failed, response.retryable(), null, null);
        }
        var doc = response.document();
        var source = new com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff.Source(response.input().normalizedUrl(), "INSTAGRAM",
                doc == null ? "UNKNOWN" : doc.resolvedContentType().name(), doc == null || doc.previewImageUrl() == null ? null
                        : new com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff.PreviewObservation(doc.previewImageUrl(),
                            Instant.parse(doc.provenance().collectedAt()).getEpochSecond(), "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1"));
        var presentation = response.sourcePresentation();
        var sourceProjection = new com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM", source.normalizedUrl(),
                source.resolvedContentType(), doc == null ? null : doc.previewImageUrl(), presentation == null || presentation.title() == null ? "공유한 장소" : presentation.title(),
                presentation == null ? java.util.List.of() : presentation.tags().stream().map(t -> t.text()).toList());
        var selection = new com.pinpop.placeresolution.application.port.in.QualityPlaceSelection(sourceProjection,
                response.places().stream().map(p -> new com.pinpop.placeresolution.application.port.in.QualityPlaceSelection.Entry(p.placeContextId(),
                        field(p.placeName()), field(p.branchHint()), field(p.regionHint()), field(p.addressHint()), field(p.contextHint()), p.effectiveRegion(), p.regionStatus(),
                        p.lookup(), p.identityKind(), p.recovery(), p.sourceInformation())).toList(), response.recovery());
        var ref = prepared.snapshotReference();
        var identity = ref == null ? null : new ExtractionJobWorkerStore.SnapshotIdentity(ref.snapshotId(), ref.sourceContentSha256(), ref.extractionContractSha256(),
                ref.extractionOutputSha256(), prepared.candidates().isEmpty() ? Instant.EPOCH : Instant.ofEpochSecond(prepared.candidates().getFirst().providerObservedAt()));
        var outcome = lookupFailure ? ExtractionJobWorkerStore.Outcome.PLACE_PROVIDER_UNAVAILABLE
                : prepared.candidates().isEmpty() ? ExtractionJobWorkerStore.Outcome.NO_CANDIDATE : ExtractionJobWorkerStore.Outcome.READY;
        return new ExtractionJobWorkerStore.Completion(outcome, lookupFailure && response.retryable(), null, identity,
                new ExtractionJobWorkerStore.QualityData(selection, source, prepared.candidates()));
    }
    private static com.pinpop.placeresolution.application.port.in.QualityPlaceSelection.Field field(
            com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.NullableStringField field) {
        return new com.pinpop.placeresolution.application.port.in.QualityPlaceSelection.Field(field.value(), field.warningCodes().stream().map(Enum::name).toList());
    }

	private static ExtractionJobWorkerStore.Completion durable(
			com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution value) {
		ExtractionJobWorkerStore.Outcome outcome = ExtractionJobWorkerStore.Outcome.valueOf(
				value.outcome().name());
		if (outcome != ExtractionJobWorkerStore.Outcome.READY) {
			return new ExtractionJobWorkerStore.Completion(
					outcome, value.retryable(), null, null);
		}
		var source = value.selection().source();
		var selection = new ExtractionJobWorkerStore.Selection(
				new ExtractionJobWorkerStore.Source(source.platform(), source.normalizedUrl(),
						source.resolvedContentType(), source.previewImageUrl()),
				value.selection().places().stream().map(place ->
						new ExtractionJobWorkerStore.Place(
								place.placeContextId(), place.captionPlaceName(), place.status(),
								place.candidates().stream().map(candidate ->
										new ExtractionJobWorkerStore.Candidate(
												candidate.candidateId(), candidate.provider(),
												candidate.providerPlaceId(), candidate.placeName(),
												candidate.categoryName(), candidate.categoryGroupCode(),
												candidate.categoryGroupName(), candidate.phone(),
												candidate.addressName(), candidate.roadAddressName(),
												candidate.longitude(), candidate.latitude(),
												candidate.placeUrl(), candidate.providerRank(),
												candidate.regionMatch()))
										.toList()))
						.toList());
		var reference = value.snapshotReference();
		return new ExtractionJobWorkerStore.Completion(outcome, value.retryable(), selection,
				new ExtractionJobWorkerStore.SnapshotIdentity(
					reference.snapshotId(), reference.sourceContentSha256(),
					reference.extractionContractSha256(), reference.extractionOutputSha256(),
					reference.providerSnapshotObservedAt()));
	}
}
