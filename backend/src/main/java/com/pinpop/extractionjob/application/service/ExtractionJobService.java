package com.pinpop.extractionjob.application.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extraction.application.port.in.TikTokPostUrl;
import com.pinpop.extraction.application.port.in.YoutubeVideoUrl;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests.CallerInput;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests.EffectiveInput;

public final class ExtractionJobService implements ExtractionJobUseCase {

	private final ExtractionJobStore store;
	private final NormalizeInstagramUrlUseCase normalizer;
	private final ExtractionJobCursorCodec cursors;
	private final Clock clock;
	private final boolean accepting;
    private java.util.function.BooleanSupplier qualityAccepting = () -> false;
    public ExtractionJobService withQualityAcceptance(java.util.function.BooleanSupplier value) { this.qualityAccepting = value; return this; }
	private final boolean retentionAuthorized;
    private ExtractionJobObservation observation = ExtractionJobObservation.noOp();
    public ExtractionJobService withObservation(ExtractionJobObservation value) { observation = Objects.requireNonNull(value); return this; }

    private com.pinpop.extractionjob.application.port.out.NaverResultAuthority naverAuthority;
    private java.util.function.BooleanSupplier naverAccepting=()->false;
    public ExtractionJobService forNaver(com.pinpop.extractionjob.application.port.out.NaverResultAuthority authority,java.util.function.BooleanSupplier accepting){naverAuthority=Objects.requireNonNull(authority);naverAccepting=Objects.requireNonNull(accepting);return this;}
    private UUID epoch(UUID owner){return naverAuthority==null?null:naverAuthority.currentEpoch(owner,false);}

	public ExtractionJobService(ExtractionJobStore store,
			NormalizeInstagramUrlUseCase normalizer, ExtractionJobCursorCodec cursors,
			Clock clock, boolean accepting, boolean retentionAuthorized) {
		this.store = Objects.requireNonNull(store, "store");
		this.normalizer = Objects.requireNonNull(normalizer, "normalizer");
		this.cursors = Objects.requireNonNull(cursors, "cursors");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.accepting = accepting;
		this.retentionAuthorized = retentionAuthorized;
	}

	@Override
	public Result create(CreateCommand command) {
		if (command == null || command.ownerId() == null || command.sessionId() == null
				|| !v4(command.clientRequestId())) {
			return new Rejected(Reason.REQUEST_INVALID);
		}
        String normalized = normalizedUrl(command.submittedUrl());
        if (normalized == null) return new Rejected(Reason.REQUEST_INVALID);
		CallerInput caller = new CallerInput(command.ownerId(), command.clientRequestId(),
				ExtractionJobOperation.HOST_CREATE, null, submittedIdentity(command.submittedUrl(), normalized),
				command.deviceRegistrationId(), null, null, command.resultProfile(),command.hybridCompletion());
		EffectiveInput effective = new EffectiveInput(command.ownerId(), command.clientRequestId(),
				ExtractionJobOperation.HOST_CREATE, null, normalized,
				command.deviceRegistrationId(), null, null, null, command.resultProfile(),command.hybridCompletion());
		return admit(new ExtractionJobStore.AdmissionCommand(
				command.ownerId(), command.sessionId(), command.clientRequestId(),
				ExtractionJobOperation.HOST_CREATE, null, command.submittedUrl(),
				normalized, command.deviceRegistrationId(), null, null, null,
				caller, effective,
				this.clock.instant(), this.accepting, accepts(com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2),naverAuthority!=null&&naverAccepting.getAsBoolean()&&"neutral-v2".equals(command.placeContract()),command.sourceContract()),command.placeContract());
	}

	@Override
	public Result createFromExtension(ExtensionCreateCommand command) {
		if (command == null || command.ownerId() == null || command.sessionId() == null
				|| !v4(command.grantRowId()) || command.grantGeneration() < 1
				|| !v4(command.clientRequestId())
				|| (command.boundDeviceId() == null) != (command.boundDeviceGeneration() == null)) {
			return new Rejected(Reason.REQUEST_INVALID);
		}
        String normalized = normalizedUrl(command.submittedUrl());
        if (normalized == null) return new Rejected(Reason.REQUEST_INVALID);
		CallerInput caller = new CallerInput(command.ownerId(), command.clientRequestId(),
				ExtractionJobOperation.EXTENSION_CREATE, null, submittedIdentity(command.submittedUrl(), normalized), null,
				command.grantRowId(), command.grantGeneration(), command.resultProfile(),command.hybridCompletion());
		EffectiveInput effective = new EffectiveInput(command.ownerId(), command.clientRequestId(),
				ExtractionJobOperation.EXTENSION_CREATE, null, normalized,
				command.boundDeviceId(), command.boundDeviceGeneration(), command.grantRowId(),
				command.grantGeneration(), command.resultProfile(),command.hybridCompletion());
		return admit(new ExtractionJobStore.AdmissionCommand(
				command.ownerId(), command.sessionId(), command.clientRequestId(),
				ExtractionJobOperation.EXTENSION_CREATE, null, command.submittedUrl(),
				normalized, command.boundDeviceId(), command.grantRowId(),
				command.grantGeneration(), command.boundDeviceGeneration(), caller, effective,
				this.clock.instant(), this.accepting, accepts(com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2),naverAuthority!=null&&naverAccepting.getAsBoolean()&&"neutral-v2".equals(command.placeContract()),command.sourceContract()),command.placeContract());
	}

