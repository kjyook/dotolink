package com.pinpop.extractionjob.api;

import java.time.Clock;
import java.util.UUID;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.ObserveExtractionJobAdmissionUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController

public final class ExtractionJobController {

	private static final Logger LOGGER = LoggerFactory.getLogger(ExtractionJobController.class);

	private final ObjectProvider<ExtractionJobUseCase> useCases;
	private final ObjectProvider<ExtractionJobResultUseCase> resultUseCases;
	private final Clock clock;
    @Autowired(required=false)
    private ObjectProvider<com.pinpop.extractionjob.application.port.in.ReadExtractionCompletionUseCase> completions;

    private final ObserveExtractionJobAdmissionUseCase observation;

    @Autowired(required=false)
    @org.springframework.beans.factory.annotation.Qualifier("naverExtractionJobUseCase")
    private ObjectProvider<com.pinpop.extractionjob.application.port.in.NaverExtractionJobUseCase> naverUseCases;

    public ExtractionJobController(ObjectProvider<ExtractionJobUseCase> useCases,
            ObjectProvider<ExtractionJobResultUseCase> resultUseCases, Clock clock) {
        this(useCases, resultUseCases, clock, ObserveExtractionJobAdmissionUseCase.noOp());
    }

    @Autowired
    public ExtractionJobController(ObjectProvider<ExtractionJobUseCase> useCases,
            ObjectProvider<ExtractionJobResultUseCase> resultUseCases, Clock clock,
            ObserveExtractionJobAdmissionUseCase observation) {
        this.useCases = useCases;
        this.resultUseCases = resultUseCases;
        this.clock = clock;
        this.observation = observation;
    }

