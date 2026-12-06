package com.pinpop.providerconcurrency;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.DispatcherWorkerLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageBypassCommand;
import com.pinpop.providerconcurrency.application.port.in.StageLease;

/** Test-only explicit composition for suites whose concern predates the process-wide coordinator. */
public final class ProviderConcurrencyTestFixtures {

	private ProviderConcurrencyTestFixtures() {
	}

	public static ProviderConcurrencyCoordinator coordinator() {
		return new PermissiveCoordinator();
	}

	public static AdmissionLease admission() {
		return new TestAdmissionLease(ProviderRoute.PLACE_RESOLUTION);
	}

	public static AdmissionLease previewAdmission() {
		return new TestAdmissionLease(ProviderRoute.PREVIEW);
	}

	public static KakaoLookupDispatcher dispatcher(PlaceLookup placeLookup) {
		return new KakaoLookupDispatcher(placeLookup, coordinator());
	}

	public static KakaoLookupDispatcher dispatcher(
			PlaceLookup placeLookup, LongSupplier nanoTime) {
		return new KakaoLookupDispatcher(placeLookup, coordinator(), nanoTime);
	}

	private static final class PermissiveCoordinator implements ProviderConcurrencyCoordinator {

		@Override
		public AdmissionResult acquireRequest(RequestAdmissionCommand command) {
			return new AdmissionResult.Granted(new TestAdmissionLease(command.route()));
		}

		@Override
		public StageAdmissionResult acquireStage(StageAdmissionCommand command) {
			return grant(command);
		}

		@Override
		public StageAdmissionResult tryAcquireStage(StageAdmissionCommand command) {
			return grant(command);
		}

		private static StageAdmissionResult grant(StageAdmissionCommand command) {
			if (!command.requestLease().isActive()) {
				throw new IllegalStateException("test request lease is inactive");
			}
			AtomicBoolean active = new AtomicBoolean(true);
			return new StageAdmissionResult.Granted(new StageLease() {
				@Override
				public com.pinpop.providerconcurrency.application.port.in.ProviderStage stage() {
					return command.stage();
				}

				@Override
				public boolean isActive() {
					return active.get();
				}

				@Override
				public void bindExecutionOwner() {
				}

				@Override
				public void recordDispatch(int callOrdinal) {
				}

				@Override
				public void complete(String outcome, String reason) {
				}

				@Override
				public void close() {
					active.set(false);
				}
			});
		}

		@Override
		public void recordStageBypass(StageBypassCommand command) {
			if (!command.requestLease().isActive()) {
				throw new IllegalStateException("test request lease is inactive");
			}
		}

		@Override
		public DispatcherWorkerLease registerDispatcherWorker() {
			return () -> { };
		}

		@Override
		public void recordCleanupTerminal(
				AdmissionLease requestLease,
				String outcome,
				String reason) {
		}

		@Override
		public void recordTaskSnapshot(
				ProviderRoute route,
				long pending,
				long logicalLanes,
				long submitted,
				long live,
				long runnable) {
		}

		@Override
		public void recordRequestTaskSnapshot(
				AdmissionLease requestLease,
				long pending,
				long logicalLanes,
				long activeExecutions) {
		}

		@Override
		public void recordCancellationResidual(AdmissionLease requestLease) {
		}

		@Override
		public void recordCancellationRemoval(
				AdmissionLease requestLease,
				com.pinpop.providerconcurrency.application.port.in.ProviderStage stage,
				com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome outcome) {
		}

		@Override
		public void close() {
		}
	}

	private static final class TestAdmissionLease implements AdmissionLease {

		private final ProviderRoute route;
		private final AtomicBoolean active = new AtomicBoolean(true);

		private TestAdmissionLease(ProviderRoute route) {
			this.route = route;
		}

		@Override
		public ProviderRoute route() {
			return this.route;
		}

		@Override
		public boolean isActive() {
			return this.active.get();
		}

		@Override
		public boolean isCancellationRequested() {
			return false;
		}

		@Override
		public void close() {
			this.active.set(false);
		}
	}
}
