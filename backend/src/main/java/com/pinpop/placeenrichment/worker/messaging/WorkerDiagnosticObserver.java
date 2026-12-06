package com.pinpop.placeenrichment.worker.messaging;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;

/** JDK-only inbound seam. Bootstrap owns the feature typed-event/context translation. */
public interface WorkerDiagnosticObserver {
	Scope open();
	void event(Boundary boundary, Result result);
	default void held(HoldReason reason) { }




	enum Boundary { DECODE, READINESS, CONSUMER, HOLD, RECONCILE, DELIVERY_INTENT, DELIVERY_RETURN }
	enum Result { PASSED, POISON, DOWN, UNEXPECTED, HOLD, ACK, NACK_REQUEUE, REJECT_NO_REQUEUE, IO_FAILURE }
	interface Scope extends AutoCloseable { @Override void close(); }
	WorkerDiagnosticObserver NONE = new WorkerDiagnosticObserver() {
		public Scope open() { return () -> {}; }
		public void event(Boundary boundary, Result result) { }
	};

	static WorkerDiagnosticObserver safe(WorkerDiagnosticObserver observer) {
		WorkerDiagnosticObserver delegate = observer == null ? NONE : observer;
		return new WorkerDiagnosticObserver() {
			public Scope open() {
				try {
					Scope scope = delegate.open();
					var context = WorkerDiagnosticContext.open(this);
					return () -> { if (context.closeCurrent() ){ try { if (scope != null) scope.close(); } catch (RuntimeException unavailable) { } } };
				}
				catch (RuntimeException unavailable) { return () -> {}; }
			}
			public void event(Boundary boundary, Result result) {
				try { delegate.event(boundary, result); } catch (RuntimeException unavailable) { }
			}
			public void held(HoldReason reason) { try { delegate.held(reason); } catch (RuntimeException unavailable) { } }

		};
	}
}
