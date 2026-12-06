package com.pinpop.extraction.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

import com.pinpop.extraction.application.port.out.InputRouteKind;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

class LoggingProviderObservationSinkTest {
	@Test
	void projectsOnlyClosedFieldsAndBoundsCountsAcrossAcquisitionAndCleanup() {
		try (var logs = new CapturedPipelineLogs(LoggingProviderObservationSink.class)) {
			var sink = new LoggingProviderObservationSink();
			sink.record(observation(ProviderObservation.Stage.ACQUISITION, null,
					"SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED", 3));
			for (var target : ProviderObservation.CleanupTarget.values()) {
				sink.record(observation(ProviderObservation.Stage.CLEANUP, target,
						"PROVIDER_CLEANUP_FAILED", 1));
			}
			sink.record(observation(ProviderObservation.Stage.ACQUISITION, null,
					"R7_FORBIDDEN_REASON", Integer.MAX_VALUE));
			assertThat(logs.events()).hasSize(9);
			assertThat(logs.messages().getFirst()).isEqualTo(
					"pipeline provider=APIFY stage=ACQUISITION event=OBSERVED outcome=FAILED reason=SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED calls=3 latency=LT_5_S target=null");
			assertThat(logs.messages().get(logs.messages().size() - 2)).contains("reason=OTHER", "calls=1000");
			logs.assertSafe();
		}
	}

	@Test
	void containsSinkFailureWithoutLoggingTheThrownMessageOrSkippingLaterRecords() {
		Logger logger = mock(Logger.class, invocation -> {
			if (invocation.getMethod().getName().equals("info")) {
				throw new IllegalStateException(String.join(" ", CapturedPipelineLogs.FORBIDDEN));
			}
			return null;
		});
		var sink = new LoggingProviderObservationSink(logger);
		assertThatCode(() -> {
			sink.record(observation(ProviderObservation.Stage.ACQUISITION, null, null, 1));
			sink.record(observation(ProviderObservation.Stage.CLEANUP,
					ProviderObservation.CleanupTarget.RUN, null, 1));
		}).doesNotThrowAnyException();
		assertThat(org.mockito.Mockito.mockingDetails(logger).getInvocations()).hasSize(3);
	}

