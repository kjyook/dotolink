package com.pinpop.savedplacecard.api.visit;

import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.api.visit.SavedPlaceVisitObservationSink.Operation;
import com.pinpop.savedplacecard.api.visit.SavedPlaceVisitObservationSink.Outcome;
import com.pinpop.savedplacecard.application.port.in.visit.CancelSavedPlaceVisitPlanUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.GetSavedPlaceVisitStateUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.MarkSavedPlaceVisitedUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.CancelPlan;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.GetState;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.MarkVisited;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.UpsertPlan;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult;
import com.pinpop.savedplacecard.application.port.in.visit.UpsertSavedPlaceVisitPlanUseCase;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Exact owner-private HTTP boundary for saved-place visit plan and record state. */
@RestController
@RequestMapping("/api/v1/saved-place-cards/{cardId}")
public final class SavedPlaceVisitController {

	private final ObjectProvider<UpsertSavedPlaceVisitPlanUseCase> upserts;

	private final ObjectProvider<CancelSavedPlaceVisitPlanUseCase> cancellations;

	private final ObjectProvider<MarkSavedPlaceVisitedUseCase> visits;

	private final ObjectProvider<GetSavedPlaceVisitStateUseCase> states;

	private final SavedPlaceVisitAvailability availability;

	private final SavedPlaceVisitObservationSink observations;

	public SavedPlaceVisitController(
			ObjectProvider<UpsertSavedPlaceVisitPlanUseCase> upserts,
			ObjectProvider<CancelSavedPlaceVisitPlanUseCase> cancellations,
			ObjectProvider<MarkSavedPlaceVisitedUseCase> visits,
			ObjectProvider<GetSavedPlaceVisitStateUseCase> states,
			SavedPlaceVisitAvailability availability,
			SavedPlaceVisitObservationSink observations) {
		this.upserts = Objects.requireNonNull(upserts, "upserts");
		this.cancellations = Objects.requireNonNull(cancellations, "cancellations");
		this.visits = Objects.requireNonNull(visits, "visits");
		this.states = Objects.requireNonNull(states, "states");
		this.availability = Objects.requireNonNull(availability, "availability");
		this.observations = Objects.requireNonNull(observations, "observations");
	}

	@PutMapping("/visit-plan")
	public ResponseEntity<byte[]> upsert(
			@PathVariable String cardId, HttpServletRequest request,
			Authentication authentication) {
		long started = System.nanoTime();
		ObservedResponse response;
		try {
			var decoded = SavedPlaceVisitRequestDecoder.upsert(request, cardId);
			if (decoded instanceof SavedPlaceVisitRequestDecoder.Rejected<?> rejected) {
				response = problem(rejected.code());
			}
			else {
				var value = ((SavedPlaceVisitRequestDecoder.Accepted<
						SavedPlaceVisitRequestDecoder.UpsertRequest>) decoded).request();
				UUID ownerId = owner(authentication);
				UpsertSavedPlaceVisitPlanUseCase useCase = available(this.upserts);
				response = ownerId == null || useCase == null ? unavailable()
						: upsert(useCase.upsert(new UpsertPlan(
								ownerId, value.cardId(), value.idempotencyKey(),
								value.plannedForDate(), value.version(),SavedPlaceVisitRequestDecoder.placeContract(request))));
			}
		}
		catch(SavedPlaceVisitRequestDecoder.NeutralHeaderInvalid malformed){response=problem(malformed.code);}
		catch (RuntimeException failure) {
			response = problem(SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR);
		}
		return observe(Operation.UPSERT_PLAN, response, started);
	}

	@DeleteMapping("/visit-plan")
	public ResponseEntity<byte[]> cancel(
			@PathVariable String cardId, HttpServletRequest request,
			Authentication authentication) {
		long started = System.nanoTime();
		ObservedResponse response;
		try {
			var decoded = SavedPlaceVisitRequestDecoder.cancel(request, cardId);
			if (decoded instanceof SavedPlaceVisitRequestDecoder.Rejected<?> rejected) {
				response = problem(rejected.code());
			}
			else {
				var value = ((SavedPlaceVisitRequestDecoder.Accepted<
						SavedPlaceVisitRequestDecoder.CancelRequest>) decoded).request();
				UUID ownerId = owner(authentication);
				CancelSavedPlaceVisitPlanUseCase useCase = available(this.cancellations);
				response = ownerId == null || useCase == null ? unavailable()
						: cancel(useCase.cancel(new CancelPlan(
								ownerId, value.cardId(), value.idempotencyKey(),
								value.version(),SavedPlaceVisitRequestDecoder.placeContract(request))));
			}
		}
		catch(SavedPlaceVisitRequestDecoder.NeutralHeaderInvalid malformed){response=problem(malformed.code);}
		catch (RuntimeException failure) {
			response = problem(SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR);
		}
		return observe(Operation.CANCEL_PLAN, response, started);
	}

