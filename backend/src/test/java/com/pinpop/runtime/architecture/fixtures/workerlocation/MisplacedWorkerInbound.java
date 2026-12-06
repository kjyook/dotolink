package com.pinpop.runtimefixture.workerlocation.application;

import org.springframework.scheduling.annotation.Scheduled;

class MisplacedWorkerInbound {

	@Scheduled(fixedDelay = 1_000)
	void tick() {
	}

}
