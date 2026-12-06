package com.pinpop.extractionjob.bootstrap;

import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase;
import com.pinpop.extractionjob.application.service.TikTokJobAcquisition;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledExecutorService;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcYoutubeWorkerSlot;
import com.pinpop.extractionjob.application.port.in.MaintainExtractionJobsUseCase;
import com.pinpop.extractionjob.application.port.in.RekeyExtractionEnvelopesUseCase;
import com.pinpop.extractionjob.application.port.in.RelayExtractionJobsUseCase;
import com.pinpop.extractionjob.application.port.in.SendExtractionPushUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.ExtractionEnvelopeRekeyStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobMessagePublisher;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOutboxStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.ExtractionPushDeliveryStore;
import com.pinpop.extractionjob.application.port.out.ExtractionPushGateway;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.application.service.ExtractionEnvelopeRekeyService;
import com.pinpop.extractionjob.application.service.ExtractionJobMaintenanceService;
import com.pinpop.extractionjob.application.service.ExtractionJobOutboxRelayService;
import com.pinpop.extractionjob.application.service.ExtractionPushDeliveryService;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.ExtractionKeyringParser;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionPushDeliveryStore;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionEnvelopeRekeyWorker;
import com.pinpop.extractionjob.infrastructure.push.ExtractionPushReadiness;
import com.pinpop.extractionjob.bootstrap.operations.ExtractionJobOperationsBootstrapConfiguration;
import com.pinpop.extractionjob.infrastructure.observability.ObservedExtractionJobRuntime;
import com.pinpop.extractionjob.infrastructure.observability.ExtractionJobRuntimeObservation.Outcome;
import com.pinpop.extractionjob.worker.ExtractionJobMaintenanceWorker;
import com.pinpop.extractionjob.worker.retention.RetentionNotificationTurn;
import com.pinpop.extractionjob.worker.consumer.RabbitExtractionJobListener;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobRabbitPublisher;
import com.pinpop.extractionjob.worker.push.ApnsHttp2Transport;
import com.pinpop.extractionjob.worker.push.ApnsTransport;
import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.service.session.NativeDeliverySessionService;
import com.pinpop.auth.application.service.session.SessionPolicy;
import com.pinpop.placeresolution.application.port.in.PrepareAsyncPlaceCandidatesUseCase;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.runtime.bootstrap.WorkerRuntime;

import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.annotation.EnableRabbit;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Worker-only durable queue, provider invocation, watchdog and retention composition. */
@WorkerRuntime
@ConditionalOnProperty(name = "pinpop.extraction-jobs.enabled", havingValue = "true")
@Import({ExtractionJobWorkerBootstrapConfiguration.ConsumerConfiguration.class,
		ExtractionJobOperationsBootstrapConfiguration.class,
		ExtractionJobRabbitConnectionConfiguration.class})
public class ExtractionJobWorkerBootstrapConfiguration {
    @Bean com.pinpop.extractionjob.application.port.out.NaverResultAuthority naverResultAuthority(ObjectProvider<com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase> access){return NaverExtractionAuthorityFactory.create(access);}


	@WorkerRuntime
	@EnableRabbit
	@ConditionalOnExpression("${pinpop.extraction-jobs.worker-enabled:false} and ${pinpop.paid-extraction.enabled:false}")
	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	static class ConsumerConfiguration {
        @Bean(name = "com.pinpop.extractionjob.worker.consumer.RabbitExtractionJobListener")
        RabbitExtractionJobListener extractionJobListener(ExtractionJobMessageCodec codec, RunExtractionJobUseCase jobs,
                org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext> traceContexts) {
            return new RabbitExtractionJobListener(codec, jobs, traceContexts.getIfAvailable(com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext::none));
        }
    }

    @Bean
    com.pinpop.extractionjob.application.port.out.ExtractionJobObservation extractionJobObservation(
            ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registries,
            ObjectProvider<com.pinpop.opsobservability.application.port.in.RuntimeTelemetry> traces) {
        var registry = registries.getIfAvailable();
        return new TracingExtractionJobObservation(registry == null ? com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.noOp()
                : new com.pinpop.extractionjob.infrastructure.observability.MicrometerExtractionJobObservation(registry, "worker"), traces.getIfAvailable(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry::none));
    }

