package com.pinpop.modelinference.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.modelinference.application.port.in.CancellationSignal;
import com.pinpop.modelinference.application.port.in.ModelInferenceFailureReason;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.modelinference.application.port.in.ModelInvocationLatencyBucket;
import com.pinpop.modelinference.application.port.in.ModelInvocationOutcome;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.StructuredPromptInput;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.port.out.ModelTokenUsage;
import com.pinpop.modelinference.application.port.out.ModelTransportFailureReason;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import com.pinpop.extraction.infrastructure.observability.CapturedPipelineLogs;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.api.Test;

class StructuredPromptServiceTest {

	/** NIST vectors: sha256("abc") and sha256("hello"). */
	private static final String ABC_SHA256 =
			"sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
	private static final String HELLO_SHA256 =
			"sha256:2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";

	private static final ModelProviderSnapshot SNAPSHOT = new ModelProviderSnapshot(
			"preflight-credential", URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(15));

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AdmissionOutcome.class, names = {"QUEUE_FULL", "DEADLINE_EXCEEDED"})
    void rejectedGeminiPermitReportsItsReasonWithoutEnteringTransport(AdmissionOutcome reason) {
        try (var logs = new PermitLogs()) {
            var concurrency=org.mockito.Mockito.mock(com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator.class);
            org.mockito.Mockito.when(concurrency.acquireStage(org.mockito.ArgumentMatchers.any(StageAdmissionCommand.class)))
                    .thenReturn(new StageAdmissionResult.Rejected(reason));
            RecordingModelTransport transport=new RecordingModelTransport(request->{throw new AssertionError("queue rejection cannot dispatch");});
            var result=new StructuredPromptService(Optional.of(transport),concurrency,()->0L)
                    .run(command(session(),()->false));
            assertThat(result).isInstanceOfSatisfying(RunStructuredPromptResult.Failed.class,failed->{
                assertThat(failed.reason()).isEqualTo(reason == AdmissionOutcome.QUEUE_FULL
                        ? ModelInferenceFailureReason.TRANSPORT_FAILED : ModelInferenceFailureReason.TIMED_OUT);
                assertThat(failed.observation().callCount()).isZero();
                assertThat(failed.providerReasonCode()).isNull();
                assertThat(failed.observation().promptTokenCount()).isNull();assertThat(failed.observation().candidatesTokenCount()).isNull();
                assertThat(failed.observation().totalTokenCount()).isNull();assertThat(failed.observation().thoughtsTokenCount()).isNull();
            });
            assertThat(transport.requests()).isEmpty();
            assertThat(logs.messages()).anySatisfy(message -> assertThat(message)
                    .contains("stage=PERMIT", "reason=" + reason, "http_status=0", "calls=0"));
            logs.assertSafe();
        }
    }


    private static final class PermitLogs implements AutoCloseable {
        private final java.util.logging.Logger logger = java.util.logging.Logger.getLogger(StructuredPromptService.class.getName());
        private final java.util.logging.Level previousLevel = logger.getLevel();
        private final boolean previousParents = logger.getUseParentHandlers();
        private final List<java.util.logging.LogRecord> events = new ArrayList<>();
        private final java.util.logging.Handler handler = new java.util.logging.Handler() {
            public void publish(java.util.logging.LogRecord record) { events.add(record); }
            public void flush() { }
            public void close() { }
        };
        PermitLogs() { logger.setUseParentHandlers(false); logger.setLevel(java.util.logging.Level.INFO); logger.addHandler(handler); }
        List<String> messages() { return events.stream().map(event -> java.text.MessageFormat.format(event.getMessage(), event.getParameters())).toList(); }
        void assertSafe() {
            assertThat(events).isNotEmpty();
            for (var event : events) {
                assertThat(event.getLevel()).isEqualTo(java.util.logging.Level.INFO);
                assertThat(event.getThrown()).isNull();
                assertThat(event.getMessage()).doesNotContain(CapturedPipelineLogs.FORBIDDEN);
                for (var argument : event.getParameters()) assertThat(argument).isInstanceOf(Enum.class);
            }
            assertThat(messages()).allSatisfy(message -> assertThat(message).doesNotContain(CapturedPipelineLogs.FORBIDDEN));
        }
        public void close() { logger.removeHandler(handler); logger.setLevel(previousLevel); logger.setUseParentHandlers(previousParents); }
    }

	@Test
	void deliveredResultCarriesTheModelJsonTokenUsageAndOneCall() {
		RecordingModelTransport transport = new RecordingModelTransport(request ->
				new ModelTransportResult.Succeeded(
						"{\"places\":[]}", new ModelTokenUsage(10L, 20L, 30L, 40L)));

		RunStructuredPromptResult result = run(transport, session(), () -> false);

		assertThat(result).isInstanceOfSatisfying(
				RunStructuredPromptResult.Succeeded.class,
				succeeded -> {
					assertThat(succeeded.json()).isEqualTo("{\"places\":[]}");
					assertThat(succeeded.observation().outcome())
						.isEqualTo(ModelInvocationOutcome.SUCCEEDED);
					assertThat(succeeded.observation().callCount()).isEqualTo(1);
					assertThat(succeeded.observation().providerReasonCode()).isNull();
					assertThat(succeeded.observation().promptTokenCount()).isEqualTo(10L);
					assertThat(succeeded.observation().totalTokenCount()).isEqualTo(30L);
					assertThat(succeeded.observation().promptHash()).isEqualTo(ABC_SHA256);
					assertThat(succeeded.observation().schemaHash()).isEqualTo(HELLO_SHA256);
					assertThat(succeeded.observation().latencyBucket())
						.isEqualTo(ModelInvocationLatencyBucket.LT_100_MS);
				});
		assertThat(transport.requests()).hasSize(1);
	}

    @Test void revokedDispatchPermissionDoesNotConsumeAProviderCall() {
        var original = command(session(), () -> false);
        var checks = new AtomicInteger();
        var guarded = new RunStructuredPromptCommand(original.requestId(), original.session(), original.profile(),
                original.input(), original.remainingBudget(), original.cancellation(), original.admissionLease(),
                original.outputObserver(), original.diagnosticId(), original.recoveryPolicy(), original.outputArrayLimit(),
                original.dispatchObserver(), () -> {
                    checks.incrementAndGet();
                    return false;
                });
        var transport = new RecordingModelTransport(request -> {
            throw new AssertionError("the outbound request must not be sent");
        });
        var result = new StructuredPromptService(Optional.of(transport),
                com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(), () -> 0L).run(guarded);
        assertThat(result).isInstanceOfSatisfying(RunStructuredPromptResult.Failed.class, failed -> {
            assertThat(failed.reason()).isEqualTo(ModelInferenceFailureReason.CANCELLED);
            assertThat(failed.observation().callCount()).isZero();
        });
        assertThat(checks).hasValue(1);
    }

    @Test void forwardsSeparateAcceptanceWhileObservationsIdentifyTheGenerationSchema() {
        var transport=new RecordingModelTransport(request->new ModelTransportResult.Succeeded("{}",new ModelTokenUsage(1L,1L,2L,0L)));
        var profile=new StructuredPromptProfile("gemini-place","v4","gemini-3.5-flash-lite","abc","hello",1024,"{\"type\":\"object\"}");
        var result=new StructuredPromptService(Optional.of(transport),com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),()->0L)
            .run(new RunStructuredPromptCommand("req-schema",session(),profile,new StructuredPromptInput("evidence"),Duration.ofSeconds(10),()->false,com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission()));
        assertThat(transport.requests()).singleElement().satisfies(request->{
            assertThat(request.responseSchemaJson()).isEqualTo("hello");
            assertThat(request.acceptanceSchemaJson()).isEqualTo("{\"type\":\"object\"}");
        });
        assertThat(result).isInstanceOfSatisfying(RunStructuredPromptResult.Succeeded.class,succeeded->assertThat(succeeded.observation().schemaHash()).isEqualTo(HELLO_SHA256));
    }

	@Test
	void stageAdmissionCannotRebasePastTheOriginalRequestDeadline() {
		AtomicLong now = new AtomicLong();
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { }, now::get);
		AdmissionLease admission = ((AdmissionResult.Granted) coordinator.acquireRequest(
				new RequestAdmissionCommand(
						ProviderRoute.PLACE_RESOLUTION, 100L, () -> false))).lease();
		var apify = ((StageAdmissionResult.Granted) coordinator.acquireStage(
				new StageAdmissionCommand(admission, ProviderStage.APIFY, 100L, () -> false)))
				.lease();
		apify.recordDispatch(1);
		apify.complete("SUCCEEDED", "PROVIDER_TERMINAL");
		coordinator.recordCleanupTerminal(admission, "SUCCEEDED", "PROVIDER_TERMINAL");
		apify.close();
		now.set(101L);
		RecordingModelTransport transport = new RecordingModelTransport(request -> {
			throw new AssertionError("expired request must not reach Gemini");
		});

		RunStructuredPromptResult result = new StructuredPromptService(
				Optional.of(transport), coordinator, now::get)
				.run(command(session(), () -> false, admission));

		assertThat(result).isInstanceOfSatisfying(
				RunStructuredPromptResult.Failed.class,
				failed -> assertThat(failed.reason())
						.isEqualTo(ModelInferenceFailureReason.TIMED_OUT));
		assertThat(transport.requests()).isEmpty();
		admission.close();
		coordinator.close();
	}

    @Test void slowRightsChecksConsumeTheOriginalWindowBeforeEitherPhysicalDispatch() {
        for (long requestSeconds : new long[]{10, 60}) for (int delayedOrdinal : new int[]{1, 2})
            for (long delayMillis : new long[]{500, 2000}) {
                AtomicLong now = new AtomicLong();
                var pendingRightsCheck = new java.util.concurrent.atomic.AtomicBoolean();
                var posts = new AtomicInteger();
                var entries = new AtomicInteger();
                var grantedBudgets = new ArrayList<Duration>();
                long originalDeadline = Duration.ofSeconds(Math.min(45, requestSeconds)).toNanos();
                try (var coordinator = new BoundedProviderConcurrencyCoordinator(
                        ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { }, now::get)) {
                    var admission = ((AdmissionResult.Granted) coordinator.acquireRequest(new RequestAdmissionCommand(
                            ProviderRoute.PLACE_RESOLUTION, Duration.ofSeconds(requestSeconds).toNanos(), () -> false,
                            RequestAdmissionCommand.CallBudgetPolicy.NAVER_SOURCE_RECOVERY_V1))).lease();
                    try (admission) {
                        try (var apify = ((StageAdmissionResult.Granted) coordinator.acquireStage(new StageAdmissionCommand(
                                admission, ProviderStage.APIFY, admission.deadlineNanos(), () -> false))).lease()) {
                            apify.recordDispatch(1);apify.complete("SUCCEEDED", "PROVIDER_TERMINAL");
                            coordinator.recordCleanupTerminal(admission, "SUCCEEDED", "PROVIDER_TERMINAL");
                        }
                        var transport = new RecordingModelTransport(request -> {
                            int ordinal = entries.incrementAndGet();
                            if (ordinal == delayedOrdinal) {
                                now.set(originalDeadline - Duration.ofSeconds(1).toNanos());
                                pendingRightsCheck.set(true);
                            }
                            grantedBudgets.add(request.beforeDispatch().get());
                            assertThat(now.get()).isLessThan(originalDeadline);
                            posts.incrementAndGet();
                            return ordinal == 1 && delayedOrdinal == 2
                                    ? new ModelTransportResult.Failed(ModelTransportFailureReason.TRANSPORT_FAILED,
                                        "GEMINI_UNAVAILABLE", true, ModelTokenUsage.absent(), ModelTransportResult.Completion.ENDED,
                                        ModelTransportResult.RecoveryTrigger.COMPLETE_HTTP_503)
                                    : new ModelTransportResult.Succeeded("{}", ModelTokenUsage.absent());
                        }, false);
                        var command = new RunStructuredPromptCommand("slow-rights", session(),
                                new StructuredPromptProfile("source", "gemini-place-collection-context-v3", "gemini-2.5-flash", "abc", "hello", 1024),
                                new StructuredPromptInput("synthetic"), Duration.ofSeconds(60), () -> {
                                    if (pendingRightsCheck.getAndSet(false)) now.addAndGet(Duration.ofMillis(delayMillis).toNanos());
                                    return false;
                                }, admission, com.pinpop.modelinference.application.port.in.ModelOutputObserver.NONE, null,
                                RunStructuredPromptCommand.RecoveryPolicy.NAVER_SOURCE_RECOVERY,
                                new RunStructuredPromptCommand.OutputArrayLimit("places", 10));
                        var result = new StructuredPromptService(Optional.of(transport), coordinator, now::get).run(command);
                        int expectedPosts = delayedOrdinal - (delayMillis >= 1000 ? 1 : 0);
                        assertThat(posts).hasValue(expectedPosts);
                        assertThat(result.observation().callCount()).isEqualTo(expectedPosts);
                        assertThat(result instanceof RunStructuredPromptResult.Succeeded).isEqualTo(delayMillis < 1000);
                        if (delayMillis < 1000) assertThat(grantedBudgets.getLast()).isEqualTo(Duration.ofMillis(500));
                        assertThat(result.observation().attempts()).allSatisfy(attempt -> assertThat(attempt.completion())
                                .isEqualTo(com.pinpop.modelinference.application.port.in.ModelInvocationObservation.Completion.ENDED));
                    }
                }
            }
    }

	@Test
	void aTransportMisconfigurationIsRecordedWithoutAnyProviderCall() {
		RunStructuredPromptResult result = run(
				new RecordingModelTransport(request -> new ModelTransportResult.Failed(
						ModelTransportFailureReason.MISCONFIGURED, null, false,
						ModelTokenUsage.absent()), false),
				session(),
				() -> false);

		assertThat(result).isInstanceOfSatisfying(
				RunStructuredPromptResult.Failed.class,
				failed -> {
					assertThat(failed.reason()).isEqualTo(ModelInferenceFailureReason.MISCONFIGURED);
					assertThat(failed.providerReasonCode()).isNull();
					assertThat(failed.observation().callCount()).isZero();
					assertThat(failed.observation().promptTokenCount()).isNull();
				});
	}

	@Test
	void anUnusableSessionIsRefusedBeforeCancellationIsEvenConsidered() {
		RecordingModelTransport transport = new RecordingModelTransport(request -> {
			throw new AssertionError("a foreign session must not reach the transport");
		});

		RunStructuredPromptResult result = run(transport, new ModelInferenceSession() {
		}, () -> true);

		assertThat(((RunStructuredPromptResult.Failed) result).reason())
			.isEqualTo(ModelInferenceFailureReason.MISCONFIGURED);
	}

	@Test
	void everyTransportFailureKeepsItsDiagnosticCodeAndRetryability() {
		for (ModelTransportFailureReason reason : new ModelTransportFailureReason[] {
				ModelTransportFailureReason.TIMED_OUT,
				ModelTransportFailureReason.RATE_LIMITED,
				ModelTransportFailureReason.SAFETY_BLOCKED,
				ModelTransportFailureReason.INVALID_OUTPUT,
				ModelTransportFailureReason.RESPONSE_TOO_LARGE,
				ModelTransportFailureReason.TRANSPORT_FAILED
		}) {
			RunStructuredPromptResult result = run(
					new RecordingModelTransport(request -> new ModelTransportResult.Failed(
							reason, "GEMINI_" + reason.name(), true, ModelTokenUsage.absent())),
					session(),
					() -> false);

			assertThat(result).isInstanceOfSatisfying(
					RunStructuredPromptResult.Failed.class,
					failed -> {
						assertThat(failed.reason().name()).isEqualTo(reason.name());
						assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_" + reason.name());
						assertThat(failed.retryable()).isTrue();
						assertThat(failed.observation().callCount()).isEqualTo(1);
						assertThat(failed.observation().outcome().name()).isEqualTo(reason.name());
					});
		}
	}

	@Test
	void aFailureAfterDispatchKeepsTheTokenUsageTheProviderReported() {
		RunStructuredPromptResult result = run(
				new RecordingModelTransport(request -> new ModelTransportResult.Failed(
						ModelTransportFailureReason.INVALID_OUTPUT, "GEMINI_INVALID_JSON", false,
						new ModelTokenUsage(11L, 22L, 33L, null))),
				session(),
				() -> false);

		assertThat(((RunStructuredPromptResult.Failed) result).observation()).satisfies(
				observation -> {
					assertThat(observation.callCount()).isEqualTo(1);
					assertThat(observation.promptTokenCount()).isEqualTo(11L);
					assertThat(observation.candidatesTokenCount()).isEqualTo(22L);
					assertThat(observation.totalTokenCount()).isEqualTo(33L);
					assertThat(observation.thoughtsTokenCount()).isNull();
				});
	}

	@Test
	void aTransportCancellationIsRecordedAsAFailureWithoutAnyProviderCall() {
		RunStructuredPromptResult result = run(
				new RecordingModelTransport(request -> new ModelTransportResult.Failed(
						ModelTransportFailureReason.CANCELLED, null, false, ModelTokenUsage.absent()), false),
				session(),
				() -> false);

		assertThat(result).isInstanceOfSatisfying(
				RunStructuredPromptResult.Failed.class,
				failed -> {
					assertThat(failed.reason()).isEqualTo(ModelInferenceFailureReason.CANCELLED);
					assertThat(failed.providerReasonCode()).isNull();
					assertThat(failed.observation().callCount()).isZero();
					assertThat(failed.observation().promptTokenCount()).isNull();
				});
	}

	@Test
	void cancellationBeforeDispatchNeverReachesTheTransport() {
		RecordingModelTransport transport = new RecordingModelTransport(request -> {
			throw new AssertionError("a cancelled run must not reach the transport");
		});

		RunStructuredPromptResult result = run(transport, session(), () -> true);

		assertThat(result).isInstanceOfSatisfying(
				RunStructuredPromptResult.Failed.class,
				failed -> {
					assertThat(failed.reason()).isEqualTo(ModelInferenceFailureReason.CANCELLED);
					assertThat(failed.observation().callCount()).isZero();
				});
		assertThat(transport.requests()).isEmpty();
	}

	@Test
	void shutdownAfterGeminiDispatchStillFinalizesTheExistingCallExactlyOnce()
			throws Exception {
		List<ProviderConcurrencyObservation> observations =
				Collections.synchronizedList(new ArrayList<>());
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add);
		CountDownLatch transportStarted = new CountDownLatch(1);
		AtomicInteger transportCalls = new AtomicInteger();
		try (ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<RunStructuredPromptResult> future = caller.submit(() -> {
				AdmissionLease admission = ((AdmissionResult.Granted) coordinator.acquireRequest(
						new RequestAdmissionCommand(
								ProviderRoute.PLACE_RESOLUTION,
								System.nanoTime() + Duration.ofSeconds(5).toNanos(),
								() -> false))).lease();
				try (var apify = ((StageAdmissionResult.Granted) coordinator.acquireStage(
						new StageAdmissionCommand(
								admission, ProviderStage.APIFY,
								System.nanoTime() + Duration.ofSeconds(5).toNanos(),
								() -> false))).lease()) {
					apify.recordDispatch(1);
					coordinator.recordCleanupTerminal(
							admission, "SUCCEEDED", "PROVIDER_TERMINAL");
				}
				var transport = new RecordingModelTransport(request -> {
					transportCalls.incrementAndGet();
					transportStarted.countDown();
					try {
						new CountDownLatch(1).await();
						throw new AssertionError("shutdown did not interrupt Gemini");
					}
					catch (InterruptedException expected) {
						return new ModelTransportResult.Failed(
								ModelTransportFailureReason.TIMED_OUT,
								"GEMINI_TIMED_OUT", true, ModelTokenUsage.absent());
					}
				});
				try {
					return new StructuredPromptService(
							Optional.of(transport), coordinator, System::nanoTime)
							.run(command(session(), () -> false, admission));
				}
				finally {
					admission.close();
				}
			});
			assertThat(transportStarted.await(1, TimeUnit.SECONDS)).isTrue();
			coordinator.close();
			assertThat(future.get(1, TimeUnit.SECONDS)).isInstanceOfSatisfying(
					RunStructuredPromptResult.Failed.class, failed -> {
						assertThat(failed.reason())
								.isEqualTo(ModelInferenceFailureReason.TIMED_OUT);
						assertThat(failed.observation().callCount()).isEqualTo(1);
					});
		}
		assertThat(transportCalls).hasValue(1);
		assertThat(observations).anySatisfy(observation -> {
			assertThat(observation.metricName())
					.isEqualTo("pinpop.provider.concurrency.request.calls");
			assertThat(observation.stage()).isEqualTo("GEMINI");
			assertThat(observation.value()).isEqualTo(1);
		});
		assertThat(observations).anySatisfy(observation -> {
			assertThat(observation.metricName())
					.isEqualTo("pinpop.provider.concurrency.stage.terminal");
			assertThat(observation.stage()).isEqualTo("GEMINI");
			assertThat(observation.outcome()).isEqualTo("SHUTDOWN");
			assertThat(observation.reason()).isEqualTo("EXECUTOR_SHUTDOWN");
		});
	}

	@Test
	void aSessionThisServiceNeverIssuedFailsClosedWithoutAnyProviderCall() {
		RecordingModelTransport transport = new RecordingModelTransport(request -> {
			throw new AssertionError("a foreign session must not reach the transport");
		});

		RunStructuredPromptResult result = run(transport, new ModelInferenceSession() {
		}, () -> false);

		assertThat(result).isInstanceOfSatisfying(
				RunStructuredPromptResult.Failed.class,
				failed -> {
					assertThat(failed.reason()).isEqualTo(ModelInferenceFailureReason.MISCONFIGURED);
					assertThat(failed.observation().callCount()).isZero();
				});
		assertThat(transport.requests()).isEmpty();
	}

	@Test
	void anUncomposedTransportFailsClosedWithoutAnyProviderCall() {
		RunStructuredPromptResult result = new StructuredPromptService(
				Optional.empty(),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				() -> 0L)
				.run(command(session(), () -> false));

		assertThat(result).isInstanceOfSatisfying(
				RunStructuredPromptResult.Failed.class,
				failed -> {
					assertThat(failed.reason()).isEqualTo(ModelInferenceFailureReason.MISCONFIGURED);
					assertThat(failed.providerReasonCode()).isNull();
					assertThat(failed.observation().callCount()).isZero();
				});
	}

	@Test
	void theRunUsesTheSnapshotItsOwnPreflightApprovedEvenAfterConfigurationChanges() {
		AtomicReference<ModelProviderResolution> configuration =
				new AtomicReference<>(new ModelProviderResolution.Resolved(SNAPSHOT));
		ModelInferenceReadiness readiness =
				new ModelInferenceReadinessService(configuration::get).check();
		configuration.set(new ModelProviderResolution.Resolved(new ModelProviderSnapshot(
				"rotated-credential", URI.create("http://127.0.0.1:9099"), Duration.ofSeconds(2))));
		RecordingModelTransport transport = new RecordingModelTransport(request ->
				new ModelTransportResult.Succeeded("{}", ModelTokenUsage.absent()));

		run(transport, ((ModelInferenceReadiness.Ready) readiness).session(), () -> false);

		assertThat(transport.requests()).hasSize(1);
		assertThat(transport.requests().getFirst().snapshot()).isSameAs(SNAPSHOT);
	}

	@Test
	void theOutboundRequestMirrorsTheApprovedProfileAndInput() {
		RecordingModelTransport transport = new RecordingModelTransport(request ->
				new ModelTransportResult.Succeeded("{}", ModelTokenUsage.absent()));

		run(transport, session(), () -> false);

		assertThat(transport.requests().getFirst()).satisfies(request -> {
			assertThat(request.modelId()).isEqualTo("gemini-2.5-flash");
			assertThat(request.systemInstruction()).isEqualTo("abc");
			assertThat(request.responseSchemaJson()).isEqualTo("hello");
			assertThat(request.inputText()).isEqualTo("secret caption");
			assertThat(request.maxOutputBytes()).isEqualTo(1024);
			assertThat(request.remainingBudget()).isEqualTo(Duration.ofSeconds(10));
		});
	}

	@Test
	void observationNeverContainsPromptOrInputText() {
		RunStructuredPromptResult result = new StructuredPromptService(
				Optional.of(new RecordingModelTransport(request -> new ModelTransportResult.Failed(
						ModelTransportFailureReason.TIMED_OUT, "GEMINI_TIMED_OUT", true,
						ModelTokenUsage.absent()))),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				() -> 0L)
				.run(new RunStructuredPromptCommand(
						"req-1",
						session(),
						new StructuredPromptProfile(
								"gemini-place", "gemini-place-v1", "gemini-2.5-flash",
								"SYSTEM-INSTRUCTION-MARKER", "RESPONSE-SCHEMA-MARKER", 1024),
						new StructuredPromptInput("PRIVATE-CAPTION-MARKER"),
						Duration.ofSeconds(10),
						() -> false,
						com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission()));

		assertThat(result.toString())
			.doesNotContain("SYSTEM-INSTRUCTION-MARKER")
			.doesNotContain("RESPONSE-SCHEMA-MARKER")
			.doesNotContain("PRIVATE-CAPTION-MARKER")
			.doesNotContain("preflight-credential");
	}

	@Test
	void bucketsElapsedTimeExactlyLikeTheExistingProviderObservation() {
		assertThat(bucketOf(Duration.ofMillis(50))).isEqualTo(ModelInvocationLatencyBucket.LT_100_MS);
		assertThat(bucketOf(Duration.ofMillis(100))).isEqualTo(ModelInvocationLatencyBucket.LT_1_S);
		assertThat(bucketOf(Duration.ofMillis(999))).isEqualTo(ModelInvocationLatencyBucket.LT_1_S);
		assertThat(bucketOf(Duration.ofSeconds(1))).isEqualTo(ModelInvocationLatencyBucket.LT_5_S);
		assertThat(bucketOf(Duration.ofSeconds(5))).isEqualTo(ModelInvocationLatencyBucket.LT_15_S);
		assertThat(bucketOf(Duration.ofSeconds(15))).isEqualTo(ModelInvocationLatencyBucket.GTE_15_S);
		assertThat(bucketOf(Duration.ofMillis(-5))).isEqualTo(ModelInvocationLatencyBucket.LT_100_MS);
	}

	@Test
	void rejectsMissingCommandAndCollaborators() {
		assertThatThrownBy(() -> new StructuredPromptService(
				Optional.empty(),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				() -> 0L).run(null))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("command");
		assertThatThrownBy(() -> new StructuredPromptService(
				null,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				() -> 0L))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("transport");
	}

	private static ModelInvocationLatencyBucket bucketOf(Duration elapsed) {
		AtomicLong calls = new AtomicLong();
		StructuredPromptService service = new StructuredPromptService(
				Optional.of(new RecordingModelTransport(request ->
						new ModelTransportResult.Succeeded("{}", ModelTokenUsage.absent()))),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				() -> calls.getAndIncrement() == 0L ? 0L : elapsed.toNanos());
		return service.run(command(session(), () -> false)).observation().latencyBucket();
	}

	private static RunStructuredPromptResult run(
			RecordingModelTransport transport,
			ModelInferenceSession session,
			CancellationSignal cancellation) {
		return new StructuredPromptService(
				Optional.of(transport),
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
				() -> 0L)
				.run(command(session, cancellation));
	}

	private static ModelInferenceSession session() {
		return ((ModelInferenceReadiness.Ready) new ModelInferenceReadinessService(
				() -> new ModelProviderResolution.Resolved(SNAPSHOT)).check()).session();
	}

	private static RunStructuredPromptCommand command(
			ModelInferenceSession session, CancellationSignal cancellation) {
		return command(
				session, cancellation,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.admission());
	}

	private static RunStructuredPromptCommand command(
			ModelInferenceSession session,
			CancellationSignal cancellation,
			AdmissionLease admission) {
		return new RunStructuredPromptCommand(
				"req-1",
				session,
				new StructuredPromptProfile(
						"gemini-place", "gemini-place-v1", "gemini-2.5-flash", "abc", "hello", 1024),
				new StructuredPromptInput("secret caption"),
				Duration.ofSeconds(10),
				cancellation,
				admission);
	}
}
