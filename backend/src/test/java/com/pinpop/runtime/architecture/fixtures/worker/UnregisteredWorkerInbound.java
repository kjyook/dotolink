package com.pinpop.runtimefixture.worker;

import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.scheduling.annotation.Scheduled;

class UnregisteredWorkerInbound {

	@RabbitListener(queues = "fixture")
	void receive() {
	}

	@Scheduled(fixedDelay = 1_000)
	void tick() {
	}
}
