package com.pinpop.modelinference.architecture.fixtures.crossfeature.application.service;

import com.pinpop.extraction.application.port.in.ExtractionPreviewUseCase;

/**
 * A consumer import that ADR 0005 would allow from a service, but that the capability rules
 * still reject because the capability may not know its consumers.
 */
public record ConsumerBoundService(ExtractionPreviewUseCase consumerUseCase) {
}