	@Override
	public Result retry(RetryCommand command) {
		if (command == null || command.ownerId() == null || command.sessionId() == null
				|| !v4(command.parentJobId()) || !v4(command.clientRequestId())) {
			return new Rejected(Reason.REQUEST_INVALID);
		}
		// Parent state and its encrypted URL are opened by the admission transaction only after
		// the caller-HMAC replay lookup. That ordering is a security contract, not an optimization.
		CallerInput caller = new CallerInput(command.ownerId(), command.clientRequestId(),
				ExtractionJobOperation.RETRY, command.parentJobId(), null,
				command.deviceRegistrationId(), null, null, command.resultProfile());
		EffectiveInput effective = new EffectiveInput(command.ownerId(), command.clientRequestId(),
				ExtractionJobOperation.RETRY, command.parentJobId(), "",
				command.deviceRegistrationId(), null, null, null, command.resultProfile());
		return admit(new ExtractionJobStore.AdmissionCommand(
				command.ownerId(), command.sessionId(), command.clientRequestId(),
				ExtractionJobOperation.RETRY, command.parentJobId(), null, null,
				command.deviceRegistrationId(), null, null, null, caller, effective,
				this.clock.instant(),
				this.accepting, accepts(com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2),naverAuthority!=null&&naverAccepting.getAsBoolean()&&"neutral-v2".equals(command.placeContract()),command.sourceContract()),command.placeContract());
	}

	@Override
	public Result get(UUID ownerId, UUID jobId) {
        return get(ownerId, jobId, false);
    }

    @Override
    public Result get(UUID ownerId, UUID jobId, boolean includeTikTok) {
        return get(ownerId, jobId, SocialSourceContract.tiktok(includeTikTok));
    }

    @Override
    public Result get(UUID ownerId, UUID jobId, SocialSourceContract contract) {
		if (ownerId == null || !v4(jobId)) return new Rejected(Reason.NOT_FOUND);
		UUID epoch=epoch(ownerId);
        if(retired(ownerId,jobId,epoch,contract))return new Rejected(Reason.PLACE_DATA_EPOCH_EXPIRED);
        if (epoch != null) requireReader(ownerId, epoch, jobId, contract);
        return (epoch==null?this.store.find(ownerId,jobId).filter(r->r.resultProfile()!=com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1):(contract.includesYoutube() ? store.findNaver(ownerId,epoch,jobId,contract) : store.findNaver(ownerId,epoch,jobId,contract.includesTikTok())))
				.<Result>map(record -> projectionUnavailable(record)
						? new Rejected(Reason.FEATURE_UNAVAILABLE)
						: singleRead(ownerId, record.project(this.clock.instant())))
				.orElseGet(() -> new Rejected(Reason.NOT_FOUND));
	}

	@Override
	public Result getProgress(UUID ownerId, UUID jobId) {
        return getProgress(ownerId, jobId, false);
    }

    @Override
    public Result getProgress(UUID ownerId, UUID jobId, boolean includeTikTok) {
        return getProgress(ownerId, jobId, SocialSourceContract.tiktok(includeTikTok));
    }

    @Override
    public Result getProgress(UUID ownerId, UUID jobId, SocialSourceContract contract) {
		if (ownerId == null || !v4(jobId)) return new Rejected(Reason.NOT_FOUND);
		UUID epoch=epoch(ownerId);
        if(retired(ownerId,jobId,epoch,contract))return new Rejected(Reason.PLACE_DATA_EPOCH_EXPIRED);
        if (epoch != null) requireReader(ownerId, epoch, jobId, contract);
        return (epoch==null?this.store.findProgress(ownerId,jobId).filter(r->r.job().resultProfile()!=com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1):(contract.includesYoutube() ? store.findNaverProgress(ownerId,epoch,jobId,contract) : store.findNaverProgress(ownerId,epoch,jobId,contract.includesTikTok()))).<Result>map(progress -> {
			if (projectionUnavailable(progress.job())) return new Rejected(Reason.FEATURE_UNAVAILABLE);
			var job = progress.job().project(this.clock.instant());
			var found = singleRead(ownerId, job);
			return progress.available() ? new ProgressFound(found,
					com.pinpop.extractionjob.domain.ExtractionProgressStage.project(job.status(), progress.stage())) : found;
		}).orElseGet(() -> new Rejected(Reason.NOT_FOUND));
	}

