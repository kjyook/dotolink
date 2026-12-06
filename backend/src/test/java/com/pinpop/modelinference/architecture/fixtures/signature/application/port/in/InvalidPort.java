package com.pinpop.modelinference.architecture.fixtures.signature.application.port.in;

import java.util.List;

import com.pinpop.modelinference.architecture.fixtures.signature.infrastructure.ExternalPayload;

public interface InvalidPort {

	List<ExternalPayload> load();
}