	@PostMapping("/visits")
	public ResponseEntity<byte[]> markVisited(
			@PathVariable String cardId, HttpServletRequest request,
			Authentication authentication) {
		long started = System.nanoTime();
		ObservedResponse response;
		try {
			var decoded = SavedPlaceVisitRequestDecoder.markVisited(request, cardId);
			if (decoded instanceof SavedPlaceVisitRequestDecoder.Rejected<?> rejected) {
				response = problem(rejected.code());
			}
			else {
				var value = ((SavedPlaceVisitRequestDecoder.Accepted<
						SavedPlaceVisitRequestDecoder.MarkVisitedRequest>) decoded).request();
				UUID ownerId = owner(authentication);
				MarkSavedPlaceVisitedUseCase useCase = available(this.visits);
				response = ownerId == null || useCase == null ? unavailable()
						: visit(useCase.markVisited(new MarkVisited(
								ownerId, value.cardId(), value.idempotencyKey(),SavedPlaceVisitRequestDecoder.placeContract(request))));
			}
		}
		catch(SavedPlaceVisitRequestDecoder.NeutralHeaderInvalid malformed){response=problem(malformed.code);}
		catch (RuntimeException failure) {
			response = problem(SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR);
		}
		return observe(Operation.MARK_VISITED, response, started);
	}

	@GetMapping("/visit-state")
	public ResponseEntity<byte[]> state(
			@PathVariable String cardId, HttpServletRequest request,
			Authentication authentication) {
		long started = System.nanoTime();
		ObservedResponse response;
		try {
			var decoded = SavedPlaceVisitRequestDecoder.state(request, cardId);
			if (decoded instanceof SavedPlaceVisitRequestDecoder.Rejected<?> rejected) {
				response = problem(rejected.code());
			}
			else {
				var value = ((SavedPlaceVisitRequestDecoder.Accepted<
						SavedPlaceVisitRequestDecoder.StateRequest>) decoded).request();
				UUID ownerId = owner(authentication);
				GetSavedPlaceVisitStateUseCase useCase = available(this.states);
				response = ownerId == null || useCase == null ? unavailable()
						: state(useCase.getState(new GetState(ownerId, value.cardId(),SavedPlaceVisitRequestDecoder.placeContract(request))));
			}
		}
		catch(SavedPlaceVisitRequestDecoder.NeutralHeaderInvalid malformed){response=problem(malformed.code);}
		catch (RuntimeException failure) {
			response = problem(SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR);
		}
		return observe(Operation.GET_STATE, response, started);
	}

	private <T> T available(ObjectProvider<T> provider) {
		if (!this.availability.available()) {
			return null;
		}
		try {
			return provider.getIfAvailable();
		}
		catch (RuntimeException unavailable) {
			return null;
		}
	}

	private ResponseEntity<byte[]> observe(
			Operation operation, ObservedResponse response, long started) {
		try {
			this.observations.record(operation,
					response.code() == null ? Outcome.SUCCESS : Outcome.FAILURE,
					response.code() == null ? "NONE" : response.code().name(),
					Math.max(0L, System.nanoTime() - started));
		}
		catch (RuntimeException ignored) {
			// Observability cannot change the terminal API outcome.
		}
		return response.entity();
	}

	private static ObservedResponse upsert(SavedPlaceVisitMutationResult result) {
        if(result instanceof SavedPlaceVisitMutationResult.Neutral neutral){var response=upsert(neutral.result());return new ObservedResponse(SavedPlaceVisitHttpResponses.neutral(response.entity(),neutral.dataEpoch(),neutral.placeContract()),response.code());}
		if (result instanceof SavedPlaceVisitMutationResult.PlanSaved saved) {
			return new ObservedResponse(SavedPlaceVisitHttpResponses.plan(saved), null);
		}
		return mutationFailure(result);
	}

	private static ObservedResponse cancel(SavedPlaceVisitMutationResult result) {
        if(result instanceof SavedPlaceVisitMutationResult.Neutral neutral){var response=cancel(neutral.result());return new ObservedResponse(SavedPlaceVisitHttpResponses.neutral(response.entity(),neutral.dataEpoch(),neutral.placeContract()),response.code());}
		if (result instanceof SavedPlaceVisitMutationResult.PlanCancelled cancelled) {
			return new ObservedResponse(SavedPlaceVisitHttpResponses.plan(cancelled), null);
		}
		return mutationFailure(result);
	}

	private static ObservedResponse visit(SavedPlaceVisitMutationResult result) {
        if(result instanceof SavedPlaceVisitMutationResult.Neutral neutral){var response=visit(neutral.result());return new ObservedResponse(SavedPlaceVisitHttpResponses.neutral(response.entity(),neutral.dataEpoch(),neutral.placeContract()),response.code());}
		if (result instanceof SavedPlaceVisitMutationResult.VisitRecorded recorded) {
			return new ObservedResponse(SavedPlaceVisitHttpResponses.visit(recorded), null);
		}
		return mutationFailure(result);
	}

