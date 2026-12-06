package com.pinpop.extractionjob.api;

import java.time.Clock;

import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.in.ObserveExtractionJobAdmissionUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class NativeShareIngestionController {

	public static final String GRANT_CONTEXT = NativeShareIngestionController.class.getName() + ".grant";
	private final ObjectProvider<ExtractionJobUseCase> jobs;
	private final Clock clock;
    private final ObjectProvider<com.pinpop.extractionjob.application.port.in.NaverExtractionJobUseCase> naver;
    private final ObserveExtractionJobAdmissionUseCase observation;

    public NativeShareIngestionController(ObjectProvider<ExtractionJobUseCase> jobs, Clock clock) {
        this(jobs, clock, ObserveExtractionJobAdmissionUseCase.noOp());
    }

    public NativeShareIngestionController(ObjectProvider<ExtractionJobUseCase> jobs, Clock clock,ObserveExtractionJobAdmissionUseCase observation){this(jobs,clock,observation,null);}
    @Autowired
    public NativeShareIngestionController(ObjectProvider<ExtractionJobUseCase> jobs,Clock clock,ObserveExtractionJobAdmissionUseCase observation,ObjectProvider<com.pinpop.extractionjob.application.port.in.NaverExtractionJobUseCase> naver) {
        this.jobs = jobs;this.naver=naver;
        this.clock = clock;
        this.observation = observation;
    }

	@PostMapping({"/api/v1/native-share-ingestions", "/api/v2/native-share-ingestions", "/api/v3/native-share-ingestions"})
	public ResponseEntity<byte[]> create(HttpServletRequest request) {
        long started = System.nanoTime();
        ObserveExtractionJobAdmissionUseCase.Profile profile = request.getRequestURI().startsWith("/api/v3/")?ObserveExtractionJobAdmissionUseCase.Profile.NAVER_V1:request.getRequestURI().startsWith("/api/v2/")
                ? ObserveExtractionJobAdmissionUseCase.Profile.QUALITY_V2 : ObserveExtractionJobAdmissionUseCase.Profile.LEGACY_V1;
        try {
            ResponseEntity<byte[]> response = createResponse(request);
            try { this.observation.record(profile,
                    ExtractionJobAdmissionOutcomes.fromHttpStatus(response.getStatusCode().value()), System.nanoTime() - started); }
            catch (RuntimeException ignored) { }
            return response;
        } catch (RuntimeException failure) {
            try { this.observation.record(profile,
                    ObserveExtractionJobAdmissionUseCase.Outcome.UNKNOWN, System.nanoTime() - started); }
            catch (RuntimeException ignored) { }
            throw failure;
        }
    }

    private ResponseEntity<byte[]> createResponse(HttpServletRequest request) {
		Object attribute = request.getAttribute(GRANT_CONTEXT);
		if (!(attribute instanceof NativeExtractionAccessUseCase.GrantAuthenticated grant)) {
			return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.INGESTION_GRANT_INVALID, this.clock);
		}
		if (ExtractionJobController.malformedPlaceContract(request)) return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.REQUEST_INVALID, this.clock);
        if (ExtractionJobController.sourceContractRequired(request))
            return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED, this.clock);
		var decoded = NativeExtractionRequestDecoder.ingestion(request);
		if (decoded == null) return ExtractionJobHttpResponses.problem(
				NativeExtractionRequestDecoder.problem(request), this.clock);
		ExtractionJobUseCase useCase;
		try { useCase = request.getRequestURI().startsWith("/api/v3/")?(naver==null?null:naver.getIfAvailable()):this.jobs.getIfAvailable(); } catch (RuntimeException exception) { useCase = null; }
		if (useCase == null) return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE, this.clock);
		var result = useCase.createFromExtension(new ExtractionJobUseCase.ExtensionCreateCommand(
				grant.ownerId(), grant.sessionId(), grant.grantRowId(), grant.grantGeneration(),
				grant.boundDeviceId(), grant.boundDeviceGeneration(), decoded.url(), decoded.clientRequestId(), request.getRequestURI().startsWith("/api/v3/")?com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1:request.getRequestURI().startsWith("/api/v2/") ? com.pinpop.extractionjob.domain.ExtractionResultProfile.QUALITY_V2 : com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1,ExtractionJobController.placeContract(request),ExtractionCompletionHeader.hybrid(request), SourceContractHeader.read(request)));
		if (result instanceof ExtractionJobUseCase.Found found) {
			return SourceContractHeader.echo(request, ExtractionJobHttpResponses.ingestion(decoded.clientRequestId().toString(),
					found.job().createdAt(), this.clock));
		}
		var reason = ((ExtractionJobUseCase.Rejected) result).reason();
		ExtractionJobProblemCode code = switch (reason) {
			case REQUEST_INVALID -> ExtractionJobProblemCode.REQUEST_INVALID;
			case IDEMPOTENCY_CONFLICT -> ExtractionJobProblemCode.IDEMPOTENCY_CONFLICT;
            case TIKTOK_ADMISSION_DISABLED -> ExtractionJobProblemCode.TIKTOK_ADMISSION_DISABLED;
			case RATE_LIMITED -> ExtractionJobProblemCode.RATE_LIMITED;
			case FEATURE_UNAVAILABLE -> ExtractionJobProblemCode.FEATURE_UNAVAILABLE;
            case PLACE_CONTRACT_REQUIRED -> ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED;
            case PLACE_DATA_EPOCH_EXPIRED -> ExtractionJobProblemCode.PLACE_DATA_EPOCH_EXPIRED;
            case PLACE_CAPABILITY_UNAVAILABLE -> ExtractionJobProblemCode.PLACE_CAPABILITY_UNAVAILABLE;
			default -> ExtractionJobProblemCode.INTERNAL_RETRYABLE;
		};
		return ExtractionJobHttpResponses.problem(code, this.clock, ((ExtractionJobUseCase.Rejected) result).userQuota());
	}
}
