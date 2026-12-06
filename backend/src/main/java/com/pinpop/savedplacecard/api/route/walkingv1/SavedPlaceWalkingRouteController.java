package com.pinpop.savedplacecard.api.route.walkingv1;

import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteCommand;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteResult;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;

/** Sole client-visible readiness authority for saved-place walking routes. */
@RestController
@RequestMapping("/api/v2/saved-place-walking-routes")
public final class SavedPlaceWalkingRouteController {
    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> neutralReaders;
    @org.springframework.beans.factory.annotation.Autowired void neutralReaders(ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> providers){this.neutralReaders=providers;}


	private final ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases;
	private final SavedPlaceWalkingRouteOwnerResolver owners;
	private final SavedPlaceWalkingRouteAvailability availability;
	private final SavedPlaceWalkingRouteRequestContextFactory contexts;
	private final int requestBodyMaxBytes;
	private final int successBodyMaxBytes;

	public SavedPlaceWalkingRouteController(
			ObjectProvider<FindSavedPlaceWalkingRouteUseCase> useCases,
			SavedPlaceWalkingRouteOwnerResolver owners,
			SavedPlaceWalkingRouteAvailability availability,
			SavedPlaceWalkingRouteRequestContextFactory contexts,
			int requestBodyMaxBytes,
			int successBodyMaxBytes) {
		this.useCases = useCases;
		this.owners = owners;
		this.availability = availability;
		this.contexts = contexts;
		this.requestBodyMaxBytes = requestBodyMaxBytes;
		this.successBodyMaxBytes = successBodyMaxBytes;
	}

	@PostMapping
	public WebAsyncTask<ResponseEntity<byte[]>> find(
			HttpServletRequest request, Authentication authentication) {
		UUID ownerId = this.owners.resolveOwnerId(authentication);
		if (ownerId == null) {
			return immediate(problem(
					SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_INTERNAL_ERROR));
		}
		SavedPlaceWalkingRouteRequestContext context = this.contexts.start();
		SavedPlaceWalkingRouteRequestDecoder.Result decoded =
				SavedPlaceWalkingRouteRequestDecoder.decode(
						request, this.requestBodyMaxBytes, context);
		if (decoded instanceof SavedPlaceWalkingRouteRequestDecoder.TimedOut) {
			context.cancel();
			return immediate(problem(SavedPlaceWalkingRouteProblemCode
					.WALKING_ROUTE_TEMPORARILY_UNAVAILABLE));
		}
		if (!(decoded instanceof SavedPlaceWalkingRouteRequestDecoder.Accepted accepted)) {
			context.cancel();
			return immediate(problem(
					SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_REQUEST_INVALID));
		}
		if (SavedPlaceWalkingRouteRequestDecoder.LEGACY_SCHEMA_VERSION.equals(
				accepted.request().schemaVersion())) {
			context.cancel();
			return immediate(problem(
					SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_NOT_ENABLED));
		}
        var header=com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.parse(java.util.Collections.list(request.getHeaders(com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.NAME)));
        if(header==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.MALFORMED){context.cancel();return immediate(problem(SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_REQUEST_INVALID));}
        try{var reader=neutralReaders==null?null:neutralReaders.getIfAvailable();if(reader!=null&&reader.contains(ownerId,accepted.request().cardId(),context.deadlineNanos())){
            if(!header.negotiated()||header==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.NEUTRAL&&!reader.supportsLegacyContract(ownerId,accepted.request().cardId(),context.deadlineNanos())){context.cancel();return immediate(problem(SavedPlaceWalkingRouteProblemCode.PLACE_CONTRACT_REQUIRED));}
            reader.requireAccess(ownerId,accepted.request().cardId(),context.deadlineNanos());
        }}catch(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected denied){context.cancel();return immediate(problem(denied.code()==com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?SavedPlaceWalkingRouteProblemCode.PLACE_DATA_EPOCH_EXPIRED:SavedPlaceWalkingRouteProblemCode.PLACE_CAPABILITY_UNAVAILABLE));}
        catch(RuntimeException unavailable){context.cancel();return immediate(problem(SavedPlaceWalkingRouteProblemCode.PLACE_CAPABILITY_UNAVAILABLE));}
		if (!this.availability.available()) {
			context.cancel();
			return immediate(problem(
					SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_NOT_ENABLED));
		}
		FindSavedPlaceWalkingRouteUseCase resolvedUseCase;
		try {
			resolvedUseCase = this.useCases.getIfAvailable();
		}
		catch (RuntimeException unavailable) {
			resolvedUseCase = null;
		}
		if (resolvedUseCase == null) {
			context.cancel();
			return immediate(problem(
					SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_NOT_ENABLED));
		}
		FindSavedPlaceWalkingRouteUseCase useCase = resolvedUseCase;
		SavedPlaceWalkingRouteRequestDecoder.Request value = accepted.request();
		WebAsyncTask<ResponseEntity<byte[]>> task = new WebAsyncTask<>(
				context.timeoutMillis(), () -> invoke(
						useCase, ownerId, value, context,header.negotiated()?header.wire():null));
		task.onTimeout(() -> {
			context.cancel();
			return problem(SavedPlaceWalkingRouteProblemCode
					.WALKING_ROUTE_TEMPORARILY_UNAVAILABLE);
		});
		task.onError(() -> {
			context.cancel();
			return problem(SavedPlaceWalkingRouteProblemCode
					.WALKING_ROUTE_TEMPORARILY_UNAVAILABLE);
		});
		task.onCompletion(context::cancel);
		return task;
	}

