package com.pinpop.auth.bootstrap.operations;

import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;

/** Observes a noncanonical envelope, then leaves the existing reject path unchanged. */
public final class UnlinkEnvelopeObservationPostProcessor implements MessagePostProcessor {

	private final RabbitUnlinkEventCodec codec;

	private final AuthObservationEmitter observations;

	public UnlinkEnvelopeObservationPostProcessor(RabbitUnlinkEventCodec codec,
			AuthObservationPort observations) {
		this.codec = codec;
		this.observations = new AuthObservationEmitter(observations);
	}

	@Override
	public Message postProcessMessage(Message message) {
		if (!RabbitUnlinkTopology.PRIMARY_QUEUE.equals(
				message.getMessageProperties().getConsumerQueue())) {
			return message;
		}
		long started = System.nanoTime();
		try {
			this.codec.decode(message.getBody());
		}
		catch (IllegalArgumentException failure) {
			this.observations.emit(Channel.WORKER, Stage.UNLINK_WORKER,
					Outcome.TERMINAL_FAILURE, Reason.INVALID_REQUEST, started);
		}
		return message;
	}
}
