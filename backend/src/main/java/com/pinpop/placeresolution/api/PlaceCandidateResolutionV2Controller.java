package com.pinpop.placeresolution.api;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesV2Result;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesV2UseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;

/** Separate HTTP adapter for the strict response-v3/cache/proof-v2 contract. */
@RestController
@RequestMapping("/api/v2/place-candidate-resolutions")
public class PlaceCandidateResolutionV2Controller {

	private final ResolvePlaceCandidatesV2UseCase useCase;
	private final PlaceResolutionRequestDecoder requestDecoder;
	private final PlaceResolutionHttpRequestContextFactory requestContextFactory;
	private final Logger logger;
	private final SyncExtractionAdmission admission;

	public PlaceCandidateResolutionV2Controller(
			ResolvePlaceCandidatesV2UseCase useCase,
			PlaceResolutionRequestDecoder requestDecoder,
			PlaceResolutionHttpRequestContextFactory requestContextFactory) {
		this.useCase = useCase;
		this.requestDecoder = requestDecoder;
		this.requestContextFactory = requestContextFactory;
		this.logger = Logger.getLogger(PlaceCandidateResolutionV2Controller.class.getName());
		this.admission = null;
	}

	@Autowired
	public PlaceCandidateResolutionV2Controller(ResolvePlaceCandidatesV2UseCase useCase,
			PlaceResolutionRequestDecoder requestDecoder,
			PlaceResolutionHttpRequestContextFactory requestContextFactory,
			SyncExtractionAdmission admission) {
		this.useCase = useCase;
		this.requestDecoder = requestDecoder;
		this.requestContextFactory = requestContextFactory;
		this.logger = Logger.getLogger(PlaceCandidateResolutionV2Controller.class.getName());
		this.admission = admission;
	}

	@PostMapping
	public WebAsyncTask<ResponseEntity<byte[]>> resolve(HttpServletRequest servletRequest) {
		String requestId = UUID.randomUUID().toString();
		Terminal terminal = new Terminal(this.logger);
		try {
			UUID ownerId = null;
			if (this.admission != null) {
				this.admission.earlyCheck();
				ownerId = principal().userId();
			}
			UUID capturedOwnerId = ownerId;
			PlaceResolutionHttpRequestContext requestContext = this.requestContextFactory.start();
			WebAsyncTask<ResponseEntity<byte[]>> task = new WebAsyncTask<>(
					requestContext.asyncTimeoutMillis(),
					() -> processRequest(servletRequest, requestId, requestContext, terminal,
							capturedOwnerId));
			task.onTimeout(() -> {
				requestContext.cancel();
				return terminal.problem(PlaceResolutionProblemCode.INTERNAL_ERROR, requestId,
						Outcome.UNEXPECTED, Diagnostic.ASYNC_TIMEOUT);
			});
			task.onError(() -> {
				requestContext.cancel();
				return terminal.problem(PlaceResolutionProblemCode.INTERNAL_ERROR, requestId,
						Outcome.UNEXPECTED, Diagnostic.ASYNC_ERROR);
			});
			task.onCompletion(() -> {
				requestContext.cancel();
				terminal.emit(Projection.of(Outcome.UNEXPECTED, PlaceResolutionProblemCode.INTERNAL_ERROR,
						PlaceResolutionProblemCode.INTERNAL_ERROR, Diagnostic.ASYNC_COMPLETION,
						500, null));
			});
			return task;
		}
		catch (SyncExtractionAdmissionException failure) {
			ResponseEntity<byte[]> response = terminal.admissionProblem(failure);
			return new WebAsyncTask<>(() -> response);
		}
		catch (RuntimeException exception) {
			ResponseEntity<byte[]> response = terminal.problem(
					PlaceResolutionProblemCode.INTERNAL_ERROR, requestId,
					Outcome.UNEXPECTED, Diagnostic.UNEXPECTED_RUNTIME);
			return new WebAsyncTask<>(() -> response);
		}
	}

