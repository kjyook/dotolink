package com.pinpop.auth.worker.account;

import java.io.IOException;
import java.time.Duration;

import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase.Outcome;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort.Route;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;
import com.rabbitmq.client.Channel;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

/** Manual-ack listener: a database commit or confirmed retry publish always precedes ACK. */
public final class RabbitUnlinkListener {

	public static final String LISTENER_ID = "pinpopAuthUnlinkListener";

	private final ProcessUnlinkEventUseCase processor;

	private final PublishUnlinkEventPort publisher;

	private final RabbitUnlinkEventCodec codec;

	private final AuthUnlinkInvariantReadiness readiness;

	public RabbitUnlinkListener(ProcessUnlinkEventUseCase processor,
			PublishUnlinkEventPort publisher, RabbitUnlinkEventCodec codec,
			AuthUnlinkInvariantReadiness readiness) {
		this.processor = processor;
		this.publisher = publisher;
		this.codec = codec;
		this.readiness = readiness;
	}

	@RabbitListener(id = LISTENER_ID, queues = RabbitUnlinkTopology.PRIMARY_QUEUE,
			ackMode = "MANUAL")
	public void receive(Message message, Channel channel) throws IOException {
		long tag = message.getMessageProperties().getDeliveryTag();
		UnlinkEvent event;
		try {
			event = this.codec.decode(message.getBody());
		}
		catch (IllegalArgumentException failure) {
			channel.basicReject(tag, false);
			return;
		}
		Outcome outcome;
		try {
			outcome = this.processor.process(event);
		}
		catch (RuntimeException failure) {
			channel.basicNack(tag, false, true);
			return;
		}
		dispatch(outcome, event, tag, channel);
	}

	private void dispatch(Outcome outcome, UnlinkEvent event, long tag, Channel channel)
			throws IOException {
		switch (outcome) {
			case COMMITTED, DUPLICATE, STALE_ACK -> channel.basicAck(tag, false);
			case TERMINAL_INVARIANT -> {
				this.readiness.markTerminalInvariant();
				channel.basicReject(tag, false);
			}
			case FUTURE_RETRY -> retryOnce(event, tag, channel);
		}
	}

	private void retryOnce(UnlinkEvent event, long tag, Channel channel) throws IOException {
		if (event.deliveryAttempt() == 3) {
			channel.basicReject(tag, false);
			return;
		}
		UnlinkEvent next = event.nextAttempt();
		boolean published;
		try {
			published = this.publisher.publishConfirmed(next, route(next.deliveryAttempt()),
					Duration.ofMillis(750));
		}
		catch (RuntimeException failure) {
			published = false;
		}
		if (published) {
			channel.basicAck(tag, false);
		}
		else {
			channel.basicNack(tag, false, true);
		}
	}

	private static Route route(int attempt) {
		return switch (attempt) {
			case 1 -> Route.RETRY_1M;
			case 2 -> Route.RETRY_5M;
			case 3 -> Route.RETRY_30M;
			default -> throw new IllegalArgumentException("invalid retry attempt");
		};
	}
}
