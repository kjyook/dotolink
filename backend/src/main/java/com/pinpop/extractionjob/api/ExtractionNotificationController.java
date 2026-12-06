package com.pinpop.extractionjob.api;

import java.time.Clock;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/native-notifications")
public final class ExtractionNotificationController {

	private final ObjectProvider<ExtractionNotificationUseCase> useCases;
	private final Clock clock;

	public ExtractionNotificationController(ObjectProvider<ExtractionNotificationUseCase> useCases,
			Clock clock) { this.useCases = useCases; this.clock = clock; }

	@GetMapping("/extractions")
	public ResponseEntity<byte[]> list(HttpServletRequest request, Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		ExtractionNotificationUseCase useCase = available();
		var query = ExtractionJobRequestDecoder.list(request);
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (!(query instanceof ExtractionJobRequestDecoder.ListAccepted accepted)) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		var result = useCase.list(principal.userId(), accepted.limit(), accepted.cursor());
		if (result.failure() != null) return problem(code(result.failure()));
		return ExtractionJobHttpResponses.notificationList(result.items(), result.nextCursor(), this.clock);
	}

	@GetMapping("/extractions/summary")
	public ResponseEntity<byte[]> summary(HttpServletRequest request, Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		ExtractionNotificationUseCase useCase = available();
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (!ExtractionJobRequestDecoder.item(request)) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		var result = useCase.summary(principal.userId());
		return result.failure() == null ? ExtractionJobHttpResponses.notificationSummary(result, this.clock)
				: problem(code(result.failure()));
	}

	@PostMapping("/resolutions")
	public ResponseEntity<byte[]> resolve(HttpServletRequest request, Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		ExtractionNotificationUseCase useCase = available();
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		String resumeId = NativeExtractionRequestDecoder.resolution(request);
		if (resumeId == null) return problem(NativeExtractionRequestDecoder.problem(request));
		var result = useCase.resolve(principal.userId(), resumeId);
		return result.failure() == null
				? ExtractionJobHttpResponses.notificationResolution(result.jobId().toString(), this.clock)
				: problem(code(result.failure()));
	}

	@PutMapping("/extractions/{jobId}/read")
	public ResponseEntity<byte[]> read(@PathVariable String jobId, HttpServletRequest request,
			Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		ExtractionNotificationUseCase useCase = available();
		UUID id = ExtractionJobRequestDecoder.pathUuid(jobId);
		Long revision = NativeExtractionRequestDecoder.readRevision(request);
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (id == null) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		if (revision == null) return problem(NativeExtractionRequestDecoder.problem(request));
		var result = useCase.markRead(principal.userId(), id, revision);
		return result == ExtractionNotificationUseCase.Reason.OK
				? ExtractionJobHttpResponses.noContent(this.clock) : problem(code(result));
	}

	private ExtractionNotificationUseCase available() {
		try { return this.useCases.getIfAvailable(); } catch (RuntimeException exception) { return null; }
	}
	private ResponseEntity<byte[]> problem(ExtractionJobProblemCode code) { return ExtractionJobHttpResponses.problem(code, this.clock); }
	private static RequestPrincipal principal(Authentication authentication) { return authentication != null && authentication.getPrincipal() instanceof RequestPrincipal value ? value : null; }
	private static ExtractionJobProblemCode code(ExtractionNotificationUseCase.Reason reason) {
		return switch (reason) {
			case REQUEST_INVALID -> ExtractionJobProblemCode.REQUEST_INVALID;
			case NOT_FOUND -> ExtractionJobProblemCode.NOT_FOUND;
			case EXPIRED -> ExtractionJobProblemCode.RESULT_EXPIRED;
			case PLACE_DATA_EPOCH_EXPIRED -> ExtractionJobProblemCode.PLACE_DATA_EPOCH_EXPIRED;
            case PLACE_CAPABILITY_UNAVAILABLE -> ExtractionJobProblemCode.PLACE_CAPABILITY_UNAVAILABLE;
            case FEATURE_UNAVAILABLE, OK -> ExtractionJobProblemCode.FEATURE_UNAVAILABLE;
		};
	}
}
