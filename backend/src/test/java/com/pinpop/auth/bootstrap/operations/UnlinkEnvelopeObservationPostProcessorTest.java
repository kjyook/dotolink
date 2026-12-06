package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.SubjectLookup;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

class UnlinkEnvelopeObservationPostProcessorTest {

	@Test
	void noncanonicalEnvelopeEmitsInvalidRequestWithoutChangingTheMessage() {
		List<AuthObservation> recorded = new ArrayList<>();
		RabbitUnlinkEventCodec codec = new RabbitUnlinkEventCodec();
		UnlinkEnvelopeObservationPostProcessor processor =
				new UnlinkEnvelopeObservationPostProcessor(codec, recorded::add);
		Message message = message("{\"provider\":\"kakao\"}".getBytes());

		assertThat(processor.postProcessMessage(message)).isSameAs(message);
		assertThat(recorded).singleElement().satisfies(observation ->
				assertThat(observation).extracting(AuthObservation::channel,
						AuthObservation::stage, AuthObservation::outcome, AuthObservation::reason)
						.containsExactly(Channel.WORKER, Stage.UNLINK_WORKER,
								Outcome.TERMINAL_FAILURE, Reason.INVALID_REQUEST));
	}

	@Test
	void canonicalEnvelopeAndOtherQueuesAddNoEnvelopeObservation() {
		List<AuthObservation> recorded = new ArrayList<>();
		RabbitUnlinkEventCodec codec = new RabbitUnlinkEventCodec();
		UnlinkEnvelopeObservationPostProcessor processor =
				new UnlinkEnvelopeObservationPostProcessor(codec, recorded::add);
		UnlinkEvent event = new UnlinkEvent(UUID.randomUUID(), 0,
				new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]),
				Instant.parse("2026-08-20T00:00:00Z"), UnlinkReferrer.OTHER);

		processor.postProcessMessage(message(codec.encode(event)));
		MessageProperties other = new MessageProperties();
		other.setConsumerQueue("another.queue");
		processor.postProcessMessage(new Message(new byte[] { 1 }, other));

		assertThat(recorded).isEmpty();
	}

	private static Message message(byte[] body) {
		MessageProperties properties = new MessageProperties();
		properties.setConsumerQueue(RabbitUnlinkTopology.PRIMARY_QUEUE);
		return new Message(body, properties);
	}
}
