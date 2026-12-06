package com.pinpop.runtimefixture.workermeta.worker;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.scheduling.annotation.Scheduled;

class ComposedWorkerInbound {

	@FixtureRabbitListener
	void receive() {
	}

	@FixtureScheduled
	void tick() {
	}

	@Target(ElementType.METHOD)
	@Retention(RetentionPolicy.RUNTIME)
	@RabbitListener(queues = "fixture")
	private @interface FixtureRabbitListener {
	}

	@Target(ElementType.METHOD)
	@Retention(RetentionPolicy.RUNTIME)
	@Scheduled(fixedDelay = 1_000)
	private @interface FixtureScheduled {
	}

}
