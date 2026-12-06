package com.pinpop.placeenrichment.bootstrap.worker;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;
import com.pinpop.placeenrichment.application.port.out.ObserveMapFirstDiagnosticsPort;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver;

/** Explicit bootstrap bridge; no domain/application dependency from the inbound layer. */
final class MapFirstWorkerDiagnosticBridge implements WorkerDiagnosticObserver {
	private final ObserveMapFirstDiagnosticsPort sink;
	MapFirstWorkerDiagnosticBridge(ObserveMapFirstDiagnosticsPort sink) { this.sink = sink; }
	@Override public Scope open() {
		var scope = MapFirstDiagnosticContext.open(this.sink::record);
		return scope::close;
	}

	@Override public void held(HoldReason reason) {
		com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason projected = switch (reason ){
			case NONE -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.NONE; case DATABASE_NOT_READY -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.DATABASE_NOT_READY;
			case RABBIT_NOT_READY -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.RABBIT_NOT_READY; case TOPOLOGY_NOT_READY -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.TOPOLOGY_NOT_READY;
			case PROVIDER_NOT_READY -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.PROVIDER_NOT_READY; case PUBLISH_NACK -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.PUBLISH_NACK;
			case PUBLISH_RETURNED -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.PUBLISH_RETURNED; case PUBLISH_TIMEOUT -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.PUBLISH_TIMEOUT;
			case PUBLISH_UNKNOWN -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.PUBLISH_UNKNOWN; case UNEXPECTED_INTERNAL -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.UNEXPECTED_INTERNAL;
		};
		MapFirstDiagnosticContext.report(Stage.CONSUMER, Branch.CONSUMER_DECIDE, Outcome.HOLD, projected);
	}
	@Override public void event(Boundary boundary, Result result) {
		Stage stage = switch (boundary ){
			case DECODE, READINESS, CONSUMER, HOLD -> Stage.CONSUMER;
			case RECONCILE -> Stage.RECONCILIATION; case DELIVERY_INTENT, DELIVERY_RETURN -> Stage.DELIVERY;
		};
		Branch branch = switch (boundary ){
			case DECODE -> Branch.DELIVERY_DECODE; case READINESS -> Branch.DELIVERY_READINESS;
			case CONSUMER -> Branch.CONSUMER_WORKER; case HOLD -> Branch.CONSUMER_DECIDE;
			case RECONCILE -> Branch.RECONCILE; case DELIVERY_INTENT -> Branch.DELIVERY_INTENT;
			case DELIVERY_RETURN -> Branch.DELIVERY_RETURN;
		};
		Outcome outcome = switch (result ){
			case PASSED -> Outcome.PASSED; case POISON -> Outcome.REJECTED;
			case DOWN -> Outcome.HOLD; case UNEXPECTED, IO_FAILURE -> Outcome.THROWN;
			case HOLD -> Outcome.HOLD; case ACK -> Outcome.ACK;
			case NACK_REQUEUE -> Outcome.NACK; case REJECT_NO_REQUEUE -> Outcome.REJECT;
		};
		com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason reason = switch (result ){
			case POISON -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.POISON; case DOWN -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.READINESS_DOWN;
			case UNEXPECTED -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.UNEXPECTED_INTERNAL; case IO_FAILURE -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.CHANNEL_IO_FAILURE;
			case ACK -> boundary == Boundary.DELIVERY_RETURN ? com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.ACTUAL_ACK_RETURNED : com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.NONE;
			case NACK_REQUEUE -> boundary == Boundary.DELIVERY_RETURN ? com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.ACTUAL_NACK_RETURNED : com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.NONE;
			case REJECT_NO_REQUEUE -> boundary == Boundary.DELIVERY_RETURN ? com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.ACTUAL_REJECT_RETURNED : com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.NONE;
			case PASSED -> switch (boundary ){
				case DECODE -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.REQUEST_DECODED;
				case READINESS -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.READINESS_PASSED;
				case RECONCILE -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.RECONCILIATION_RETURNED;
				default -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.WORKER_RETURNED;
			};
			case HOLD -> com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.NONE;
		};
		MapFirstDiagnosticContext.report(stage, branch, outcome, reason);
	}
}