    private Found singleRead(UUID ownerId, com.pinpop.extractionjob.domain.ExtractionJobView job) {
        boolean ageRestricted = retentionAuthorized && job.dataEpoch() != null
                && job.status() == com.pinpop.extractionjob.domain.ExtractionJobStatus.FAILED
                && job.failureCode() == com.pinpop.extractionjob.domain.ExtractionJobFailureCode.SOURCE_UNAVAILABLE
                && !job.retryable() && store.hasInstagramAgeRestriction(ownerId, job.dataEpoch(), job.jobId(), job.revision());
        return new Found(job, false, ageRestricted);
    }

	@Override
	public ListResult list(UUID ownerId, int limit, String cursor) {
        return list(ownerId, limit, cursor, false);
    }

    @Override
    public ListResult list(UUID ownerId, int limit, String cursor, boolean includeTikTok) {
        return list(ownerId, limit, cursor, SocialSourceContract.tiktok(includeTikTok));
    }

    @Override
    public ListResult list(UUID ownerId, int limit, String cursor, SocialSourceContract contract) {
		if (ownerId == null || limit < 1 || limit > 50) return ListResult.failed(Reason.REQUEST_INVALID);
		UUID epoch=epoch(ownerId);if (epoch != null) requireReader(ownerId, epoch, null, contract);
        String context=epoch==null?null:"NAVER_V1:"+epoch+(contract.wire() == null ? "" : ":" + contract.wire());
        ExtractionJobStore.Cursor after = null;
		try {
			if (cursor != null) after = this.cursors.decode(ownerId, cursor,context);
		}
        catch(ExtractionJobCursorCodec.EpochExpired expired){return ListResult.failed(Reason.PLACE_DATA_EPOCH_EXPIRED);}
		catch (IllegalArgumentException exception) {
			return ListResult.failed(Reason.REQUEST_INVALID);
		}
		ExtractionJobStore.Page page = epoch==null?this.store.list(ownerId,limit+1,after):(contract.includesYoutube() ? store.listNaver(ownerId,epoch,limit+1,after,contract) : store.listNaver(ownerId,epoch,limit+1,after,contract.includesTikTok()));
		var records = page.items().stream().limit(limit).toList();
		if (records.stream().anyMatch(this::projectionUnavailable)) {
			return ListResult.failed(Reason.FEATURE_UNAVAILABLE);
		}
		String next = null;
		if (page.items().size() > limit && !records.isEmpty()) {
			var last = records.getLast();
			next = this.cursors.encode(ownerId,
					new ExtractionJobStore.Cursor(last.acceptedAt(), last.jobId()),context);
		}
		return new ListResult(records.stream().map(record -> record.project(this.clock.instant()))
				.toList(), next, null,epoch);
	}

	@Override
	public Result dismiss(UUID ownerId, UUID jobId) {
        return dismiss(ownerId, jobId, false);
    }

    @Override
    public Result dismiss(UUID ownerId, UUID jobId, boolean includeTikTok) {
        return dismiss(ownerId, jobId, SocialSourceContract.tiktok(includeTikTok));
    }

    @Override
    public Result dismiss(UUID ownerId, UUID jobId, SocialSourceContract contract) {
		if (ownerId == null || !v4(jobId)) return new Rejected(Reason.NOT_FOUND);
		UUID epoch=epoch(ownerId);
        if(retired(ownerId,jobId,epoch,contract))return new Rejected(Reason.PLACE_DATA_EPOCH_EXPIRED);
        if (epoch != null) requireReader(ownerId, epoch, jobId, contract);
        if (!(epoch==null?this.store.find(ownerId,jobId).filter(r->r.resultProfile()!=com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1).isPresent()&&this.store.dismiss(ownerId,jobId,this.clock.instant()):(contract.includesYoutube() ? store.dismissNaver(ownerId,epoch,jobId,this.clock.instant(),contract) : store.dismissNaver(ownerId,epoch,jobId,this.clock.instant(),contract.includesTikTok())))) {
            if(epoch!=null&&(!epoch.equals(epoch(ownerId))||retired(ownerId,jobId,epoch,contract)))return new Rejected(Reason.PLACE_DATA_EPOCH_EXPIRED);
			return new Rejected(Reason.NOT_FOUND);
		}
		return get(ownerId, jobId, contract);
	}