	private ResponseEntity<byte[]> processRequest(
			HttpServletRequest servletRequest,
			String requestId,
			PlaceResolutionHttpRequestContext requestContext,
			Terminal terminal,
			UUID ownerId) {
		try {
			PlaceResolutionRequestDecoder.Result decoded = this.requestDecoder.decode(
					servletRequest, requestContext.remainingBudget());
			if (decoded instanceof PlaceResolutionRequestDecoder.TimedOut) {
				return terminal.problem(PlaceResolutionProblemCode.INTERNAL_ERROR, requestId,
						Outcome.TYPED, Diagnostic.BODY_TIMEOUT);
			}
			if (decoded instanceof PlaceResolutionRequestDecoder.Rejected rejected) {
				return terminal.problem(rejected.problemCode(), requestId, Outcome.TYPED, Diagnostic.NONE);
			}
			try (SyncExtractionAdmission.Lease lease = this.admission == null ? null
					: this.admission.admit(ownerId, PaidExtractionOperation.RESOLUTION,
							requestContext::isCancelled);
					SyncExtractionAdmission.ProviderBoundary ignored = lease == null ? null
							: lease.enterProviderBoundary()) {
			ResolvePlaceCandidatesV2Result result = this.useCase.resolveV2(
					new ResolvePlaceCandidatesCommand(
							requestId,
							((PlaceResolutionRequestDecoder.Accepted) decoded).rawUrl(),
							requestContext::isCancelled,
							requestContext.remainingBudget()));
			if (result instanceof ResolvePlaceCandidatesV2Result.Rejected rejected) {
				return terminal.problem(PlaceResolutionProblemCode.valueOf(rejected.failure().name()),
						requestId, Outcome.TYPED, Diagnostic.NONE);
			}
			PlaceCandidateResolutionResponseV3 response =
					((ResolvePlaceCandidatesV2Result.Resolved) result).response();
			ResponseEntity<byte[]> http = PlaceResolutionHttpResponses.success(response, requestId);
			if (!http.getStatusCode().is2xxSuccessful()) {
				return terminal.wrap(http, Projection.of(Outcome.TYPED,
						PlaceResolutionProblemCode.PLACE_RESOLUTION_RESPONSE_TOO_LARGE,
						PlaceResolutionProblemCode.PLACE_RESOLUTION_RESPONSE_TOO_LARGE,
						Diagnostic.NONE, http.getStatusCode().value(), null));
			}
			else {
				Outcome outcome = switch (response.status()) {
					case READY, PARTIAL, NO_CANDIDATE -> Outcome.SUCCESS;
					default -> Outcome.TYPED;
				};
				return terminal.wrap(http, Projection.of(outcome, response.status(), response.reasonCode(),
						Diagnostic.NONE, http.getStatusCode().value(), response));
			}
			}
		}
		catch (SyncExtractionAdmissionException failure) {
			return terminal.admissionProblem(failure);
		}
		catch (RuntimeException exception) {
			requestContext.cancel();
			return terminal.problem(PlaceResolutionProblemCode.INTERNAL_ERROR, requestId,
					Outcome.UNEXPECTED, Diagnostic.UNEXPECTED_RUNTIME);
		}
	}

	private static RequestPrincipal principal() {
		Object value = SecurityContextHolder.getContext().getAuthentication().getPrincipal();
		if (value instanceof RequestPrincipal principal) return principal;
		throw new IllegalStateException("authenticated extraction principal missing");
	}

	private enum Outcome { SUCCESS, TYPED, UNEXPECTED }
	private enum Diagnostic { NONE, BODY_TIMEOUT, UNEXPECTED_RUNTIME, ASYNC_TIMEOUT, ASYNC_ERROR, ASYNC_COMPLETION }

	/** Observe only the selected response's consumption by MVC, after async arbitration. */
	private static final class Terminal {
		private final AtomicBoolean emitted = new AtomicBoolean();
		private final Logger logger;

		private Terminal(Logger logger) {
			this.logger = logger;
		}