    @Bean
    static org.springframework.beans.factory.config.BeanFactoryPostProcessor extractionConsumerPreflight(Environment environment) {
        return beans -> ExtractionWorkerParallelism.consumers(environment);
    }

    @Bean
    DrainingWorkerRunAdmission extractionWorkerRunAdmission(Environment environment) {
        return new DrainingWorkerRunAdmission(ExtractionWorkerParallelism.consumers(environment));
    }

	@Bean
	@ConditionalOnMissingBean(Clock.class)
	Clock extractionJobWorkerClock() { return Clock.systemUTC(); }

	@Bean
	ExtractionJobSettings extractionJobWorkerSettings(Environment environment) {
		return new ExtractionJobSettings(
				flag(environment, "pinpop.extraction-jobs.enabled"),
				flag(environment, "pinpop.extraction-jobs.accepting-enabled")
						&& flag(environment, "pinpop.paid-extraction.enabled"),
				flag(environment, "pinpop.extraction-jobs.worker-enabled")
						&& flag(environment, "pinpop.paid-extraction.enabled"),
				flag(environment, "pinpop.extraction-jobs.delivery-enabled"),
				flag(environment, "pinpop.extraction-jobs.push-enabled"),
				flag(environment, "pinpop.extraction-jobs.retention-authorized"),
				environment.getProperty("pinpop.extraction-jobs.retention-profile", ""));
	}

	@Bean
	ExtractionDataCipher extractionJobWorkerCipher(Environment environment) {
		var parsed = ExtractionKeyringParser.parse(
				environment.getProperty("EXTRACTION_JOBS_DATA_KEYRING", ""));
		return new AesGcmExtractionDataCipher(
				parsed.keys(), parsed.activeKeyId(), new SecureRandom());
	}

	@Bean
	ExtractionDigestKeys extractionJobWorkerDigestKeys(Environment environment) {
		var parsed = ExtractionKeyringParser.parse(
				environment.getProperty("EXTRACTION_JOBS_DIGEST_KEYRING", ""));
		return new InMemoryExtractionDigestKeys(parsed.keys(), parsed.activeKeyId());
	}

	@Bean
	ExtractionJobKeyReferenceHealthIndicator extractionJobWorkerKeyReferenceHealthIndicator(
			JdbcClient jdbc, ExtractionDataCipher cipher, ExtractionDigestKeys keys) {
		return new ExtractionJobKeyReferenceHealthIndicator(jdbc, cipher, keys);
	}

	@Bean
	JdbcExtractionJobWorkerStore extractionJobWorkerStore(
			JdbcClient jdbc,
			JdbcTransactionManager transactionManager,
			ExtractionDataCipher cipher,
			ExtractionDigestKeys keys,
			ObjectMapper mapper,
			ExtractionJobSettings settings,
			ObjectProvider<PaidProviderBudgetReservation> providerBudgets,
			com.pinpop.extractionjob.application.port.out.ExtractionJobObservation observation,ObjectProvider<com.pinpop.extractionjob.application.port.out.NaverResultAuthority> naverAuthority,
            ObjectProvider<com.pinpop.extractionjob.application.port.out.ExtractionAutoSavePort> autoSave,
            ObjectProvider<TikTokCaptionAcquisitionUseCase> tiktok,
            ObjectProvider<YoutubeWorkerSession> youtube, Environment environment) {
		PaidProviderBudgetReservation providerBudget = providerBudgets.getIfAvailable();
		if (settings.worker() && providerBudget == null) {
			throw new IllegalStateException("enabled extraction worker requires paid provider budget");
		}
		var transactions = new TransactionTemplate(transactionManager);
		transactions.setTimeout(3);
		return (providerBudget == null
				? new JdbcExtractionJobWorkerStore(jdbc, transactions, cipher, keys, mapper,
						settings.retentionAuthorized())
				: new JdbcExtractionJobWorkerStore(jdbc, transactions, cipher, keys, mapper,
						settings.retentionAuthorized(), () -> providerBudget
								.reserve(PaidExtractionOperation.ASYNC_WORKER).accepted())).withObservation(observation)
                .withNaverAuthority(naverAuthority.getIfAvailable(com.pinpop.extractionjob.application.port.out.NaverResultAuthority::unavailable))
                .withNaverBudget(()->providerBudget!=null&&providerBudget.reserve(PaidExtractionOperation.NAVER_SOURCE).accepted())
                .withYoutubeBudget(() -> providerBudget != null && providerBudget.reserve(PaidExtractionOperation.YOUTUBE_SOURCE).accepted())
                .withTikTokSupport(tikTokAuthorized(environment) && tiktok.getIfAvailable() != null)
                .withYoutubeSupport(youtubeWorkerEnabled(environment) && youtube.getIfAvailable() != null)
                .withAutoSave(autoSave.getIfAvailable(com.pinpop.extractionjob.application.port.out.ExtractionAutoSavePort::unavailable));
	}

