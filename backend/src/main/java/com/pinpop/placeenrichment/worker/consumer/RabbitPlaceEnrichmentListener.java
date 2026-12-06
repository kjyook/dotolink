package com.pinpop.placeenrichment.worker.consumer;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Consumption;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldResolution;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.worker.messaging.ManualPlaceEnrichmentDelivery;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder.DecodedRequest;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder.TransportPoison;
import com.rabbitmq.client.Channel;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

/** Manual-disposition listener with no implicit/default fourth outcome. */
public final class RabbitPlaceEnrichmentListener {

	public static final String LISTENER_ID = "pinpopPlaceEnrichmentConsumer";

	public static final String CONTAINER_FACTORY = "placeEnrichmentConsumerContainerFactory";

	public static final String PRIMARY_QUEUE = "pinpop.place-enrichment.v1.primary";

	private final PlaceEnrichmentRequestDecoder decoder;

	private final ConsumePlaceEnrichmentJobUseCase consumer;

	private final ManualPlaceEnrichmentDelivery deliveries;

	private final PlaceEnrichmentConsumerPrerequisites prerequisites;

	private final PlaceEnrichmentConsumerReadiness readiness;

	private final PlaceEnrichmentConsumerHoldRecovery hold;

	private final ObservePlaceEnrichmentConsumerUseCase observation;
	private final WorkerDiagnosticObserver diagnostics;
    private final com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext traces;

	public RabbitPlaceEnrichmentListener(
			PlaceEnrichmentRequestDecoder decoder,
			ConsumePlaceEnrichmentJobUseCase consumer,
			ManualPlaceEnrichmentDelivery deliveries,
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness,
			PlaceEnrichmentConsumerHoldRecovery hold,
			ObservePlaceEnrichmentConsumerUseCase observation) {
		this(decoder, consumer, deliveries, prerequisites, readiness, hold, observation, WorkerDiagnosticObserver.NONE);
	}

	public RabbitPlaceEnrichmentListener(
			PlaceEnrichmentRequestDecoder decoder, ConsumePlaceEnrichmentJobUseCase consumer,
			ManualPlaceEnrichmentDelivery deliveries, PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness, PlaceEnrichmentConsumerHoldRecovery hold,
			ObservePlaceEnrichmentConsumerUseCase observation, WorkerDiagnosticObserver diagnostics) {
		this(decoder, consumer, deliveries, prerequisites, readiness, hold, observation, diagnostics,
                com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext.none());
    }

    public RabbitPlaceEnrichmentListener(PlaceEnrichmentRequestDecoder decoder, ConsumePlaceEnrichmentJobUseCase consumer,
            ManualPlaceEnrichmentDelivery deliveries, PlaceEnrichmentConsumerPrerequisites prerequisites,
            PlaceEnrichmentConsumerReadiness readiness, PlaceEnrichmentConsumerHoldRecovery hold,
            ObservePlaceEnrichmentConsumerUseCase observation, WorkerDiagnosticObserver diagnostics,
            com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext traces) {
        this.traces = traces;
        this.decoder = Objects.requireNonNull(decoder, "decoder");
		this.consumer = Objects.requireNonNull(consumer, "consumer");
		this.deliveries = Objects.requireNonNull(deliveries, "deliveries");
		this.prerequisites = Objects.requireNonNull(prerequisites, "prerequisites");
		this.readiness = Objects.requireNonNull(readiness, "readiness");
		this.hold = Objects.requireNonNull(hold, "hold");
		this.observation = Objects.requireNonNull(observation, "observation");
		this.diagnostics = WorkerDiagnosticObserver.safe(diagnostics);
	}

	@RabbitListener(id = LISTENER_ID, queues = PRIMARY_QUEUE,
			ackMode = "MANUAL", containerFactory = CONTAINER_FACTORY)
	public void receive(Message message, Channel channel) throws IOException {
		Object header = message == null || message.getMessageProperties() == null ? null : message.getMessageProperties().getHeader("traceparent");
        try (var scope = this.diagnostics.open();
             var trace = com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext.consumer(traces, header instanceof String text ? text : null)) { receiveWithinScope(message, channel); }
	}

