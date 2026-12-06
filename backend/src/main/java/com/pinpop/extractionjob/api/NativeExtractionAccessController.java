package com.pinpop.extractionjob.api;

import java.time.Clock;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public final class NativeExtractionAccessController {

	private final ObjectProvider<NativeExtractionAccessUseCase> useCases;
	private final Clock clock;

	public NativeExtractionAccessController(ObjectProvider<NativeExtractionAccessUseCase> useCases,
			Clock clock) {
		this.useCases = useCases;
		this.clock = clock;
	}

	@PutMapping("/native-share-ingestion/grants/{installationId}")
	public ResponseEntity<byte[]> issue(@PathVariable String installationId,
			HttpServletRequest request, Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		UUID installation = ExtractionJobRequestDecoder.pathUuid(installationId);
		var body = NativeExtractionRequestDecoder.issueGrant(request);
		NativeExtractionAccessUseCase useCase = available();
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (installation == null) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		if (body == null) return problem(NativeExtractionRequestDecoder.problem(request));
		var result = useCase.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				principal.userId(), principal.sessionId(), installation, body.clientRequestId(),
				body.installationGeneration(), body.expectedGrantGeneration(), body.deviceRegistrationId()));
		if (result instanceof NativeExtractionAccessUseCase.GrantIssued issued) {
			return ExtractionJobHttpResponses.grant(issued.grant(), issued.generation(),
					issued.expiresAt(), this.clock);
		}
		return problem(code(((NativeExtractionAccessUseCase.AccessRejected) result).reason()));
	}

	@DeleteMapping("/native-share-ingestion/grants/{installationId}")
	public ResponseEntity<byte[]> revoke(@PathVariable String installationId,
			HttpServletRequest request, Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		UUID installation = ExtractionJobRequestDecoder.pathUuid(installationId);
		var body = NativeExtractionRequestDecoder.revokeGrant(request);
		NativeExtractionAccessUseCase useCase = available();
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (installation == null) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		if (body == null) return problem(NativeExtractionRequestDecoder.problem(request));
		var reason = useCase.revokeGrant(new NativeExtractionAccessUseCase.RevokeGrantCommand(
				principal.userId(), principal.sessionId(), installation,
				body.installationGeneration(), body.expectedGrantGeneration()));
		return reason == NativeExtractionAccessUseCase.Reason.OK
				? ExtractionJobHttpResponses.noContent(this.clock) : problem(code(reason));
	}

	@PutMapping("/native-notifications/devices/{installationId}")
	public ResponseEntity<byte[]> putDevice(@PathVariable String installationId,
			HttpServletRequest request, Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		UUID installation = ExtractionJobRequestDecoder.pathUuid(installationId);
		if(ExtractionCompletionHeader.invalid(request))return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		var body = NativeExtractionRequestDecoder.putDevice(request);
		NativeExtractionAccessUseCase useCase = available();
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (installation == null) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		if (body == null) return problem(NativeExtractionRequestDecoder.problem(request));
		var result = useCase.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				principal.userId(), principal.sessionId(), installation, body.installationGeneration(),
				body.clientGeneration(), body.platform(), body.token(), body.environment(),
				body.bundleId(), body.permission(),ExtractionCompletionHeader.hybrid(request)));
		if (result instanceof NativeExtractionAccessUseCase.DeviceRegistered registered) {
			return ExtractionJobHttpResponses.device(registered.deviceRegistrationId().toString(),
					registered.clientGeneration(), this.clock);
		}
		return problem(code(((NativeExtractionAccessUseCase.AccessRejected) result).reason()));
	}

	@DeleteMapping("/native-notifications/devices/{installationId}")
	public ResponseEntity<byte[]> deleteDevice(@PathVariable String installationId,
			HttpServletRequest request, Authentication authentication) {
		RequestPrincipal principal = principal(authentication);
		UUID installation = ExtractionJobRequestDecoder.pathUuid(installationId);
		var body = NativeExtractionRequestDecoder.deleteDevice(request);
		NativeExtractionAccessUseCase useCase = available();
		if (principal == null || useCase == null) return problem(ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
		if (installation == null) return problem(ExtractionJobProblemCode.REQUEST_INVALID);
		if (body == null) return problem(NativeExtractionRequestDecoder.problem(request));
		var reason = useCase.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(
				principal.userId(), principal.sessionId(), installation,
				body.installationGeneration(), body.clientGeneration()));
		return reason == NativeExtractionAccessUseCase.Reason.OK
				? ExtractionJobHttpResponses.noContent(this.clock) : problem(code(reason));
	}

	private NativeExtractionAccessUseCase available() {
		try { return this.useCases.getIfAvailable(); } catch (RuntimeException exception) { return null; }
	}

	private ResponseEntity<byte[]> problem(ExtractionJobProblemCode code) {
		return ExtractionJobHttpResponses.problem(code, this.clock, code == ExtractionJobProblemCode.RATE_LIMITED);
	}

	private static RequestPrincipal principal(Authentication value) {
		return value != null && value.getPrincipal() instanceof RequestPrincipal principal ? principal : null;
	}

	static ExtractionJobProblemCode code(NativeExtractionAccessUseCase.Reason reason) {
		return switch (reason) {
			case REQUEST_INVALID -> ExtractionJobProblemCode.REQUEST_INVALID;
			case INGESTION_GRANT_INVALID -> ExtractionJobProblemCode.INGESTION_GRANT_INVALID;
			case IDEMPOTENCY_CONFLICT -> ExtractionJobProblemCode.IDEMPOTENCY_CONFLICT;
			case GRANT_REISSUE_REQUIRED -> ExtractionJobProblemCode.GRANT_REISSUE_REQUIRED;
			case GRANT_GENERATION_CONFLICT -> ExtractionJobProblemCode.GRANT_GENERATION_CONFLICT;
			case DEVICE_GENERATION_CONFLICT -> ExtractionJobProblemCode.DEVICE_GENERATION_CONFLICT;
			case DEVICE_BINDING_CONFLICT -> ExtractionJobProblemCode.DEVICE_BINDING_CONFLICT;
			case NOT_FOUND -> ExtractionJobProblemCode.NOT_FOUND;
			case RATE_LIMITED -> ExtractionJobProblemCode.RATE_LIMITED;
			case FEATURE_UNAVAILABLE, OK -> ExtractionJobProblemCode.FEATURE_UNAVAILABLE;
		};
	}
}