	@Bean
	@ConditionalOnExpression("${pinpop.extraction-jobs.worker-enabled:false} and ${pinpop.paid-extraction.enabled:false}")
	RunExtractionJobUseCase runExtractionJobUseCase(
			ExtractionJobWorkerStore jobs,
			PrepareAsyncPlaceCandidatesUseCase preparation,
            com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase quality,
			Clock clock, ObservedExtractionJobRuntime observed,
            com.pinpop.apifycapacity.application.port.in.SharedRunCapacity capacity,
			com.pinpop.extractionjob.application.port.out.ExtractionJobObservation observation,
            DrainingWorkerRunAdmission admission,ObjectProvider<com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase> naver,
            ObjectProvider<com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase> naverProjection,
            ObjectProvider<TikTokCaptionAcquisitionUseCase> tiktok,
            ObjectProvider<YoutubeWorkerSession> youtube, javax.sql.DataSource dataSource, Environment environment) {
		var runner = new ExtractionJobWorkerService(jobs, preparation, clock, capacity).withQuality(quality).withObservation(observation).withRunAdmission(admission).withNaver(naver.getIfAvailable(),naverProjection.getIfAvailable())
                .withDirectAcquisition(environment.matchesProfiles("worker")&&flag(environment,"pinpop.extraction.direct-acquisition-enabled")&&flag(environment,"pinpop.extraction.providers-enabled"))
                .withInstagramOcr(flag(environment,"pinpop.extraction-job.instagram-share-ocr.enabled"))
                .withTikTokCarouselOcr(tikTokCarouselOcrAuthorized(environment))
                .withTikTok(tikTokAuthorized(environment) ? tiktok.stream().findFirst()
                        .map(acquisition -> new TikTokJobAcquisition(acquisition, capacity, clock,
                                flag(environment, "pinpop.extraction.tiktok.preview-authorized"),
                                tikTokFallback(environment))).orElse(null) : null);
        if (youtubeWorkerEnabled(environment)) {
            var session = youtube.getIfAvailable();
            if (session != null) runner.withYoutube(session, new JdbcYoutubeWorkerSlot(dataSource));
        }
		return id -> observed.run(() -> runner.run(id), result -> switch (result) {
			case ACK -> Outcome.ACK;
			case NACK_REQUEUE -> Outcome.NACK_REQUEUE;
			case REJECT_NO_REQUEUE -> Outcome.REJECT_NO_REQUEUE;
		});
	}

