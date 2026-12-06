package com.pinpop.savedplacecard.application.service.route.walkingv1;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageLease;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteCommand;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteResult;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteUseCase;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.SavedPlaceWalkingRoute;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationReadFailure;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationRepository;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationRepository.Destination;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteReadTransaction;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.WalkingDirectionsProvider;
import com.pinpop.savedplacecard.application.service.route.walkingv1.ProcessLocalWalkingRouteAdmission.Attempt;

/** Owner-only orchestration with no persistence and one provider dispatch at most. */
public final class SavedPlaceWalkingRouteService
		implements FindSavedPlaceWalkingRouteUseCase {

	private final SavedPlaceWalkingRouteDestinationRepository destinations;
	private final SavedPlaceWalkingRouteReadTransaction transactions;
	private final WalkingDirectionsProvider provider;
	private final ProcessLocalWalkingRouteAdmission admission;
	private final ProviderConcurrencyCoordinator concurrency;
	private final String attribution;
    private final java.util.function.Supplier<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> neutralReader;

	public SavedPlaceWalkingRouteService(
			SavedPlaceWalkingRouteDestinationRepository destinations,
			SavedPlaceWalkingRouteReadTransaction transactions,
			WalkingDirectionsProvider provider,
			ProcessLocalWalkingRouteAdmission admission,
			ProviderConcurrencyCoordinator concurrency,
			String attribution) {this(destinations,transactions,provider,admission,concurrency,attribution,()->null);}
    public SavedPlaceWalkingRouteService(SavedPlaceWalkingRouteDestinationRepository destinations,SavedPlaceWalkingRouteReadTransaction transactions,WalkingDirectionsProvider provider,ProcessLocalWalkingRouteAdmission admission,ProviderConcurrencyCoordinator concurrency,String attribution,java.util.function.Supplier<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> neutralReader){
        this.neutralReader=Objects.requireNonNull(neutralReader);

		this.destinations = Objects.requireNonNull(destinations, "destinations");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.provider = Objects.requireNonNull(provider, "provider");
		this.admission = Objects.requireNonNull(admission, "admission");
		this.concurrency = Objects.requireNonNull(concurrency, "concurrency");
		this.attribution = Objects.requireNonNull(attribution, "attribution");
	}

	@Override
	public FindSavedPlaceWalkingRouteResult find(FindSavedPlaceWalkingRouteCommand command) {
		Attempt principalAttempt = this.admission.tryAdmit(
				command.ownerId(), command.deadlineNanos(), command.cancellation());
		if (principalAttempt instanceof Attempt.RateLimited limited) {
			return new FindSavedPlaceWalkingRouteResult.RateLimited(limited.userQuota());
		}
		if (principalAttempt instanceof Attempt.TemporarilyUnavailable) {
			return new FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable();
		}
		ProcessLocalWalkingRouteAdmission.Lease principal =
				((Attempt.Granted) principalAttempt).lease();
		try (principal) {
			Optional<Destination> destination = readDestination(command);
			if (destination.isEmpty()) {
				return new FindSavedPlaceWalkingRouteResult.NotFound();
			}
			AdmissionResult requestResult = this.concurrency.acquireRequest(
					new RequestAdmissionCommand(ProviderRoute.WALKING_ROUTE,
							command.deadlineNanos(),
							command.cancellation()::isCancelled));
			if (requestResult instanceof AdmissionResult.Rejected rejected) {
				return concurrencyRejection(rejected.outcome());
			}
			AdmissionResult.Granted granted = (AdmissionResult.Granted) requestResult;
			try (AdmissionLease requestLease = granted.lease()) {
				return callProvider(command, destination.get(), requestLease);
			}
		}
        catch(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure rejected){return rejected.code()==com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?new FindSavedPlaceWalkingRouteResult.DataEpochExpired():new FindSavedPlaceWalkingRouteResult.PlaceCapabilityUnavailable();}
		catch (SavedPlaceWalkingRouteDestinationReadFailure failure) {
            return switch(failure.kind()){
                case TEMPORARY->new FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable();
                case CONTRACT_REQUIRED->new FindSavedPlaceWalkingRouteResult.ContractRequired();
                case PLACE_CAPABILITY_UNAVAILABLE->new FindSavedPlaceWalkingRouteResult.PlaceCapabilityUnavailable();
                case PLACE_DATA_EPOCH_EXPIRED->new FindSavedPlaceWalkingRouteResult.DataEpochExpired();
                case INTERNAL->new FindSavedPlaceWalkingRouteResult.InternalError();
            };
		}
		catch (RuntimeException failure) {
			return new FindSavedPlaceWalkingRouteResult.InternalError();
		}
	}

	private Optional<Destination> readDestination(FindSavedPlaceWalkingRouteCommand command) {
		long remainingNanos = command.deadlineNanos() - System.nanoTime();
		if (remainingNanos <= 0 || command.cancellation().isCancelled()) {
			throw new SavedPlaceWalkingRouteDestinationReadFailure(
					SavedPlaceWalkingRouteDestinationReadFailure.Kind.TEMPORARY, null);
		}
        return this.transactions.read(Duration.ofNanos(remainingNanos),()->{
            try{var reader=neutralReader.get();if(reader!=null&&reader.contains(command.ownerId(),command.cardId(),command.deadlineNanos())){
                if(!command.neutralContract())throw new SavedPlaceWalkingRouteDestinationReadFailure(SavedPlaceWalkingRouteDestinationReadFailure.Kind.CONTRACT_REQUIRED,null);
                var found=reader.read(command.ownerId(),command.cardId(),command.deadlineNanos());
                if(found.isPresent()&&"neutral-v1".equals(command.placeContract())&&found.orElseThrow().identityScheme()!=com.pinpop.savedplacecard.application.port.in.NeutralSavedPlaceProjection.IdentityScheme.OWNER_PRIVATE_V1)
                    throw new SavedPlaceWalkingRouteDestinationReadFailure(SavedPlaceWalkingRouteDestinationReadFailure.Kind.CONTRACT_REQUIRED,null);
                if(found.isEmpty()||found.orElseThrow().observation().coordinate()==null)return Optional.empty();
                var pair=found.orElseThrow().observation().coordinate();return Optional.of(new Destination(pair.lng().doubleValue(),pair.lat().doubleValue()));
            }
            if(command.neutralContract()){
                if(reader!=null&&reader.containsLegacy(command.ownerId(),command.cardId(),command.deadlineNanos()))throw new SavedPlaceWalkingRouteDestinationReadFailure(SavedPlaceWalkingRouteDestinationReadFailure.Kind.PLACE_DATA_EPOCH_EXPIRED,null);
                return destinations.findActivePrivateDestination(command.ownerId(),command.cardId());
            }
            return destinations.findActiveOwnerDestination(command.ownerId(),command.cardId());
            }catch(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure denied){throw new SavedPlaceWalkingRouteDestinationReadFailure(denied.code()==com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?SavedPlaceWalkingRouteDestinationReadFailure.Kind.PLACE_DATA_EPOCH_EXPIRED:SavedPlaceWalkingRouteDestinationReadFailure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}
        });
	}

	private FindSavedPlaceWalkingRouteResult callProvider(
			FindSavedPlaceWalkingRouteCommand command,
			Destination destination,
			AdmissionLease requestLease) {
		StageAdmissionResult stageResult = this.concurrency.acquireStage(
				new StageAdmissionCommand(requestLease, ProviderStage.KAKAO,
						command.deadlineNanos(),
						command.cancellation()::isCancelled));
		if (stageResult instanceof StageAdmissionResult.Rejected rejected) {
			return concurrencyRejection(rejected.outcome());
		}
		StageAdmissionResult.Granted granted = (StageAdmissionResult.Granted) stageResult;
		try (StageLease stage = granted.lease()) {
			stage.bindExecutionOwner();
			if (command.cancellation().isCancelled()
					|| command.deadlineNanos() - System.nanoTime() <= 0) {
				stage.complete("FAILED", "REQUEST_CANCELLED");
				return new FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable();
			}
            Destination current=destination;
            if(command.neutralContract()){var refreshed=readDestination(command);if(refreshed.isEmpty()){stage.complete("FAILED","DESTINATION_UNAVAILABLE");return new FindSavedPlaceWalkingRouteResult.NotFound();}current=refreshed.orElseThrow();}
			try {
				stage.recordDispatch(1);
				WalkingDirectionsProvider.Result result = this.provider.find(
						new WalkingDirectionsProvider.Request(
								command.originLongitude(), command.originLatitude(),
								current.longitude(), current.latitude(),
								command.deadlineNanos(),
								command.cancellation()::isCancelled));
				stage.complete(outcome(result), reason(result));
				return project(result);
			}
			catch (RuntimeException failure) {
				stage.complete("FAILED", "PROVIDER_TERMINAL");
				return new FindSavedPlaceWalkingRouteResult.InternalError();
			}
		}
	}

	private static FindSavedPlaceWalkingRouteResult concurrencyRejection(
			AdmissionOutcome outcome) {
		return switch (outcome) {
			case QUEUE_FULL -> new FindSavedPlaceWalkingRouteResult.RateLimited(false);
			case DEADLINE_EXCEEDED, CANCELLED, SHUTTING_DOWN ->
					new FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable();
			case GRANTED -> new FindSavedPlaceWalkingRouteResult.InternalError();
		};
	}

	private FindSavedPlaceWalkingRouteResult project(WalkingDirectionsProvider.Result result) {
		if (result instanceof WalkingDirectionsProvider.Result.Route route) {
			List<SavedPlaceWalkingRoute.Coordinate> coordinates = route.coordinates().stream()
					.map(value -> new SavedPlaceWalkingRoute.Coordinate(
							value.longitude(), value.latitude()))
					.toList();
			return new FindSavedPlaceWalkingRouteResult.Found(new SavedPlaceWalkingRoute(
					route.distanceMeters(), route.durationSeconds(), coordinates,
					this.attribution));
		}
		if (result instanceof WalkingDirectionsProvider.Result.NoPath) {
			return new FindSavedPlaceWalkingRouteResult.NoPath();
		}
		if (result instanceof WalkingDirectionsProvider.Result.ProviderQuotaExceeded) {
			return new FindSavedPlaceWalkingRouteResult.ProviderQuotaExceeded();
		}
		if (result instanceof WalkingDirectionsProvider.Result.TemporarilyUnavailable) {
			return new FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable();
		}
		return new FindSavedPlaceWalkingRouteResult.InternalError();
	}

	private static String outcome(WalkingDirectionsProvider.Result result) {
		if (result instanceof WalkingDirectionsProvider.Result.Route) return "SUCCEEDED";
		if (result instanceof WalkingDirectionsProvider.Result.ProviderQuotaExceeded) return "RATE_LIMITED";
		return "FAILED";
	}

	private static String reason(WalkingDirectionsProvider.Result result) {
		if (result instanceof WalkingDirectionsProvider.Result.Route) return "NONE";
		return "PROVIDER_TERMINAL";
	}

}
