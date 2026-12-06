package com.pinpop.runtimefixture.workerrepeatable.worker;

import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.scheduling.annotation.Scheduled;

class RepeatableWorkerInbound {

	@RabbitListener(queues = "fixture-one")
	@RabbitListener(queues = "fixture-two")
	void receive() {
	}

	@Scheduled(fixedDelay = 1_000)
	@Scheduled(fixedDelay = 2_000)
	void tick() {
	}

}