	@Bean
	@ConditionalOnExpression("${pinpop.extraction-jobs.delivery-enabled:false} or (${pinpop.extraction-jobs.worker-enabled:false} and ${pinpop.paid-extraction.enabled:false})")
	ExtractionJobMessageCodec extractionJobMessageCodec() {
		return new ExtractionJobMessageCodec();
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.delivery-enabled", havingValue = "true")
	ExtractionJobRabbitPublisher extractionJobRabbitPublisher(
			@Qualifier("extractionJobPublisherConnectionFactory")
			ConnectionFactory connections, ExtractionJobMessageCodec codec) {
		return new ExtractionJobRabbitPublisher(connections, codec);
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.delivery-enabled", havingValue = "true")
	ExtractionJobMessagePublisher extractionJobMessagePublisher(
			ExtractionJobRabbitPublisher publisher,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext> traceContexts) {
        var traces = traceContexts.getIfAvailable(com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext::none);
		return new ExtractionJobMessagePublisher() {
            public boolean publish(java.util.UUID jobId, java.util.function.BooleanSupplier eligible) { return publish(jobId, eligible, null); }
            public boolean publish(java.util.UUID jobId, java.util.function.BooleanSupplier eligible, String origin) {
                try (var scope = com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext.producer(traces, origin)) {
                    return publisher.publish(jobId, eligible, scope.traceparent());
                }
            }
        };
	}

	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.delivery-enabled", havingValue = "true")
	RelayExtractionJobsUseCase relayExtractionJobsUseCase(
			ExtractionJobOutboxStore outbox, ExtractionJobMessagePublisher publisher,
			Clock clock) {
		return new ExtractionJobOutboxRelayService(outbox, publisher, clock);
	}

	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.push-enabled", havingValue = "true")
	ExtractionPushDeliveryStore extractionPushDeliveryStore(JdbcClient jdbc,
			JdbcTransactionManager transactionManager, ExtractionDataCipher cipher,com.pinpop.extractionjob.application.port.out.NaverResultAuthority authority) {
		return new JdbcExtractionPushDeliveryStore(
				jdbc, new TransactionTemplate(transactionManager), cipher).withNaverAuthority(authority);
	}

	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.push-enabled", havingValue = "true")
	ApnsTransport extractionApnsTransport(Environment environment, Clock clock) {
		return new ApnsHttp2Transport(
				environment.getProperty("APNS_TEAM_ID", ""),
				environment.getProperty("APNS_KEY_ID", ""),
				environment.getProperty("APNS_SIGNING_KEY", ""), clock);
	}

	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.push-enabled", havingValue = "true")
	ExtractionPushGateway extractionPushGateway(ApnsTransport transport, ObservedExtractionJobRuntime observed) {
		return observed.push(request -> {
			ApnsTransport.Response response = transport.send(new ApnsTransport.Request(
					request.deviceToken(), request.environment(), request.bundleId(),
					request.deliveryId(), request.collapseId(), request.eventType(),
					request.resumeId(), request.expiresAt(),request.existingOnly()));
			return new ExtractionPushGateway.Response(
					response.status(), response.reason(), response.retryAfter());
		});
	}

	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.push-enabled", havingValue = "true")
	ExtractionPushReadiness extractionPushHealthIndicator() {
		return new ExtractionPushReadiness();
	}

	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.push-enabled", havingValue = "true")
	CheckNativeDeliverySessionUseCase extractionPushDeliverySessionUseCase(
			AuthSessionPersistencePort sessions, Environment environment) {
		return new NativeDeliverySessionService(sessions, new SessionPolicy(
				environment.getProperty("PINPOP_AUTH_TERMS_VERSION", ""),
				environment.getProperty("PINPOP_AUTH_PRIVACY_VERSION", "")));
	}

	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.push-enabled", havingValue = "true")
	SendExtractionPushUseCase sendExtractionPushUseCase(
			ExtractionPushDeliveryStore deliveries,
			CheckNativeDeliverySessionUseCase sessions, ExtractionPushGateway gateway, Clock clock,
			ExtractionPushReadiness readiness) {
		return new ExtractionPushDeliveryService(
				deliveries, sessions, gateway, clock, readiness);
	}

	@Bean
	ExtractionEnvelopeRekeyStore extractionEnvelopeRekeyStore(JdbcClient jdbc,
			JdbcTransactionManager transactionManager, ExtractionDataCipher cipher,
			ExtractionJobSettings settings) {
		return new JdbcExtractionEnvelopeRekeyWorker(jdbc,
				new TransactionTemplate(transactionManager), cipher,
				settings.retentionAuthorized());
	}

	@Bean
	RekeyExtractionEnvelopesUseCase rekeyExtractionEnvelopesUseCase(
			ExtractionEnvelopeRekeyStore store) {
		return new ExtractionEnvelopeRekeyService(store);
	}

	@Bean
	MaintainExtractionJobsUseCase maintainExtractionJobsUseCase(
			ExtractionJobWorkerStore jobs, ObservedExtractionJobRuntime observed) {
		var maintenance = new ExtractionJobMaintenanceService(jobs);
		return () -> observed.maintain(maintenance::runOnce);
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.delivery-enabled", havingValue = "true")
	RabbitAdmin extractionJobRabbitAdmin(
			@Qualifier("extractionJobControlConnectionFactory") ConnectionFactory connections) {
		RabbitAdmin admin = new RabbitAdmin(connections);
		admin.setExplicitDeclarationsOnly(true);
		return admin;
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean
	@ConditionalOnProperty(name = "pinpop.extraction-jobs.delivery-enabled", havingValue = "true")
	Declarables extractionJobDeclarables() {
		DirectExchange exchange = new DirectExchange(
				ExtractionJobRabbitPublisher.EXCHANGE, true, false);
		Map<String, Object> readyArguments = new LinkedHashMap<>();
		readyArguments.put("x-queue-type", "quorum");
		readyArguments.put("x-overflow", "reject-publish");
		readyArguments.put("x-dead-letter-exchange", ExtractionJobRabbitPublisher.EXCHANGE);
		readyArguments.put("x-dead-letter-routing-key", "dead");
		// Broker recovery is not a provider attempt: a live DB lease can outlast
		// many redeliveries. Poison is explicitly rejected; DB fencing/attempts and
		// the processing deadline bound actual execution.
		readyArguments.put("x-delivery-limit", -1L);
		Queue ready = new Queue(RabbitExtractionJobListener.QUEUE,
				true, false, false, readyArguments);
		Queue dead = new Queue("pinpop.extraction.jobs.v1.dlq", true, false, false,
				Map.of("x-queue-type", "quorum", "x-overflow", "reject-publish"));
		List<Declarable> values = new ArrayList<>(List.of(
				exchange,
				ready,
				dead,
				new Binding(ready.getName(), Binding.DestinationType.QUEUE,
						ExtractionJobRabbitPublisher.EXCHANGE,
						ExtractionJobRabbitPublisher.ROUTING_KEY, Map.of()),
				new Binding(dead.getName(), Binding.DestinationType.QUEUE,
						ExtractionJobRabbitPublisher.EXCHANGE, "dead", Map.of())));
		values.forEach(value -> value.setAdminsThatShouldDeclare("extractionJobRabbitAdmin"));
		return new Declarables(values);
	}

    @ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean(RabbitExtractionJobListener.FACTORY)
    @ConditionalOnExpression("${pinpop.extraction-jobs.worker-enabled:false} and ${pinpop.paid-extraction.enabled:false}")
    SimpleRabbitListenerContainerFactory parallelExtractionJobListenerContainerFactory(
            @Qualifier("extractionJobConsumerConnectionFactory") ConnectionFactory connections,
            Environment environment, DrainingWorkerRunAdmission admission) {
        int consumers = ExtractionWorkerParallelism.consumers(environment);
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory() {
            @Override protected org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer createContainerInstance() {
                return new DrainingExtractionListenerContainer(admission);
            }
        };
        factory.setConnectionFactory(connections);
        factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        factory.setPrefetchCount(1);
        factory.setConcurrentConsumers(consumers);
        factory.setMaxConcurrentConsumers(consumers);
        factory.setPhase(Integer.MAX_VALUE);
        factory.setDefaultRequeueRejected(false);
        return factory;
    }

    /** Historical W1 composition: explicit single-consumer compatibility helper. */
	SimpleRabbitListenerContainerFactory extractionJobListenerContainerFactory(
			@Qualifier("extractionJobConsumerConnectionFactory") ConnectionFactory connections) {
		SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
		factory.setConnectionFactory(connections);
		factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
		factory.setPrefetchCount(1);
		factory.setConcurrentConsumers(1);
		factory.setMaxConcurrentConsumers(1);
		factory.setDefaultRequeueRejected(false);
		return factory;
	}

	@Bean(destroyMethod = "shutdown", defaultCandidate = false)
	ScheduledExecutorService extractionJobMaintenanceScheduler() {
		var scheduler = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform()
				.name("pinpop-extraction-job-maintenance-").daemon(false).factory());
		scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
		scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
		scheduler.setRemoveOnCancelPolicy(true);
		return scheduler;
	}

	@Bean(initMethod = "start", destroyMethod = "close")
	ExtractionJobMaintenanceWorker extractionJobMaintenanceWorker(
			@Qualifier("extractionJobMaintenanceScheduler")
			ScheduledExecutorService extractionJobMaintenanceScheduler,
			ObjectProvider<RelayExtractionJobsUseCase> relay,
			MaintainExtractionJobsUseCase maintenance,
			ObjectProvider<SendExtractionPushUseCase> push,
			RekeyExtractionEnvelopesUseCase rekey, ObjectProvider<RetentionNotificationTurn> retention) {
		return new ExtractionJobMaintenanceWorker(
				extractionJobMaintenanceScheduler, relay.getIfAvailable(), maintenance,
				push.getIfAvailable(), rekey, retention.getIfAvailable());
	}

    private static boolean tikTokAuthorized(Environment environment) {
        return environment.matchesProfiles("worker")
                && flag(environment, "pinpop.extraction.tiktok.acquisition-enabled")
                && flag(environment, "pinpop.extraction.tiktok.collection-authorized")
                && flag(environment, "pinpop.extraction.tiktok.model-input-authorized")
                && flag(environment, "pinpop.extraction.tiktok.private-derived-display-authorized");
    }

    private static boolean youtubeWorkerEnabled(Environment environment) {
        return environment.matchesProfiles("worker")
                && flag(environment, "pinpop.extraction-job.youtube-worker-enabled");
    }

    static TikTokJobAcquisition.ProductFallback tikTokFallback(Environment environment) {
        if (!"true".equals(environment.getProperty("pinpop.extraction.tiktok.product-fallback-verified"))) return null;
        String scope = environment.getProperty("pinpop.extraction.tiktok.verified-account-scope", "");
        String generation = environment.getProperty("pinpop.extraction.tiktok.verified-account-generation", "");
        if (scope.isBlank() || generation.isBlank()
                || !scope.equals(environment.getProperty("pinpop.apify-capacity.account-scope"))
                || !generation.equals(environment.getProperty("pinpop.apify-capacity.generation", "1"))) return null;
        String credential = environment.getProperty("pinpop.extraction.apify.api-token", "");
        String verifiedDigest = environment.getProperty("pinpop.extraction.tiktok.verified-credential-sha256", "");
        if (credential.isBlank() || !verifiedDigest.matches("[0-9a-f]{64}")) return null;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(credential.getBytes(StandardCharsets.UTF_8));
            if (!MessageDigest.isEqual(digest, HexFormat.of().parseHex(verifiedDigest))) return null;
            return new TikTokJobAcquisition.ProductFallback(credential,
                    new BigDecimal(environment.getProperty("pinpop.extraction.tiktok.product-fallback-max-charge-usd", "")));
        } catch (IllegalArgumentException | NoSuchAlgorithmException unavailable) {
            return null;
        }
    }

    static boolean tikTokCarouselOcrAuthorized(Environment environment) {
        return java.util.stream.Stream.of("enabled", "download-authorized", "recognition-authorized",
                "model-input-authorized", "private-derived-save-authorized")
                .allMatch(property -> flag(environment, "pinpop.extraction-job.tiktok-carousel-ocr." + property));
    }

	private static boolean flag(Environment environment, String key) {
		String value = environment.getProperty(key, "false");
		if (!("true".equals(value) || "false".equals(value))) {
			throw new IllegalArgumentException(key + " must be exact lowercase true or false");
		}
		return Boolean.parseBoolean(value);
	}
}