		private ResponseEntity<byte[]> problem(PlaceResolutionProblemCode code, String requestId,
				Outcome outcome, Diagnostic diagnostic) {
			return wrap(PlaceResolutionHttpResponses.problem(code, requestId),
					Projection.of(outcome, code, code, diagnostic, code.httpStatus(), null));
		}

		private ResponseEntity<byte[]> admissionProblem(SyncExtractionAdmissionException failure) {
			return wrap(PlaceResolutionHttpResponses.admissionProblem(failure),
					Projection.of(Outcome.TYPED, failure.code(), failure.code(),
							Diagnostic.NONE, failure.code().status(), null));
		}

		private ResponseEntity<byte[]> wrap(ResponseEntity<byte[]> http, Projection projection) {
			return new ObservedResponse(http, this, projection);
		}

		private void emit(Projection p) {
			if (!this.emitted.compareAndSet(false, true)) {
				return;
			}
			try {
				this.logger.log(Level.INFO,
						"pipeline stage=V2_HTTP event=TERMINAL outcome={0} status={1} reason={2} diagnostic={3} http_status={4} places={5} kakao_candidates={6} kakao_empty={7} kakao_failed={8} kakao_timed_out={9} kakao_rate_limited={10} kakao_ineligible={11}",
						new Object[] { p.outcome(), p.status(), p.reason(), p.diagnostic(), p.httpStatus(),
								p.places(), p.candidates(), p.noCandidate(), p.failed(), p.timedOut(), p.rateLimited(), p.ineligible() });
			}
			catch (RuntimeException ignored) {
				// No exception, result, request ID or request/provider content reaches the logger.
			}
		}
	}

	/** The losing worker/callback never has its body consumed and therefore never logs. */
	private static final class ObservedResponse extends ResponseEntity<byte[]> implements com.pinpop.placeresolution.application.port.in.HttpOutcome {
        private final Result result;
		private final Terminal terminal;
		private final Projection projection;

		private ObservedResponse(ResponseEntity<byte[]> http, Terminal terminal, Projection projection) {
			super(http.getBody(), http.getHeaders(), http.getStatusCode());
			this.result = http instanceof com.pinpop.placeresolution.application.port.in.HttpOutcome observed
                ? observed.httpOutcome() : (http.getStatusCode().is2xxSuccessful() ? Result.GOOD : Result.BAD);
            this.terminal = terminal;
			this.projection = projection;
		}

        @Override public Result httpOutcome() { return result; }

		@Override
		public byte[] getBody() {
			this.terminal.emit(this.projection);
			return super.getBody();
		}
	}

	/** Closed metadata only: the response wrapper retains no additional source DTO or proof. */
	private record Projection(Outcome outcome, Enum<?> status, Enum<?> reason, Diagnostic diagnostic,
			int httpStatus, int places, int candidates, int noCandidate, int failed, int timedOut,
			int rateLimited, int ineligible) {
		private static Projection of(Outcome outcome, Enum<?> status, Enum<?> reason, Diagnostic diagnostic,
				int httpStatus, PlaceCandidateResolutionResponseV3 response) {
			int places = 0;
			int candidates = 0;
			int noCandidate = 0;
			int failed = 0;
			int timedOut = 0;
			int rateLimited = 0;
			int ineligible = 0;
			if (response != null) {
				places = Math.min(response.places().size(), 10);
				for (var place : response.places().subList(0, places)) {
					switch (place.lookup().status()) {
						case SINGLE_CANDIDATE, AMBIGUOUS -> candidates++;
						case NO_CANDIDATE -> noCandidate++;
						case FAILED -> failed++;
						case TIMED_OUT -> timedOut++;
						case RATE_LIMITED -> rateLimited++;
						default -> ineligible++;
					}
				}
			}
			return new Projection(outcome, status, reason, diagnostic, httpStatus, places, candidates,
					noCandidate, failed, timedOut, rateLimited, ineligible);
		}
	}
}
