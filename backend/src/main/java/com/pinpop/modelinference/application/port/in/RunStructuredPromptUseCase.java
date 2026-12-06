package com.pinpop.modelinference.application.port.in;

/**
 * Executes one structured prompt with one provider call by default. Explicit NAVER_SOURCE_RECOVERY
 * permits at most two observed attempts within the original deadline; all other profiles keep one call. Business and provider failures are returned as
 * {@link RunStructuredPromptResult.Failed}; only programmer invariant violations throw.
 */
@FunctionalInterface
public interface RunStructuredPromptUseCase {

	RunStructuredPromptResult run(RunStructuredPromptCommand command);
}