	@PostMapping({"/api/v1/extraction-jobs", "/api/v2/extraction-jobs", "/api/v3/extraction-jobs"})
	public ResponseEntity<byte[]> create(HttpServletRequest request, Authentication authentication) {
        return observeAdmission(observationProfile(request), () -> {
		RequestPrincipal principal = principal(authentication);
		ExtractionJobUseCase useCase = available(request);
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (malformedPlaceContract(request)) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
        if (sourceContractRequired(request)) return problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED);
		var decoded = ExtractionJobRequestDecoder.create(request);
		if (decoded instanceof ExtractionJobRequestDecoder.MutationRejected rejected) return problem(rejected.problem());
		var accepted = (ExtractionJobRequestDecoder.MutationAccepted) decoded;
		return result(request,principal.userId(),useCase.create(new ExtractionJobUseCase.CreateCommand(principal.userId(),
				principal.sessionId(), accepted.url(), accepted.clientRequestId(),
				accepted.deviceRegistrationId(), profile(request),placeContract(request),ExtractionCompletionHeader.hybrid(request),SourceContractHeader.read(request))), 202);
        });
	}

	@GetMapping({"/api/v1/extraction-jobs","/api/v3/extraction-jobs"})
	public ResponseEntity<byte[]> list(HttpServletRequest request, Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		ExtractionJobUseCase useCase = available(request);
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if(malformedPlaceContract(request))return problem(ExtractionJobProblemCode.REQUEST_INVALID);
        if (sourceContractRequired(request)) return problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED);
		var decoded = ExtractionJobRequestDecoder.list(request);
		if (!(decoded instanceof ExtractionJobRequestDecoder.ListAccepted accepted)) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		try {
		var result = switch (SourceContractHeader.read(request)) {
            case SOCIAL_V2 -> useCase.list(principal.userId(), accepted.limit(), accepted.cursor(), SocialSourceContract.SOCIAL_V2);
            case TIKTOK_V1 -> useCase.list(principal.userId(), accepted.limit(), accepted.cursor(), true);
            default -> useCase.list(principal.userId(), accepted.limit(), accepted.cursor());
        };
		if (result.failure() != null) return problem(code(result.failure()));
		if(ExtractionCompletionHeader.hybrid(request))return SourceContractHeader.echo(request, ExtractionJobHttpResponses.hybridList(result.dataEpoch(),result.items(),result.nextCursor(),j->completion(principal.userId(),j,SourceContractHeader.read(request)),clock));
		return SourceContractHeader.echo(request, naver(request)?ExtractionJobHttpResponses.neutralList(result.dataEpoch(),result.items(),result.nextCursor(),clock):ExtractionJobHttpResponses.list(result.items(), result.nextCursor(), this.clock));
        } catch (RuntimeException failure) { return readFailure(ReadStage.LIST, failure); }
	}

	@GetMapping({"/api/v1/extraction-jobs/{jobId}","/api/v3/extraction-jobs/{jobId}"})
	public ResponseEntity<byte[]> get(@PathVariable String jobId, HttpServletRequest request,
			Authentication authentication) {
		return owned(request, authentication, jobId);
	}

	@GetMapping({"/api/v1/extraction-jobs/{jobId}/result", "/api/v2/extraction-jobs/{jobId}/result","/api/v3/extraction-jobs/{jobId}/result"})
	public ResponseEntity<byte[]> result(@PathVariable String jobId, HttpServletRequest request,
			Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		ExtractionJobResultUseCase useCase = resultAvailable();
		UUID id = ExtractionJobRequestDecoder.pathUuid(jobId);
		boolean successor = request.getRequestURI().startsWith("/api/v2/");
		String profile = naver(request)?"NAVER_V1":successor ? "QUALITY_V2" : "LEGACY_V1";
		if (principal == null || useCase == null) {
			LOGGER.warn("extraction_result_read profile={} job_id={} outcome=REJECTED reason=FEATURE_UNAVAILABLE principal_available={} use_case_available={}",
					profile, id, principal != null, useCase != null);
			return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		}
		if (id == null) {
			LOGGER.warn("extraction_result_read profile={} outcome=REJECTED reason=NOT_FOUND invalid_job_id=true", profile);
			return problem(ExtractionJobProblemCode.NOT_FOUND);
		}
		if (malformedPlaceContract(request) || !ExtractionJobRequestDecoder.item(request)) {
			LOGGER.warn("extraction_result_read profile={} job_id={} outcome=REJECTED reason=REQUEST_INVALID", profile, id);
			return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		}
        if (sourceContractRequired(request)) return problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED);
        try {
        var result = naver(request) ? switch (SourceContractHeader.read(request)) {
            case SOCIAL_V2 -> useCase.readV3(principal.userId(), id, placeContract(request), SocialSourceContract.SOCIAL_V2);
            case TIKTOK_V1 -> useCase.readV3(principal.userId(), id, placeContract(request), true);
            default -> useCase.readV3(principal.userId(), id, placeContract(request));
        } : successor ? useCase.readV2(principal.userId(), id) : useCase.read(principal.userId(), id);
        if(result instanceof ExtractionJobResultUseCase.NaverFound found)return SourceContractHeader.echo(request, ExtractionCompletionHeader.hybrid(request)?ExtractionJobHttpResponses.hybridSelection(found,completion(principal.userId(),found.job().job(),SourceContractHeader.read(request)),clock):ExtractionJobHttpResponses.neutralSelection(found,clock));
		if (result instanceof ExtractionJobResultUseCase.QualityFound found) {
			LOGGER.info("extraction_result_read profile={} job_id={} outcome=FOUND places={} candidates={} proof_present={}",
					profile, id, found.selection().places().size(), found.selection().candidateCount(), found.saveProof() != null);
			return ExtractionJobHttpResponses.qualitySelection(found, this.clock);
		}
		if (result instanceof ExtractionJobResultUseCase.Found found) {
			int candidateCount = found.selection().places().stream().mapToInt(place -> place.candidates().size()).sum();
			LOGGER.info("extraction_result_read profile={} job_id={} outcome=FOUND places={} candidates={} proof_present={}",
					profile, id, found.selection().places().size(), candidateCount, found.saveProof() != null);
			return successor ? ExtractionJobHttpResponses.legacySelectionV2(found, this.clock) : ExtractionJobHttpResponses.selection(found, this.clock);
		}
		var rejected = (ExtractionJobResultUseCase.Rejected) result;
		LOGGER.warn("extraction_result_read profile={} job_id={} outcome=REJECTED reason={}", profile, id, rejected.reason());
		return problem(resultCode(rejected.reason()));
        } catch (RuntimeException failure) { return readFailure(ReadStage.RESULT, failure); }
	}

	@PostMapping({"/api/v1/extraction-jobs/{jobId}/retries", "/api/v2/extraction-jobs/{jobId}/retries","/api/v3/extraction-jobs/{jobId}/retries"})
	public ResponseEntity<byte[]> retry(@PathVariable String jobId, HttpServletRequest request,
			Authentication authentication) {
        return observeAdmission(observationProfile(request), () -> {
		RequestPrincipal principal = principal(authentication);
		ExtractionJobUseCase useCase = available(request);
		UUID id = ExtractionJobRequestDecoder.pathUuid(jobId);
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (id == null) return problem(ExtractionJobProblemCode.NOT_FOUND);
		if (malformedPlaceContract(request)) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
        if (sourceContractRequired(request)) return problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED);
		var decoded = ExtractionJobRequestDecoder.retry(request);
		if (decoded instanceof ExtractionJobRequestDecoder.MutationRejected rejected) return problem(rejected.problem());
		var accepted = (ExtractionJobRequestDecoder.MutationAccepted) decoded;
		return result(request,principal.userId(),useCase.retry(new ExtractionJobUseCase.RetryCommand(principal.userId(),
				principal.sessionId(), id, accepted.clientRequestId(), accepted.deviceRegistrationId(), profile(request),placeContract(request),ExtractionCompletionHeader.hybrid(request),SourceContractHeader.read(request))), 202);
        });
	}

	@PutMapping({"/api/v1/extraction-jobs/{jobId}/dismissal","/api/v3/extraction-jobs/{jobId}/dismissal"})
	public ResponseEntity<byte[]> dismiss(@PathVariable String jobId, HttpServletRequest request,
			Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		ExtractionJobUseCase useCase = available(request);
		UUID id = ExtractionJobRequestDecoder.pathUuid(jobId);
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (id == null) return problem(ExtractionJobProblemCode.NOT_FOUND);
		if(malformedPlaceContract(request))return problem(ExtractionJobProblemCode.REQUEST_INVALID);
        if (sourceContractRequired(request)) return problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED);
		var decoded = ExtractionJobRequestDecoder.dismissal(request);
		if (decoded instanceof ExtractionJobRequestDecoder.DismissalRejected rejected) return problem(rejected.problem());
		var result = switch (SourceContractHeader.read(request)) {
            case SOCIAL_V2 -> useCase.dismiss(principal.userId(), id, SocialSourceContract.SOCIAL_V2);
            case TIKTOK_V1 -> useCase.dismiss(principal.userId(), id, true);
            default -> useCase.dismiss(principal.userId(), id);
        };
		if (result instanceof ExtractionJobUseCase.Rejected rejected) return problem(code(rejected.reason()));
		return SourceContractHeader.echo(request, ExtractionJobHttpResponses.noContent(this.clock));
	}

    static boolean sourceContractRequired(HttpServletRequest request) {
        return SourceContractHeader.tiktok(request) && !"neutral-v2".equals(placeContract(request));
    }

    static boolean malformedPlaceContract(HttpServletRequest request) {
        return SourceContractHeader.invalid(request) || ExtractionCompletionHeader.invalid(request) || (ExtractionCompletionHeader.hybrid(request) && !naver(request))
            || naver(request) && parsedPlaceContract(request) == PlaceContractHeader.MALFORMED;
    }
    static String placeContract(HttpServletRequest request) {
        if (!naver(request)) return null;
        var contract = parsedPlaceContract(request);
        return contract.negotiated() ? contract.wire() : null;
    }
    private static PlaceContractHeader parsedPlaceContract(HttpServletRequest request) {
        return PlaceContractHeader.parse(java.util.Collections.list(request.getHeaders(PlaceContractHeader.NAME)));
    }
    private static ObserveExtractionJobAdmissionUseCase.Profile observationProfile(HttpServletRequest request) {
        return naver(request)?ObserveExtractionJobAdmissionUseCase.Profile.NAVER_V1:request.getRequestURI().startsWith("/api/v2/") ? ObserveExtractionJobAdmissionUseCase.Profile.QUALITY_V2
                : ObserveExtractionJobAdmissionUseCase.Profile.LEGACY_V1;
    }

    private ResponseEntity<byte[]> observeAdmission(ObserveExtractionJobAdmissionUseCase.Profile profile,
            java.util.function.Supplier<ResponseEntity<byte[]>> action) {
        long started = System.nanoTime();
        try {
            ResponseEntity<byte[]> response = action.get();
            try {
                this.observation.record(profile,
                    ExtractionJobAdmissionOutcomes.fromHttpStatus(response.getStatusCode().value()), System.nanoTime() - started);
            } catch (RuntimeException ignored) { /* Metrics never change the HTTP result. */ }
            return response;
        } catch (RuntimeException failure) {
            try { this.observation.record(profile,
                    ObserveExtractionJobAdmissionUseCase.Outcome.UNKNOWN, System.nanoTime() - started); }
            catch (RuntimeException ignored) { }
            throw failure;
        }
    }

    private static com.pinpop.extractionjob.domain.ExtractionResultProfile profile(HttpServletRequest request) { return naver(request)?com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1:request.getRequestURI().startsWith("/api/v2/") ? com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2 : com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1; }

	private ResponseEntity<byte[]> owned(HttpServletRequest request, Authentication authentication,
			String jobId) {
		RequestPrincipal principal = principal(authentication);
		ExtractionJobUseCase useCase = available(request);
		UUID id = ExtractionJobRequestDecoder.pathUuid(jobId);
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (id == null) return problem(ExtractionJobProblemCode.NOT_FOUND);
		if (malformedPlaceContract(request) || !ExtractionJobRequestDecoder.item(request)) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
        if (sourceContractRequired(request)) return problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED);
		var values = java.util.Collections.list(request.getHeaders("X-PinPop-Extraction-Progress"));
		if (!values.isEmpty() && (values.size() != 1 || !"stages-v1".equals(values.getFirst()))) {
			return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		}
		try {
			var response = switch (SourceContractHeader.read(request)) {
                case SOCIAL_V2 -> values.isEmpty() ? useCase.get(principal.userId(), id, SocialSourceContract.SOCIAL_V2)
                        : useCase.getProgress(principal.userId(), id, SocialSourceContract.SOCIAL_V2);
                case TIKTOK_V1 -> values.isEmpty() ? useCase.get(principal.userId(), id, true) : useCase.getProgress(principal.userId(), id, true);
                default -> values.isEmpty() ? useCase.get(principal.userId(), id) : useCase.getProgress(principal.userId(), id);
            };
            var http = result(request, principal.userId(), response, 200);
            var found = response instanceof ExtractionJobUseCase.ProgressFound progress ? progress.result()
                    : response instanceof ExtractionJobUseCase.Found single ? single : null;
            if (naver(request) && http.getStatusCode().is2xxSuccessful() && found != null && found.instagramAgeRestricted())
                return ResponseEntity.status(http.getStatusCode()).headers(http.getHeaders())
                        .header("PinPop-Source-Restriction", "INSTAGRAM_AGE_RESTRICTED").body(http.getBody());
            return http;
        } catch (RuntimeException unavailable) {
            return readFailure(values.isEmpty() ? ReadStage.STATUS : ReadStage.PROGRESS, unavailable);
        }
	}

    private enum ReadStage { STATUS, PROGRESS, LIST, RESULT }
    private ResponseEntity<byte[]> readFailure(ReadStage stage, RuntimeException failure) {
        if(failure instanceof com.pinpop.extractionjob.application.port.in.ReadExtractionCompletionUseCase.Changed)return problem(ExtractionJobProblemCode.INTERNAL_RETRYABLE);
        if(failure instanceof com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable)
            return problem(ExtractionJobProblemCode.PLACE_CAPABILITY_UNAVAILABLE);
        if(failure instanceof com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected denied)
            return problem(denied.code()==com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED
                ?ExtractionJobProblemCode.PLACE_DATA_EPOCH_EXPIRED:ExtractionJobProblemCode.PLACE_CAPABILITY_UNAVAILABLE);
        ReadCategory category = transientReadCategory(failure);
        if (category == null) throw failure;
        try { LOGGER.warn("extraction_job_read stage={} category={} outcome=RETRYABLE", stage, category); }
        catch (RuntimeException ignored) { /* logging does not change the response */ }
        return problem(ExtractionJobProblemCode.INTERNAL_RETRYABLE);
    }

    private enum ReadCategory { CONNECTION_UNAVAILABLE, STATEMENT_TIMEOUT, TRANSIENT_UNAVAILABLE }
    private static ReadCategory transientReadCategory(Throwable failure) {
        ReadCategory found = null;
        for (int depth = 0; failure != null && depth < 12; depth++, failure = failure.getCause()) {
            if (failure instanceof org.springframework.dao.QueryTimeoutException || failure instanceof java.sql.SQLTimeoutException)
                return ReadCategory.STATEMENT_TIMEOUT;
            if (failure instanceof org.springframework.jdbc.CannotGetJdbcConnectionException
                    || failure instanceof org.springframework.dao.DataAccessResourceFailureException)
                found = ReadCategory.CONNECTION_UNAVAILABLE;
            else if (found == null && (failure instanceof org.springframework.dao.TransientDataAccessException
                    || failure instanceof org.springframework.dao.RecoverableDataAccessException
                    || failure instanceof java.sql.SQLTransientException || failure instanceof java.sql.SQLRecoverableException))
                found = ReadCategory.TRANSIENT_UNAVAILABLE;
            if (failure instanceof java.sql.SQLException sql) {
                String state = sql.getSQLState();
                if ("57014".equals(state)) return ReadCategory.STATEMENT_TIMEOUT;
                if (state != null && (state.startsWith("08") || java.util.Set.of("57P01","57P02","57P03").contains(state)))
                    found = ReadCategory.CONNECTION_UNAVAILABLE;
            }
        }
        return found;
    }

	private com.pinpop.extractionjob.domain.ExtractionCompletion completion(UUID owner,com.pinpop.extractionjob.domain.ExtractionJobView job, SocialSourceContract contract){
        var reader=completions==null?null:completions.getIfAvailable();
        if(reader==null)throw new com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable();
        var view = switch (contract) {
            case SOCIAL_V2 -> reader.read(owner, job.dataEpoch(), job.jobId(), contract);
            case TIKTOK_V1 -> reader.read(owner, job.dataEpoch(), job.jobId(), true);
            default -> reader.read(owner, job.dataEpoch(), job.jobId());
        };
        boolean expired=job.status()==com.pinpop.extractionjob.domain.ExtractionJobStatus.EXPIRED && view.completion().outcome()==com.pinpop.extractionjob.domain.ExtractionCompletion.Outcome.UNAVAILABLE;
        if(!expired&&(!job.status().name().equals(view.jobStatus())||view.jobRevision()>=0&&view.jobRevision()!=job.revision()))
            throw new com.pinpop.extractionjob.application.port.in.ReadExtractionCompletionUseCase.Changed();
        return view.completion();
    }
    private ResponseEntity<byte[]> result(HttpServletRequest request,UUID owner,ExtractionJobUseCase.Result result, int successStatus) {
        return SourceContractHeader.echo(request, jobResponse(request, owner, result, successStatus));
    }

    private ResponseEntity<byte[]> jobResponse(HttpServletRequest request, UUID owner, ExtractionJobUseCase.Result result, int successStatus) {
        if(ExtractionCompletionHeader.hybrid(request))try{
            if(result instanceof ExtractionJobUseCase.ProgressFound p)return ExtractionJobHttpResponses.hybridProgress(p,completion(owner,p.result().job(),SourceContractHeader.read(request)),clock);
            if(result instanceof ExtractionJobUseCase.Found f)return ExtractionJobHttpResponses.hybridJob(successStatus,f.job(),completion(owner,f.job(),SourceContractHeader.read(request)),clock);
        }catch(RuntimeException unavailable){return readFailure(ReadStage.STATUS,unavailable);}
		if (result instanceof ExtractionJobUseCase.ProgressFound found) return "NAVER_V1".equals(found.result().job().resultProfile().name())?ExtractionJobHttpResponses.neutralProgress(found,clock):ExtractionJobHttpResponses.progress(found, this.clock);
		if (result instanceof ExtractionJobUseCase.Found found) return "NAVER_V1".equals(found.job().resultProfile().name())?ExtractionJobHttpResponses.neutralJob(successStatus,found.job(),clock):ExtractionJobHttpResponses.job(successStatus, found.job(), this.clock);
		var rejected = (ExtractionJobUseCase.Rejected) result;
        return ExtractionJobHttpResponses.problem(code(rejected.reason()), this.clock, rejected.userQuota());
	}

	private static boolean naver(HttpServletRequest request){return request.getRequestURI().startsWith("/api/v3/");}
    private ExtractionJobUseCase available(HttpServletRequest request) {
        if(naver(request)){try{return naverUseCases==null?null:naverUseCases.getIfAvailable();}catch(RuntimeException unavailable){return null;}}
		try { return this.useCases.getIfAvailable(); }
		catch (RuntimeException exception) { return null; }
	}

	private ExtractionJobResultUseCase resultAvailable() {
		try { return this.resultUseCases.getIfAvailable(); }
		catch (RuntimeException exception) { return null; }
	}

	private ResponseEntity<byte[]> problem(ExtractionJobProblemCode code) {
		return ExtractionJobHttpResponses.problem(code, this.clock);
	}

	private static RequestPrincipal principal(Authentication authentication) {
		return authentication != null && authentication.getPrincipal() instanceof RequestPrincipal value
				? value : null;
	}

	private static ExtractionJobProblemCode code(ExtractionJobUseCase.Reason reason) {
		return switch (reason) {
			case REQUEST_INVALID -> ExtractionJobProblemCode.REQUEST_INVALID;
			case NOT_FOUND -> ExtractionJobProblemCode.NOT_FOUND;
			case IDEMPOTENCY_CONFLICT -> ExtractionJobProblemCode.IDEMPOTENCY_CONFLICT;
            case TIKTOK_ADMISSION_DISABLED -> ExtractionJobProblemCode.TIKTOK_ADMISSION_DISABLED;
			case RESULT_NOT_READY -> ExtractionJobProblemCode.RESULT_NOT_READY;
			case RETRY_NOT_ALLOWED -> ExtractionJobProblemCode.RETRY_NOT_ALLOWED;
			case RATE_LIMITED -> ExtractionJobProblemCode.RATE_LIMITED;
			case FEATURE_UNAVAILABLE -> ExtractionJobProblemCode.FEATURE_UNAVAILABLE;
            case PLACE_CONTRACT_REQUIRED -> ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED;
            case PLACE_DATA_EPOCH_EXPIRED -> ExtractionJobProblemCode.PLACE_DATA_EPOCH_EXPIRED;
            case PLACE_CAPABILITY_UNAVAILABLE -> ExtractionJobProblemCode.PLACE_CAPABILITY_UNAVAILABLE;
			case INTERNAL_RETRYABLE -> ExtractionJobProblemCode.INTERNAL_RETRYABLE;
		};
	}

	private static ExtractionJobProblemCode resultCode(ExtractionJobResultUseCase.Reason reason) {
		return switch (reason) {
			case NOT_FOUND -> ExtractionJobProblemCode.NOT_FOUND;
			case RESULT_NOT_READY -> ExtractionJobProblemCode.RESULT_NOT_READY;
            case RESULT_PROFILE_UNSUPPORTED -> ExtractionJobProblemCode.RESULT_PROFILE_UNSUPPORTED;
			case RESULT_FAILED -> ExtractionJobProblemCode.RESULT_FAILED;
			case RESULT_EMPTY -> ExtractionJobProblemCode.RESULT_EMPTY;
			case RESULT_PROJECTION_INVALID -> ExtractionJobProblemCode.RESULT_PROJECTION_INVALID;
			case RESULT_EXPIRED -> ExtractionJobProblemCode.RESULT_EXPIRED;
			case FEATURE_UNAVAILABLE -> ExtractionJobProblemCode.FEATURE_UNAVAILABLE;
            case PLACE_CONTRACT_REQUIRED -> ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED;
            case PLACE_DATA_EPOCH_EXPIRED -> ExtractionJobProblemCode.PLACE_DATA_EPOCH_EXPIRED;
            case PLACE_CAPABILITY_UNAVAILABLE -> ExtractionJobProblemCode.PLACE_CAPABILITY_UNAVAILABLE;
			case INTERNAL_RETRYABLE -> ExtractionJobProblemCode.INTERNAL_RETRYABLE;
		};
	}
}