	private ResponseEntity<byte[]> invoke(
			FindSavedPlaceWalkingRouteUseCase useCase,
			UUID ownerId,
			SavedPlaceWalkingRouteRequestDecoder.Request request,
			SavedPlaceWalkingRouteRequestContext context,String placeContract) {
		try {
			FindSavedPlaceWalkingRouteResult result = useCase.find(
					new FindSavedPlaceWalkingRouteCommand(
							ownerId, request.cardId(),
							request.originLongitude(), request.originLatitude(),
							context.deadlineNanos(), context,placeContract));
			if (result instanceof FindSavedPlaceWalkingRouteResult.Found found) {
				return SavedPlaceWalkingRouteHttpResponses.success(
						found.route(), this.successBodyMaxBytes);
			}
			var response = problem(code(result));
            if (result instanceof FindSavedPlaceWalkingRouteResult.RateLimited limited)
                return com.pinpop.savedplacecard.api.HttpOutcomeResponse.of(response, limited.userQuota()
                    ? com.pinpop.savedplacecard.application.port.in.HttpOutcome.Result.EXCLUDED
                    : com.pinpop.savedplacecard.application.port.in.HttpOutcome.Result.BAD);
            return response;
		}
		catch (RuntimeException failure) {
			context.cancel();
			return problem(SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_INTERNAL_ERROR);
		}
	}

	private static SavedPlaceWalkingRouteProblemCode code(
			FindSavedPlaceWalkingRouteResult result) {
        if(result instanceof FindSavedPlaceWalkingRouteResult.ContractRequired)return SavedPlaceWalkingRouteProblemCode.PLACE_CONTRACT_REQUIRED;
        if(result instanceof FindSavedPlaceWalkingRouteResult.DataEpochExpired)return SavedPlaceWalkingRouteProblemCode.PLACE_DATA_EPOCH_EXPIRED;
        if(result instanceof FindSavedPlaceWalkingRouteResult.PlaceCapabilityUnavailable)return SavedPlaceWalkingRouteProblemCode.PLACE_CAPABILITY_UNAVAILABLE;
		if (result instanceof FindSavedPlaceWalkingRouteResult.NotFound) {
			return SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_NOT_FOUND;
		}
		if (result instanceof FindSavedPlaceWalkingRouteResult.NoPath) {
			return SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_NO_PATH;
		}
		if (result instanceof FindSavedPlaceWalkingRouteResult.RateLimited) {
			return SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_RATE_LIMITED;
		}
		if (result instanceof FindSavedPlaceWalkingRouteResult.ProviderQuotaExceeded) {
			return SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED;
		}
		if (result instanceof FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable) {
			return SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_TEMPORARILY_UNAVAILABLE;
		}
		return SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_INTERNAL_ERROR;
	}

	private static ResponseEntity<byte[]> problem(SavedPlaceWalkingRouteProblemCode code) {
		return SavedPlaceWalkingRouteHttpResponses.problem(code);
	}

	private static WebAsyncTask<ResponseEntity<byte[]>> immediate(
			ResponseEntity<byte[]> response) {
		return new WebAsyncTask<>(() -> response);
	}
}
