package com.pinpop.extraction.application.port.in;

/** Starts the shared deadline and cancellation context for one incoming preview request. */
@FunctionalInterface
public interface ExtractionRequestContextFactory {

	ExtractionRequestContext start();
}
