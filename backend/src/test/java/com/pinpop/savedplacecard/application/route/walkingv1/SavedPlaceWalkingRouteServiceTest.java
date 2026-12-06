package com.pinpop.savedplacecard.application.route.walkingv1;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservationPort;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteCommand;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteResult;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationRepository;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.WalkingDirectionsProvider;
import com.pinpop.savedplacecard.application.service.route.walkingv1.ProcessLocalWalkingRouteAdmission;
import com.pinpop.savedplacecard.application.service.route.walkingv1.ProcessLocalWalkingRouteAdmission.Attempt;
import com.pinpop.savedplacecard.application.service.route.walkingv1.SavedPlaceWalkingRouteService;
import org.junit.jupiter.api.Test;

/** All IDs, coordinates and metrics are repository-fixed synthetic non-user PP-238 values. */
class SavedPlaceWalkingRouteServiceTest {

	private static final UUID OWNER =
			UUID.fromString("10000000-0000-0000-0000-000000000238");
	private static final UUID CARD =
			UUID.fromString("20000000-0000-0000-0000-000000000238");

    @Test void principalCapacityAndUserLimitsKeepTheirDistinctInternalReasons() {
        var admission = new ProcessLocalWalkingRouteAdmission(10, 1, 1);
        long deadline = System.nanoTime() + 10_000_000_000L;
        var granted = (Attempt.Granted) admission.tryAdmit(OWNER, deadline, () -> false);
        try {
            assertThat(((Attempt.RateLimited) admission.tryAdmit(OWNER, deadline, () -> false)).userQuota()).isTrue();
            assertThat(((Attempt.RateLimited) admission.tryAdmit(UUID.randomUUID(), deadline, () -> false)).userQuota()).isFalse();
        } finally { granted.lease().close(); }
    }

	@Test
	void closesTheReadTransactionBeforeItsOnlyKakaoDispatchAndReleasesAllLeases() {
		AtomicBoolean inTransaction = new AtomicBoolean();
		AtomicInteger providerCalls = new AtomicInteger();
		BoundedProviderConcurrencyCoordinator concurrency = coordinator();
		SavedPlaceWalkingRouteService service = new SavedPlaceWalkingRouteService(
				(owner, card) -> Optional.of(destination()),
				(remaining, work) -> {
					assertThat(remaining).isPositive();
					assertThat(inTransaction.compareAndSet(false, true)).isTrue();
					try {
						return work.get();
					}
					finally {
						inTransaction.set(false);
					}
				},
				request -> {
					assertThat(inTransaction.get()).isFalse();
					assertThat(request.originLongitude()).isEqualTo(127.1);
					assertThat(request.destinationLatitude()).isEqualTo(37.3);
					providerCalls.incrementAndGet();
					return route();
				},
				new ProcessLocalWalkingRouteAdmission(10, 1, 100),
				concurrency, "Kakao Map");

		FindSavedPlaceWalkingRouteResult result = service.find(command());

		assertThat(result).isInstanceOf(FindSavedPlaceWalkingRouteResult.Found.class);
		assertThat(providerCalls).hasValue(1);
		concurrency.close();
	}

	@Test
	void missingOrNonOwnerDestinationIsTheSameNotFoundWithProviderZero() {
		AtomicInteger providerCalls = new AtomicInteger();
		BoundedProviderConcurrencyCoordinator concurrency = coordinator();
		SavedPlaceWalkingRouteService service = service(
				(owner, card) -> Optional.empty(), request -> {
					providerCalls.incrementAndGet();
					return route();
				}, concurrency, new ProcessLocalWalkingRouteAdmission(10, 1, 100));

		assertThat(service.find(command()))
				.isInstanceOf(FindSavedPlaceWalkingRouteResult.NotFound.class);
		assertThat(providerCalls).hasValue(0);
		concurrency.close();
	}

	@Test
	void mapsClosedProviderFailuresAndAlwaysReleasesThePrincipalSlot() {
		AtomicInteger calls = new AtomicInteger();
		BoundedProviderConcurrencyCoordinator concurrency = coordinator();
		WalkingDirectionsProvider provider = request -> switch (calls.getAndIncrement()) {
			case 0 -> new WalkingDirectionsProvider.Result.TemporarilyUnavailable();
			case 1 -> new WalkingDirectionsProvider.Result.NoPath();
			case 2 -> new WalkingDirectionsProvider.Result.ProviderQuotaExceeded();
			default -> new WalkingDirectionsProvider.Result.InternalError();
		};
		SavedPlaceWalkingRouteService service = service(
				(owner, card) -> Optional.of(destination()), provider, concurrency,
				new ProcessLocalWalkingRouteAdmission(10, 1, 100));

		assertThat(service.find(command())).isInstanceOf(
				FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable.class);
		assertThat(service.find(command())).isInstanceOf(
				FindSavedPlaceWalkingRouteResult.NoPath.class);
		assertThat(service.find(command())).isInstanceOf(
				FindSavedPlaceWalkingRouteResult.ProviderQuotaExceeded.class);
		assertThat(service.find(command())).isInstanceOf(
				FindSavedPlaceWalkingRouteResult.InternalError.class);
		assertThat(calls).hasValue(4);
		concurrency.close();
	}