    private String normalizedUrl(String submitted) {
        var youtube = YoutubeVideoUrl.parse(submitted);
        if (youtube.isPresent()) return youtube.orElseThrow().canonicalUrl();
        var tiktok = TikTokPostUrl.parse(submitted);
        // The store must compare an accepted key before rejecting new requests without the source selector.
        if (tiktok.isPresent()) return tiktok.orElseThrow().normalizedUrl();
        return normalizer.normalize(submitted) instanceof NormalizeInstagramUrlUseCase.Accepted accepted
                ? accepted.target().normalizedUrl() : null;
    }

    private static String submittedIdentity(String submitted, String normalized) {
        return TikTokPostUrl.parse(normalized).isPresent() ? normalized : submitted;
    }

    private void requireReader(UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        if (contract.includesYoutube()) store.requireNaverReader(owner, epoch, job, contract);
        else store.requireNaverReader(owner, epoch, job, contract.includesTikTok());
    }

    private boolean retired(UUID owner, UUID job, UUID epoch, SocialSourceContract contract) {
        if (epoch == null) return false;
        return switch (contract) {
            case SOCIAL_V2 -> store.isNaverRetired(owner, epoch, job, contract);
            case TIKTOK_V1 -> store.isNaverRetired(owner, epoch, job, true);
            default -> store.isNaverRetired(owner, epoch, job);
        };
    }
    private Result admit(ExtractionJobStore.AdmissionCommand command,String contract){
        if (command.sourceContract().wire() != null && (command.caller().resultProfile() != ExtractionResultProfile.NAVER_V1
                || !"neutral-v2".equals(contract))) return new Rejected(Reason.PLACE_CONTRACT_REQUIRED);
        if(command.caller().resultProfile()==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1
                && !"neutral-v1".equals(contract) && !"neutral-v2".equals(contract))return new Rejected(Reason.PLACE_CONTRACT_REQUIRED);
        var result=admit(command);
        return command.caller().resultProfile()==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1&&!"neutral-v2".equals(contract)&&result instanceof Rejected rejected&&rejected.reason()==Reason.FEATURE_UNAVAILABLE?new Rejected(Reason.PLACE_CONTRACT_REQUIRED):result;
    }
    private Result admit(ExtractionJobStore.AdmissionCommand command) {
        long started = System.nanoTime();
        ExtractionJobObservation.Outcome outcome = ExtractionJobObservation.Outcome.UNKNOWN;
        try {
            var admitted = store.admit(command);
            outcome = admitted instanceof ExtractionJobStore.Accepted ? ExtractionJobObservation.Outcome.ACCEPTED
                    : admitted instanceof ExtractionJobStore.Replay ? ExtractionJobObservation.Outcome.REPLAY
                    : ExtractionJobObservation.Outcome.REJECTED;
            return admission(admitted);
        } finally {
            try { observation.record(ExtractionJobObservation.Stage.ADMISSION_COMMIT, command.caller().resultProfile(), outcome, System.nanoTime()-started); }
            catch (RuntimeException ignored) { /* No change to committed admission or its response. */ }
        }
    }

	private Result admission(ExtractionJobStore.Admission result) {
		return switch (result) {
			case ExtractionJobStore.Accepted accepted ->
					project(accepted.job(), true);
			case ExtractionJobStore.Replay replay ->
					project(replay.job(), true);
			case ExtractionJobStore.Rejected rejected -> new Rejected(rejected.reason(), rejected.userQuota());
		};
	}

	private Result project(com.pinpop.extractionjob.domain.ExtractionJobRecord record,
			boolean accepted) {
		return projectionUnavailable(record) ? new Rejected(Reason.FEATURE_UNAVAILABLE)
				: new Found(record.project(this.clock.instant()), accepted);
	}

	private boolean projectionUnavailable(com.pinpop.extractionjob.domain.ExtractionJobRecord record) {
		return !this.retentionAuthorized && !record.tombstoned()
				&& this.clock.instant().isBefore(record.expiresAt())
				&& record.retentionRevokedAt() == null
				&& (record.status() == com.pinpop.extractionjob.domain.ExtractionJobStatus.QUEUED
						|| record.status() == com.pinpop.extractionjob.domain.ExtractionJobStatus.PROCESSING
						|| record.status() == com.pinpop.extractionjob.domain.ExtractionJobStatus.READY
                        || record.status() == com.pinpop.extractionjob.domain.ExtractionJobStatus.NO_CANDIDATE);
	}

    private boolean accepts(com.pinpop.extractionjob.domain.ExtractionResultProfile profile) { return this.accepting && (profile == com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1 || this.qualityAccepting.getAsBoolean()); }

	private static boolean v4(UUID value) {
		return value != null && value.version() == 4 && value.variant() == 2
				&& value.toString().equals(value.toString().toLowerCase(java.util.Locale.ROOT));
	}
}