	private static ObservedResponse state(SavedPlaceVisitStateResult result) {
        if(result instanceof SavedPlaceVisitStateResult.Neutral neutral){var response=state(neutral.result());return new ObservedResponse(SavedPlaceVisitHttpResponses.neutral(response.entity(),neutral.dataEpoch(),neutral.placeContract()),response.code());}
		if (result instanceof SavedPlaceVisitStateResult.Found found) {
			return new ObservedResponse(SavedPlaceVisitHttpResponses.state(found), null);
		}
		if (result instanceof SavedPlaceVisitStateResult.NotFound) {
			return problem(SavedPlaceVisitProblemCode.VISIT_NOT_FOUND);
		}
		if (result instanceof SavedPlaceVisitStateResult.Failed failed) {
			if(failed.reason().name().startsWith("PLACE_"))return problem(SavedPlaceVisitProblemCode.valueOf(failed.reason().name()));
			return problem(failed.reason() == SavedPlaceVisitStateResult.Reason.INTERNAL
					? SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR
					: SavedPlaceVisitProblemCode.VISIT_TEMPORARILY_UNAVAILABLE);
		}
		return problem(SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR);
	}

	private static ObservedResponse mutationFailure(SavedPlaceVisitMutationResult result) {
		if (!(result instanceof SavedPlaceVisitMutationResult.Failed failed)) {
			return problem(SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR);
		}
		return problem(switch (failed.reason()) {
			case PLACE_CONTRACT_REQUIRED -> SavedPlaceVisitProblemCode.PLACE_CONTRACT_REQUIRED;
            case PLACE_DATA_EPOCH_EXPIRED -> SavedPlaceVisitProblemCode.PLACE_DATA_EPOCH_EXPIRED;
            case PLACE_CAPABILITY_UNAVAILABLE -> SavedPlaceVisitProblemCode.PLACE_CAPABILITY_UNAVAILABLE;
			case NOT_FOUND -> SavedPlaceVisitProblemCode.VISIT_NOT_FOUND;
            case LOCATION_REQUIRED -> SavedPlaceVisitProblemCode.VISIT_LOCATION_REQUIRED;
            case LOCATION_STALE -> SavedPlaceVisitProblemCode.VISIT_LOCATION_STALE;
            case LOCATION_INACCURATE -> SavedPlaceVisitProblemCode.VISIT_LOCATION_INACCURATE;
            case OUTSIDE_RADIUS -> SavedPlaceVisitProblemCode.VISIT_OUTSIDE_RADIUS;
            case ALREADY_RECORDED_TODAY -> SavedPlaceVisitProblemCode.VISIT_ALREADY_RECORDED_TODAY;
            case DESTINATION_UNAVAILABLE -> SavedPlaceVisitProblemCode.VISIT_DESTINATION_UNAVAILABLE;
			case PLAN_DATE_INVALID -> SavedPlaceVisitProblemCode.VISIT_PLAN_DATE_INVALID;
			case PLAN_PRECONDITION_REQUIRED ->
					SavedPlaceVisitProblemCode.VISIT_PLAN_PRECONDITION_REQUIRED;
			case PLAN_NOT_SCHEDULED -> SavedPlaceVisitProblemCode.VISIT_PLAN_NOT_SCHEDULED;
			case PLAN_REVISION_CONFLICT ->
					SavedPlaceVisitProblemCode.VISIT_PLAN_REVISION_CONFLICT;
			case IDEMPOTENCY_CONFLICT ->
					SavedPlaceVisitProblemCode.VISIT_IDEMPOTENCY_CONFLICT;
			case LIMIT_EXHAUSTED -> SavedPlaceVisitProblemCode.VISIT_LIMIT_EXHAUSTED;
			case TEMPORARILY_UNAVAILABLE ->
					SavedPlaceVisitProblemCode.VISIT_TEMPORARILY_UNAVAILABLE;
			case INTERNAL -> SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR;
		});
	}

	private static ObservedResponse unavailable() {
		return problem(SavedPlaceVisitProblemCode.VISIT_TEMPORARILY_UNAVAILABLE);
	}

	private static ObservedResponse problem(SavedPlaceVisitProblemCode code) {
		return new ObservedResponse(SavedPlaceVisitHttpResponses.problem(code), code);
	}

	private static UUID owner(Authentication authentication) {
		return authentication != null
				&& authentication.getPrincipal() instanceof VisitRequestPrincipal principal
						? principal.userId() : null;
	}

	private record ObservedResponse(
			ResponseEntity<byte[]> entity, SavedPlaceVisitProblemCode code) {
	}
}