	@Test
	void principalBudgetRemainsButNoProviderWideCounterPreblocksCalls() {
		AtomicInteger calls = new AtomicInteger();
		BoundedProviderConcurrencyCoordinator concurrency = coordinator();
		SavedPlaceWalkingRouteService service = service(
				(owner, card) -> Optional.of(destination()), request -> {
					calls.incrementAndGet();
					return route();
				}, concurrency, new ProcessLocalWalkingRouteAdmission(2, 1, 100));

		assertThat(service.find(command()))
				.isInstanceOf(FindSavedPlaceWalkingRouteResult.Found.class);
		assertThat(service.find(command()))
				.isInstanceOf(FindSavedPlaceWalkingRouteResult.Found.class);
		assertThat(service.find(command()))
				.isInstanceOf(FindSavedPlaceWalkingRouteResult.RateLimited.class);
		assertThat(calls).hasValue(2);
		concurrency.close();
	}

	@Test
	void principalActiveSlotIsProcessLocalBoundedAndReleased() {
		ProcessLocalWalkingRouteAdmission admission =
				new ProcessLocalWalkingRouteAdmission(3, 1, 100);
		long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
		Attempt firstAttempt = admission.tryAdmit(OWNER, deadline, () -> false);
		assertThat(firstAttempt).isInstanceOf(Attempt.Granted.class);
		ProcessLocalWalkingRouteAdmission.Lease first =
				((Attempt.Granted) firstAttempt).lease();
		assertThat(admission.tryAdmit(OWNER, deadline, () -> false))
				.isInstanceOf(Attempt.RateLimited.class);
		first.close();
		Attempt nextAttempt = admission.tryAdmit(OWNER, deadline, () -> false);
		assertThat(nextAttempt).isInstanceOf(Attempt.Granted.class);
		ProcessLocalWalkingRouteAdmission.Lease next =
				((Attempt.Granted) nextAttempt).lease();
		next.close();
	}

	@Test
	void deadlineAndCancellationAreTemporaryBeforeDestinationOrProviderWork() {
		AtomicInteger destinationReads = new AtomicInteger();
		AtomicInteger providerCalls = new AtomicInteger();
		BoundedProviderConcurrencyCoordinator concurrency = coordinator();
		SavedPlaceWalkingRouteService service = service((owner, card) -> {
			destinationReads.incrementAndGet();
			return Optional.of(destination());
		}, request -> {
			providerCalls.incrementAndGet();
			return route();
		}, concurrency, new ProcessLocalWalkingRouteAdmission(10, 1, 100));

		FindSavedPlaceWalkingRouteCommand expired = new FindSavedPlaceWalkingRouteCommand(
				OWNER, CARD, 127.1, 37.2, System.nanoTime() - 1, () -> false);
		FindSavedPlaceWalkingRouteCommand cancelled = new FindSavedPlaceWalkingRouteCommand(
				OWNER, CARD, 127.1, 37.2,
				System.nanoTime() + Duration.ofSeconds(5).toNanos(), () -> true);

		assertThat(service.find(expired)).isInstanceOf(
				FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable.class);
		assertThat(service.find(cancelled)).isInstanceOf(
				FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable.class);
		assertThat(destinationReads).hasValue(0);
		assertThat(providerCalls).hasValue(0);
		concurrency.close();
	}

	@Test
	void providerCoordinatorShutdownIsTemporaryAndDoesNotDispatch() {
		AtomicInteger providerCalls = new AtomicInteger();
		BoundedProviderConcurrencyCoordinator concurrency = coordinator();
		concurrency.close();
		SavedPlaceWalkingRouteService service = service(
				(owner, card) -> Optional.of(destination()), request -> {
					providerCalls.incrementAndGet();
					return route();
				}, concurrency, new ProcessLocalWalkingRouteAdmission(10, 1, 100));

		assertThat(service.find(command())).isInstanceOf(
				FindSavedPlaceWalkingRouteResult.TemporarilyUnavailable.class);
		assertThat(providerCalls).hasValue(0);
	}

	private static SavedPlaceWalkingRouteService service(
			SavedPlaceWalkingRouteDestinationRepository destinations,
			WalkingDirectionsProvider provider,
			BoundedProviderConcurrencyCoordinator concurrency,
			ProcessLocalWalkingRouteAdmission admission) {
		return new SavedPlaceWalkingRouteService(
				destinations, (remaining, work) -> work.get(), provider, admission,
				concurrency, "Kakao Map");
	}

	private static FindSavedPlaceWalkingRouteCommand command() {
		return new FindSavedPlaceWalkingRouteCommand(
				OWNER, CARD, 127.1, 37.2,
				System.nanoTime() + Duration.ofSeconds(5).toNanos(), () -> false);
	}

	private static SavedPlaceWalkingRouteDestinationRepository.Destination destination() {
		return new SavedPlaceWalkingRouteDestinationRepository.Destination(127.2, 37.3);
	}

	private static WalkingDirectionsProvider.Result.Route route() {
		return new WalkingDirectionsProvider.Result.Route(100, 60, List.of(
				new WalkingDirectionsProvider.Coordinate(127.1, 37.2),
				new WalkingDirectionsProvider.Coordinate(127.2, 37.3)));
	}

	private static BoundedProviderConcurrencyCoordinator coordinator() {
		return new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED,
				ProviderConcurrencyObservationPort.noOp());
	}
}