	@Test
	void realAcquisitionAndCleanupKeepTheirOutcomesAndSixCallsWhenTheLoggerFails() {
		for (boolean failedDataset : java.util.List.of(false, true)) {
			for (boolean brokenLogger : java.util.List.of(false, true)) {
				Logger logger = mock(Logger.class, invocation -> {
					if (invocation.getMethod().getName().equals("info")) {
						throw new IllegalStateException("R7_FORBIDDEN_PROVIDER_MESSAGE");
					}
					return null;
				});
				var sink = brokenLogger ? new LoggingProviderObservationSink(logger) : new LoggingProviderObservationSink();
				java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
				try (var logs = new CapturedPipelineLogs(LoggingProviderObservationSink.class)) {
					var client = new com.pinpop.extraction.infrastructure.apify.ApifyClient(
							java.net.URI.create("http://127.0.0.1:8081/v2"), (request, cap) -> {
								int call = calls.incrementAndGet();
								String body = switch (call) {
									case 1 -> """
										{"data":{"id":"R7ForbidRun99","status":"SUCCEEDED","buildNumber":"3.1.24",
										"options":{"maxTotalChargeUsd":0.05},
										"stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
										"defaultDatasetId":"R7ForbidDataset99","defaultKeyValueStoreId":"R7ForbidStore99",
										"defaultRequestQueueId":"R7ForbidQueue99"}}
										""";
									case 2 -> "[{\"type\":\"Video\",\"shortCode\":\"" + CapturedPipelineLogs.SHORTCODE
											+ "\",\"caption\":\"R7_FORBIDDEN_CAPTION\",\"url\":\"" + CapturedPipelineLogs.URL
											+ "\",\"productType\":\"feed\",\"error\":"
											+ (failedDataset ? "\"R7_FORBIDDEN_PROVIDER_MESSAGE\"" : "null") + "}]";
									default -> "";
								};
								return new com.pinpop.extraction.infrastructure.apify.BoundedResponse(
										call <= 2 ? 200 : 204, body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
							}, tools.jackson.databind.json.JsonMapper.builder().build(),
							java.time.Clock.systemUTC(), System::nanoTime, sink);
					var target = ((com.pinpop.extraction.application.port.out.InstagramUrlValidation.Valid)
							com.pinpop.extraction.application.port.out.InstagramUrlValidation.validate(CapturedPipelineLogs.URL)).url();
					var result = client.acquire("R7_FORBIDDEN_PRINCIPAL", target,
							new com.pinpop.extraction.infrastructure.apify.ApifyConfiguration(
									"R7_FORBIDDEN_CREDENTIAL", "3.1.24", new java.math.BigDecimal("0.05")),
							com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);
					assertThat(result.acquisition().status().name()).isEqualTo(failedDataset ? "FAILED" : "SUCCEEDED");
					assertThat(result.acquisition().reasonCode()).isEqualTo(failedDataset ? "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED" : null);
					assertThat(result.acquisition().retryable()).isFalse();
					assertThat(result.cleanup().status().name()).isEqualTo("SUCCEEDED");
					assertThat(calls.get()).isEqualTo(6);
					if (brokenLogger) {
						assertThat(org.mockito.Mockito.mockingDetails(logger).getInvocations()).hasSize(9);
					}
					else {
						assertThat(logs.events()).hasSize(9);
						assertThat(logs.messages().stream().filter(m -> m.contains("stage=ACQUISITION"))).hasSize(2);
						assertThat(logs.messages().stream().filter(m -> m.contains("stage=CLEANUP") && m.contains("event=OBSERVED"))).hasSize(5);
                        assertThat(logs.messages().stream().filter(m -> m.contains("event=CREATE_DETAIL"))).hasSize(1);
                        assertThat(logs.messages().stream().filter(m -> m.contains("event=CLEANUP_DETAIL"))).hasSize(1);
						logs.assertSafe();
					}
				}
			}
		}
	}


	@Test
	void independentlyAttemptsBothLinesWhenOnlyOneLoggerCallFails() {
		for (String broken : java.util.List.of("event=OBSERVED", "event=PROVIDER_ERROR")) {
			Logger logger = mock(Logger.class, invocation -> {
				if (invocation.getMethod().getName().equals("info")
						&& invocation.getArgument(0, String.class).contains(broken)) {
					throw new IllegalStateException("R7_FORBIDDEN_PROVIDER_MESSAGE");
				}
				return null;
			});
			var sink = new LoggingProviderObservationSink(logger);
			sink.record(observation(ProviderObservation.Stage.ACQUISITION, null, null, 1));
			assertThat(org.mockito.Mockito.mockingDetails(logger).getInvocations()).hasSize(2);
		}
	}

	@Test
	void validatesEveryClosedPairAndRejectsDetailsOnOtherStages() {
		for (var code : ProviderObservation.ProviderErrorCode.values()) {
			for (var parse : ProviderObservation.ProviderErrorParse.values()) {
				boolean allowed = switch (parse) {
                    case CLASSIFIED -> code == ProviderObservation.ProviderErrorCode.RESTRICTED_PAGE || code == ProviderObservation.ProviderErrorCode.NOT_FOUND;
                    case UNRECOGNIZED -> code == ProviderObservation.ProviderErrorCode.UNKNOWN;
                    default -> code == ProviderObservation.ProviderErrorCode.NONE;
                };
				if (allowed) assertThatCode(() -> new ProviderObservation.ProviderErrorDiagnostic(code, parse)).doesNotThrowAnyException();
				else org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ProviderObservation.ProviderErrorDiagnostic(code, parse))
						.isInstanceOf(IllegalArgumentException.class);
			}
		}
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ProviderObservation.ProviderErrorDiagnostic(null, ProviderObservation.ProviderErrorParse.ABSENT))
				.isInstanceOf(IllegalArgumentException.class);
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ProviderObservation.ProviderErrorDiagnostic(ProviderObservation.ProviderErrorCode.NONE, null))
				.isInstanceOf(IllegalArgumentException.class);
		for (var stage : java.util.List.of(ProviderObservation.Stage.CONCURRENCY, ProviderObservation.Stage.CLEANUP)) {
			var original = observation(stage, stage == ProviderObservation.Stage.CLEANUP ? ProviderObservation.CleanupTarget.RUN : null, null, 1);
			assertThat(original.providerError()).isEqualTo(ProviderObservation.ProviderErrorDiagnostic.notEvaluated());
			org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ProviderObservation(original.requestId(), original.routeKind(), original.stage(),
					original.outcome(), original.reasonCode(), original.providerCallCount(), original.latencyBucket(), original.configuredProviderVersion(),
					original.returnedProviderVersion(), original.configuredReturnedCap(), original.pricingCategory(), original.restartZeroCheck(),
					original.costUsd(), original.cleanupTarget(), original.concurrencyRejected(),
					new ProviderObservation.ProviderErrorDiagnostic(ProviderObservation.ProviderErrorCode.RESTRICTED_PAGE, ProviderObservation.ProviderErrorParse.CLASSIFIED)))
					.isInstanceOf(IllegalArgumentException.class);
			try (var logs = new CapturedPipelineLogs(LoggingProviderObservationSink.class)) {
				new LoggingProviderObservationSink().record(original);
				assertThat(logs.events()).hasSize(1);
				assertThat(logs.messages()).noneMatch(m -> m.contains("event=PROVIDER_ERROR"));
				logs.assertSafe();
			}
		}
	}

	private static ProviderObservation observation(ProviderObservation.Stage stage,
			ProviderObservation.CleanupTarget target, String reason, int calls) {
		return new ProviderObservation("R7_FORBIDDEN_PRINCIPAL", InputRouteKind.POST, stage,
				ProviderObservation.Outcome.FAILED, reason, calls,
				ProviderObservation.LatencyBucket.LT_5_S, "3.1.24", "3.1.24",
				ProviderObservation.ComparisonResult.MATCH,
				ProviderObservation.PricingCategory.PAY_PER_EVENT,
				ProviderObservation.RestartZeroCheck.ZERO, null, target, false);
	}
}
