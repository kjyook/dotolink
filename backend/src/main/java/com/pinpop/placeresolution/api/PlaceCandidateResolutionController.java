package com.pinpop.placeresolution.api;

import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;

/** HTTP inbound adapter for transient place-candidate resolution. */
@RestController
@RequestMapping("/api/v1/place-candidate-resolutions")
public class PlaceCandidateResolutionController {

	private final ResolvePlaceCandidatesUseCase useCase;

	private final PlaceResolutionRequestDecoder requestDecoder;

	private final PlaceResolutionHttpRequestContextFactory requestContextFactory;
	private final SyncExtractionAdmission admission;

	public PlaceCandidateResolutionController(
			ResolvePlaceCandidatesUseCase useCase,
			PlaceResolutionRequestDecoder requestDecoder,
			PlaceResolutionHttpRequestContextFactory requestContextFactory) {
		this.useCase = useCase;
		this.requestDecoder = requestDecoder;
		this.requestContextFactory = requestContextFactory;
		this.admission = null;
	}

	@Autowired
	public PlaceCandidateResolutionController(ResolvePlaceCandidatesUseCase useCase,
			PlaceResolutionRequestDecoder requestDecoder,
			PlaceResolutionHttpRequestContextFactory requestContextFactory,
			SyncExtractionAdmission admission) {
		this.useCase = useCase;
		this.requestDecoder = requestDecoder;
		this.requestContextFactory = requestContextFactory;
		this.admission = admission;
	}

	@PostMapping
	public WebAsyncTask<ResponseEntity<byte[]>> resolve(HttpServletRequest servletRequest) {
		String requestId = UUID.randomUUID().toString();
		UUID ownerId = null;
		if (this.admission != null) {
			try {
				this.admission.earlyCheck();
				ownerId = principal().userId();
			}
			catch (SyncExtractionAdmissionException failure) {
				return new WebAsyncTask<>(() -> PlaceResolutionHttpResponses.admissionProblem(failure));
			}
		}
		UUID capturedOwnerId = ownerId;
		PlaceResolutionHttpRequestContext requestContext = this.requestContextFactory.start();
		WebAsyncTask<ResponseEntity<byte[]>> task = new WebAsyncTask<>(
				requestContext.asyncTimeoutMillis(),
				() -> processRequest(servletRequest, requestId, requestContext, capturedOwnerId));
		task.onTimeout(() -> {
			requestContext.cancel();
			return PlaceResolutionHttpResponses.problem(
					PlaceResolutionProblemCode.INTERNAL_ERROR, requestId);
		});
		task.onError(() -> {
			requestContext.cancel();
			return PlaceResolutionHttpResponses.problem(
					PlaceResolutionProblemCode.INTERNAL_ERROR, requestId);
		});
		task.onCompletion(requestContext::cancel);
		return task;
	}

	private ResponseEntity<byte[]> processRequest(
			HttpServletRequest servletRequest,
			String requestId,
			PlaceResolutionHttpRequestContext requestContext,
			UUID ownerId) {
		PlaceResolutionRequestDecoder.Result decoded = this.requestDecoder.decode(
				servletRequest, requestContext.remainingBudget());
		if (decoded instanceof PlaceResolutionRequestDecoder.TimedOut) {
			requestContext.cancel();
			return PlaceResolutionHttpResponses.problem(
					PlaceResolutionProblemCode.INTERNAL_ERROR, requestId);
		}
		if (decoded instanceof PlaceResolutionRequestDecoder.Rejected rejected) {
			return PlaceResolutionHttpResponses.problem(rejected.problemCode(), requestId);
		}

		try (SyncExtractionAdmission.Lease lease = this.admission == null ? null
				: this.admission.admit(ownerId, PaidExtractionOperation.RESOLUTION,
						requestContext::isCancelled);
				SyncExtractionAdmission.ProviderBoundary ignored = lease == null ? null
						: lease.enterProviderBoundary()) {
			ResolvePlaceCandidatesResult result = this.useCase.resolve(
						new ResolvePlaceCandidatesCommand(
								requestId,
								((PlaceResolutionRequestDecoder.Accepted) decoded).rawUrl(),
								requestContext::isCancelled,
								requestContext.remainingBudget()));
			if (result instanceof ResolvePlaceCandidatesResult.Rejected rejected) {
				return PlaceResolutionHttpResponses.problem(
						PlaceResolutionProblemCode.valueOf(rejected.failure().name()), requestId);
			}
			return PlaceResolutionHttpResponses.success(
					((ResolvePlaceCandidatesResult.Resolved) result).response(), requestId);
		}
		catch (SyncExtractionAdmissionException failure) {
			return PlaceResolutionHttpResponses.admissionProblem(failure);
		}
		catch (RuntimeException exception) {
			requestContext.cancel();
			return PlaceResolutionHttpResponses.problem(
					PlaceResolutionProblemCode.INTERNAL_ERROR, requestId);
		}
	}

	private static RequestPrincipal principal() {
		Object value = SecurityContextHolder.getContext().getAuthentication().getPrincipal();
		if (value instanceof RequestPrincipal principal) return principal;
		throw new IllegalStateException("authenticated extraction principal missing");
	}
}
