package com.pinpop.extraction.architecture.fixtures.signature.application.port.in;

import java.util.List;

import com.pinpop.extraction.architecture.fixtures.signature.infrastructure.ExternalPayload;

public interface InvalidPort {

	List<ExternalPayload> load();
}
