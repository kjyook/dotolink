package com.pinpop.runtime.bootstrap;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.type.AnnotationMetadata;

/** API owns the graph. An enrichment-only Worker composes just model/coordinator capability. */
public final class ProviderPipelineRuntimeCondition implements Condition {

	@Override
	public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
		var environment = context.getEnvironment();
		if (!environment.matchesProfiles("worker")) return true;
		boolean extraction = flag(environment, "pinpop.extraction-jobs.enabled")
				&& flag(environment, "pinpop.extraction-jobs.worker-enabled");
		if (extraction) return true;
		if (!(metadata instanceof AnnotationMetadata type)
				|| !(type.getClassName().equals(
						"com.pinpop.modelinference.bootstrap.ModelInferenceBootstrapConfiguration")
						|| type.getClassName().equals(
								"com.pinpop.providerconcurrency.bootstrap.ProviderConcurrencyBootstrapConfiguration"))) {
			return false;
		}
		return flag(environment, "pinpop.place-enrichment.consumer-enabled")
				&& (flag(environment, "pinpop.place-enrichment.map-first-worker-enabled")
				|| flag(environment, "pinpop.recommendation.enabled"));
	}

	private static boolean flag(org.springframework.core.env.Environment environment, String key) {
		String value = environment.getProperty(key, "false");
		if (!("true".equals(value) || "false".equals(value))) {
			throw new IllegalArgumentException(key + " must be exact lowercase true or false");
		}
		return Boolean.parseBoolean(value);
	}
}
