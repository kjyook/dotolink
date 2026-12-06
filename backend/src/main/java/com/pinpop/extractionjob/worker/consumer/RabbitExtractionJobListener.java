package com.pinpop.extractionjob.worker.consumer;

import java.io.IOException;
import java.util.Objects;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import com.rabbitmq.client.Channel;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext;

/** Manual ACK consumer with bounded concurrency and prefetch one and poison-to-DLQ behavior. */
public final class RabbitExtractionJobListener {

	public static final String QUEUE = "pinpop.extraction.jobs.v1.ready";
	public static final String FACTORY = "extractionJobListenerContainerFactory";
	private final ExtractionJobMessageCodec codec;
	private final RunExtractionJobUseCase jobs;
	private final RecoveryBackoff recoveryBackoff;
    private final ExtractionJobTraceContext traces;

    @org.springframework.beans.factory.annotation.Autowired
	public RabbitExtractionJobListener(
			ExtractionJobMessageCodec codec, RunExtractionJobUseCase jobs) {
		this(codec, jobs, () -> Thread.sleep(5_000), ExtractionJobTraceContext.none());
	}

	RabbitExtractionJobListener(
			ExtractionJobMessageCodec codec, RunExtractionJobUseCase jobs,
			RecoveryBackoff recoveryBackoff) {
		this(codec, jobs, recoveryBackoff, ExtractionJobTraceContext.none());
    }

    public RabbitExtractionJobListener(ExtractionJobMessageCodec codec, RunExtractionJobUseCase jobs, ExtractionJobTraceContext traces) {
        this(codec, jobs, () -> Thread.sleep(5_000), traces);
    }

    private RabbitExtractionJobListener(ExtractionJobMessageCodec codec, RunExtractionJobUseCase jobs,
            RecoveryBackoff recoveryBackoff, ExtractionJobTraceContext traces) {
        this.traces = traces;
        this.codec = Objects.requireNonNull(codec, "codec");
		this.jobs = Objects.requireNonNull(jobs, "jobs");
		this.recoveryBackoff = Objects.requireNonNull(recoveryBackoff, "recoveryBackoff");
	}

	@RabbitListener(id = "pinpopExtractionJobConsumer", queues = QUEUE,
			ackMode = "MANUAL", concurrency = "${pinpop.extraction-jobs.consumers:1}", containerFactory = FACTORY)
	public void receive(Message message, Channel channel) throws IOException {
		Object header = message == null || message.getMessageProperties() == null ? null : message.getMessageProperties().getHeader("traceparent");
        try (var scope = ExtractionJobTraceContext.consumer(traces, header instanceof String text ? text : null)) {
            receiveWithinScope(message, channel);
        }
    }

    private void receiveWithinScope(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
		try {
			switch (this.jobs.run(this.codec.decode(message))) {
				case ACK -> channel.basicAck(tag, false);
				case REJECT_NO_REQUEUE -> channel.basicReject(tag, false);
				case NACK_REQUEUE -> nackAfterRecoveryBackoff(channel, tag);
			}
		}
		catch (ExtractionJobMessageCodec.Poison poison) {
			channel.basicReject(tag, false);
		}
		catch (RuntimeException unavailable) {
			nackAfterRecoveryBackoff(channel, tag);
		}
	}

	private void nackAfterRecoveryBackoff(Channel channel, long tag) throws IOException {
		try {
			this.recoveryBackoff.await();
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		}
		channel.basicNack(tag, false, true);
	}

	@FunctionalInterface
	interface RecoveryBackoff {
		void await() throws InterruptedException;
	}
}
