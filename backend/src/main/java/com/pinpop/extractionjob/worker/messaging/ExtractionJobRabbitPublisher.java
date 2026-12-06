package com.pinpop.extractionjob.worker.messaging;

import com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

/** Mandatory persistent publisher that succeeds only after a broker confirm and no return. */
public final class ExtractionJobRabbitPublisher {

	public static final String EXCHANGE = "pinpop.extraction.jobs.v1";
	public static final String ROUTING_KEY = "run";
	private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);

	private final ConnectionFactory connections;
	private final ExtractionJobMessageCodec codec;

	public ExtractionJobRabbitPublisher(
			ConnectionFactory connections, ExtractionJobMessageCodec codec) {
        this.connections = Objects.requireNonNull(connections, "connections");
		this.codec = Objects.requireNonNull(codec, "codec");
	}

	public boolean publish(UUID jobId) {
		return publish(jobId, () -> true);
	}

	public boolean publish(UUID jobId, BooleanSupplier finalEligibility) {
        return publish(jobId, finalEligibility, null);
    }

    public boolean publish(UUID jobId, BooleanSupplier finalEligibility, String originTraceparent) {
        return publishWithinScope(jobId, finalEligibility, ExtractionJobTraceContext.normalize(originTraceparent));
    }

    private boolean publishWithinScope(UUID jobId, BooleanSupplier finalEligibility, String carrier) {
        Objects.requireNonNull(finalEligibility, "finalEligibility");
		byte[] body = this.codec.encode(jobId);
		AtomicBoolean returned = new AtomicBoolean();
		Connection connection = null;
		Channel channel = null;
		try {
			connection = this.connections.createConnection();
			channel = connection.createChannel(false);
			channel.confirmSelect();
			channel.addReturnListener((replyCode, replyText, exchange, routingKey,
					properties, returnedBody) -> returned.set(true));
			AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
					.contentType("application/json").contentEncoding("UTF-8")
					.deliveryMode(2).messageId(jobId.toString())
                    .headers(carrier == null ? null : java.util.Map.of("traceparent", carrier)).build();
			// Connection/channel/confirm negotiation happens before the last durable fence.
			// If it consumed the lease/deadline window, no broker write is attempted.
			if (!finalEligibility.getAsBoolean()) return false;
			channel.basicPublish(EXCHANGE, ROUTING_KEY, true, properties, body);
			boolean confirmed = channel.waitForConfirms(CONFIRM_TIMEOUT.toMillis());
			return confirmed && !returned.get();
		}
		catch (TimeoutException | InterruptedException failure) {
			if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
			return false;
		}
		catch (Exception failure) {
			return false;
		}
		finally {
			try { if (channel != null) channel.close(); } catch (Exception ignored) { }
			try { if (connection != null) connection.close(); } catch (Exception ignored) { }
		}
	}
}
