package com.pinpop.placeenrichment.worker.messaging;

import java.io.IOException;
import java.util.Objects;

import com.rabbitmq.client.Channel;

/** Exhaustive manual delivery action; there is no implicit Spring/default disposition. */
public final class ManualPlaceEnrichmentDelivery {
	private final WorkerDiagnosticObserver diagnostics;
	public ManualPlaceEnrichmentDelivery() { this(WorkerDiagnosticObserver.NONE); }
	public ManualPlaceEnrichmentDelivery(WorkerDiagnosticObserver diagnostics) {
		this.diagnostics = WorkerDiagnosticObserver.safe(diagnostics);
	}

	public void complete(Channel channel, long deliveryTag, Outcome outcome) throws IOException {
		Objects.requireNonNull(channel, "channel");
		Objects.requireNonNull(outcome, "outcome");
		if (deliveryTag <= 0) {
			throw new IllegalArgumentException("invalid delivery tag");
		}
		WorkerDiagnosticObserver.Result observed = WorkerDiagnosticObserver.Result.valueOf(outcome.name());
		this.diagnostics.event(WorkerDiagnosticObserver.Boundary.DELIVERY_INTENT, observed);
		try {
			switch (outcome ){
				case ACK -> { channel.basicAck(deliveryTag, false); }
				case NACK_REQUEUE -> { channel.basicNack(deliveryTag, false, true); }
				case REJECT_NO_REQUEUE -> { channel.basicReject(deliveryTag, false); }
			}
			this.diagnostics.event(WorkerDiagnosticObserver.Boundary.DELIVERY_RETURN, observed);
		}
		catch (IOException failure) {
			this.diagnostics.event(WorkerDiagnosticObserver.Boundary.DELIVERY_RETURN, WorkerDiagnosticObserver.Result.IO_FAILURE);
			throw failure;
		}
	}

	public enum Outcome {
		ACK,
		NACK_REQUEUE,
		REJECT_NO_REQUEUE
	}
}