	private void receiveWithinScope(Message message, Channel channel) throws IOException {
		long deliveryTag = message == null || message.getMessageProperties() == null
				? 0 : message.getMessageProperties().getDeliveryTag();
		DecodedRequest decoded;
		try {
			decoded = this.decoder.decode(message);
		}
		catch (TransportPoison failure) {
			this.diagnostics.event(WorkerDiagnosticObserver.Boundary.DECODE, WorkerDiagnosticObserver.Result.POISON);
			record(ObservePlaceEnrichmentConsumerUseCase.ObservationOutcome.REJECTED,
					ObservePlaceEnrichmentConsumerUseCase.Reason.TRANSPORT_POISON);
			this.deliveries.complete(channel, deliveryTag,
					ManualPlaceEnrichmentDelivery.Outcome.REJECT_NO_REQUEUE);
			{ return; }
		}
		this.diagnostics.event(WorkerDiagnosticObserver.Boundary.DECODE, WorkerDiagnosticObserver.Result.PASSED);

		PlaceEnrichmentConsumerPrerequisites.Check check;
		try {
			check = this.prerequisites.check(decoded.profile());
		}
		catch (RuntimeException failure) {
			this.diagnostics.event(WorkerDiagnosticObserver.Boundary.READINESS, WorkerDiagnosticObserver.Result.UNEXPECTED);
			resolveHeld(channel, deliveryTag,
					Consumption.hold(HoldReason.UNEXPECTED_INTERNAL),decoded.profile());
			{ return; }
		}
		if (!check.ready()) {
			this.diagnostics.event(WorkerDiagnosticObserver.Boundary.READINESS, WorkerDiagnosticObserver.Result.DOWN);
			resolveHeld(channel, deliveryTag, Consumption.hold(check.reason()),decoded.profile());
			{ return; }
		}
		this.readiness.ready();
		this.diagnostics.event(WorkerDiagnosticObserver.Boundary.READINESS, WorkerDiagnosticObserver.Result.PASSED);
		Consumption consumption;
		try {
			consumption = this.consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(
					decoded.jobId(), decoded.providerPlaceId(), decoded.requestedAt(), decoded.profile()));
		}
		catch (RuntimeException failure) {
			this.diagnostics.event(WorkerDiagnosticObserver.Boundary.CONSUMER, WorkerDiagnosticObserver.Result.UNEXPECTED);
			consumption = Consumption.hold(HoldReason.UNEXPECTED_INTERNAL);
		}
		switch (consumption.outcome() ){
			case ACK -> { this.deliveries.complete(
					channel, deliveryTag, ManualPlaceEnrichmentDelivery.Outcome.ACK); }
			case REJECT_NO_REQUEUE -> { this.deliveries.complete(
					channel, deliveryTag,
					ManualPlaceEnrichmentDelivery.Outcome.REJECT_NO_REQUEUE); }
			case HOLD_THEN_NACK_REQUEUE -> { resolveHeld(channel, deliveryTag, consumption,decoded.profile()); }
		}
	}

	private void resolveHeld(
			Channel channel,
			long deliveryTag,
			Consumption initial,String profile) throws IOException {
		try (var held = this.readiness.beginHold(initial.holdReason())) {
			resolveHeld(channel, deliveryTag, initial, profile, held);
		}
	}

	private void resolveHeld(Channel channel, long deliveryTag, Consumption initial, String profile,
			PlaceEnrichmentConsumerReadiness.Hold held) throws IOException {
		Consumption current = initial;
        int decisions=0;
        boolean neutral=ConsumePlaceEnrichmentJobUseCase.NEUTRAL.equals(profile);
		while (!neutral||decisions++<6){
			this.diagnostics.held(current.holdReason());
			if (!this.hold.awaitReady(current.holdReason(),profile)) {
				completeHeld(channel, deliveryTag,
						ManualPlaceEnrichmentDelivery.Outcome.NACK_REQUEUE, false, held);
				{ return; }
			}
			if (current.holdState() == null) {
				completeHeld(channel, deliveryTag,
						ManualPlaceEnrichmentDelivery.Outcome.NACK_REQUEUE, true, held);
				{ return; }
			}
			HoldResolution resolution;
			try {
				resolution = this.consumer.reconcile(current.holdState());
			}
			catch (RuntimeException failure) {
				this.diagnostics.event(WorkerDiagnosticObserver.Boundary.RECONCILE, WorkerDiagnosticObserver.Result.UNEXPECTED);
				resolution = HoldResolution.retry(HoldReason.UNEXPECTED_INTERNAL);
			}
			switch (resolution.status() ){
				case ACK -> { completeHeld(channel, deliveryTag,
						ManualPlaceEnrichmentDelivery.Outcome.ACK, true, held); }
				case REJECT_NO_REQUEUE -> { completeHeld(channel, deliveryTag,
						ManualPlaceEnrichmentDelivery.Outcome.REJECT_NO_REQUEUE, true, held); }
				case NACK_REQUEUE -> { completeHeld(channel, deliveryTag,
						ManualPlaceEnrichmentDelivery.Outcome.NACK_REQUEUE, true, held); }
				case RETRY_PROBE -> {
					current = Consumption.hold(resolution.reason(), current.holdState());
					continue;
				}
			}
			{ return; }
		}
        completeHeld(channel,deliveryTag,ManualPlaceEnrichmentDelivery.Outcome.NACK_REQUEUE,false,held);
	}

	private void completeHeld(
			Channel channel,
			long deliveryTag,
			ManualPlaceEnrichmentDelivery.Outcome outcome,
			boolean resumeReady, PlaceEnrichmentConsumerReadiness.Hold held) throws IOException {
		this.deliveries.complete(channel, deliveryTag, outcome);
		held.complete(resumeReady);
	}

	private void record(
			ObservePlaceEnrichmentConsumerUseCase.ObservationOutcome outcome,
			ObservePlaceEnrichmentConsumerUseCase.Reason reason) {
		this.observation.record(new ObservePlaceEnrichmentConsumerUseCase.Event(
				ObservePlaceEnrichmentConsumerUseCase.Stage.MESSAGE_DECODE,
				outcome, reason, Duration.ZERO, 1));
	}
}
