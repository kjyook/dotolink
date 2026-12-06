package com.pinpop.savedplacecard.bootstrap.api.query;

import static com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.*;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.UUID;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.api.query.SavedPlaceCardDetailV2Controller;
import com.pinpop.savedplacecard.api.query.SavedPlaceCardQueryController;
import com.pinpop.savedplacecard.api.query.SavedPlaceCardQueryOwnerResolver;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

@ApiRuntime
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import({
		SavedPlaceCardQueryController.class,
        com.pinpop.savedplacecard.api.query.SavedPlaceCardDetailV3Controller.class,
		SavedPlaceCardQueryApiBootstrapConfiguration.DetailV2Api.class
})
public class SavedPlaceCardQueryApiBootstrapConfiguration {
	@Bean(destroyMethod = "close")
	QueuedSavedQueryDiagnostics savedQueryDiagnosticSink(
			org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registries) {
		var logger = org.slf4j.LoggerFactory.getLogger("com.pinpop.placeenrichment.mapfirst.diagnostic");
		var registry = registries.getIfAvailable();
		var metrics = new QueryDiagnosticMetrics(registry);
		return new QueuedSavedQueryDiagnostics(
				payload -> logger.info("map_first {}", payload), metrics::dropped, metrics::emitted);
	}

	/** Own-feature translation; the canonical diagnostic family introduces no cross-feature dependency. */
	@Bean
	com.pinpop.savedplacecard.api.query.QueryDiagnosticObserver savedQueryDiagnosticObserver(
			@org.springframework.beans.factory.annotation.Qualifier("savedQueryDiagnosticSink") QueuedSavedQueryDiagnostics sink) {
		var reports = new com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort() {

			public void job(java.util.UUID job) {
				if (job != null) QueryTraceContext.bindJob(job, -1, -1);
				else QueryTraceContext.report(
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Stage.QUERY,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_READ,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Outcome.SKIPPED,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.NO_JOB);
			}
			public void record(Event event) {
				var branch = switch (event.branch() ){
					case JOB_READ, QUERY_RETURN -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_READ;
					case METADATA_READ, METADATA_VALIDATE -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_METADATA;
					case LEGACY_PROJECTION, FIELD_PROJECT, SOURCE_PROJECT -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_PROJECTION;
					case DIAGNOSTIC_GAP -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.DIAGNOSTIC_GAP;
				};
				var reason = switch (event.reason() ){
					case NONE -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.NONE;
					case NO_JOB -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.NO_JOB;
					case MAP_FIRST -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.MAP_FIRST_PROJECTION;
					case LEGACY -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.LEGACY_PROJECTION;
					case INVALID_METADATA -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.CONTENT_INVALID;
					case NO_LOSSLESS_PROJECTION -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.NO_LOSSLESS_PROJECTION;
					case UNEXPECTED_INTERNAL -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.UNEXPECTED_INTERNAL;
					case UNKNOWN_FIELD -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.UNCLASSIFIED_REASON;
					case INVALID_DIAGNOSTIC -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.INVALID_DIAGNOSTIC;
				};
				QueryTraceContext.report(
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Stage.QUERY, branch,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Outcome.valueOf(event.outcome().name()), reason,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Field.valueOf(event.field().name()),
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.SourceKind.NONE,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Block.NONE,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Coverage.NONE,
						-1, -1, event.inputs(), event.outputs(), event.bytes(), event.present());
			}
		};
		return com.pinpop.savedplacecard.api.query.QueryDiagnosticObserver.safe(new com.pinpop.savedplacecard.api.query.QueryDiagnosticObserver() {

			public Scope open() {
				var feature = QueryTraceContext.open(sink::record);
				var query = com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticContext.open(reports);
				return () -> { if (query.closeCurrent() )feature.close(); };
			}
			public void event(Boundary boundary, Result result, int bytes) {
				var reason = switch (result ){
					case NO_JOB -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.NO_JOB;
					case LEGACY -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.LEGACY_PROJECTION;
					case MAP_FIRST -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.MAP_FIRST_PROJECTION;
					case INVALID -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.CONTENT_INVALID;
					case OVERSIZE -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.INPUT_LIMIT;
					case UNEXPECTED -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.UNEXPECTED_INTERNAL;
					case UNAVAILABLE -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.QUERY_UNAVAILABLE;
					case PASSED -> switch (boundary ){
						case OWNER -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.OWNER_AUTHORIZED;
						case REQUEST_DECODE -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.REQUEST_DECODED;
						case USE_CASE, QUERY_RETURN -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.QUERY_USE_CASE_RETURNED;
						case SELECTOR -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.SELECTOR_RESOLVED;
						case PROJECTION -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.PROJECTION_APPLIED;
					};
					case RETURNED -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Reason.QUERY_RESPONSE_RETURNED;
				};
				var branch = switch (boundary ){
					case OWNER -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_OWNER;
					case USE_CASE -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_USE_CASE;
					case REQUEST_DECODE -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_DECODE;
					case SELECTOR -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_SELECTOR;
					case PROJECTION -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_PROJECTION;
					case QUERY_RETURN -> com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Branch.QUERY_RESPONSE;
				};
				QueryTraceContext.report(
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Stage.PROJECTION,
						branch,
						result == Result.UNEXPECTED ? com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Outcome.THROWN
							: result == Result.INVALID || result == Result.OVERSIZE ? com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Outcome.REJECTED
								: result == Result.NO_JOB || result == Result.UNAVAILABLE ? com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Outcome.SKIPPED
								: com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Outcome.RETURNED, reason,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Field.NONE,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.SourceKind.NONE,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Block.NONE,
						com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardTraceEvent.Coverage.NONE,
						-1, -1, 0, 0, Math.max(0, Math.min(32 * 1_024 * 1_024, bytes)), bytes > 0);
			}
		});
	}

	@Bean
	SavedPlaceCardQueryOwnerResolver savedPlaceCardQueryOwnerResolver() {
		return authentication -> authentication != null
				&& authentication.getPrincipal() instanceof RequestPrincipal principal
						? principal.userId() : null;
	}

	@ApiRuntime
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnProperty(
			name = "pinpop.saved-place-card-detail-v2.enabled", havingValue = "true")
	@Import(SavedPlaceCardDetailV2Controller.class)
	static class DetailV2Api {

		@Bean
		@Order(1)
		SecurityFilterChain savedPlaceCardDetailV2SecurityFilterChain(
				HttpSecurity http, AuthSecurityCookies cookies,
				ResolveSessionUseCase sessions, AuthProblemWriter problems,
				AuthCookieWriter cookieWriter) throws Exception {
			SavedPlaceCardDetailV2AuthenticationFilter authentication =
					new SavedPlaceCardDetailV2AuthenticationFilter(
							cookies, sessions, problems, cookieWriter);
			http.securityMatcher(request -> {
                        String path = request.getRequestURI();
                        boolean saveRoute = "POST".equals(request.getMethod()) &&
                                ("/api/v2/saved-place-cards/batch".equals(path) ||
                                 "/api/v2/saved-place-cards/source-information-comparisons".equals(path) ||
                                 "/api/v2/saved-place-cards/from-map".equals(path));
                        return (path.equals("/api/v2/saved-place-cards") || path.startsWith("/api/v2/saved-place-cards/")) && !saveRoute;
                    })
					.csrf(AbstractHttpConfigurer::disable)
					.cors(AbstractHttpConfigurer::disable)
					.httpBasic(AbstractHttpConfigurer::disable)
					.formLogin(AbstractHttpConfigurer::disable)
					.logout(AbstractHttpConfigurer::disable)
					.requestCache(cache -> cache.disable())
					.sessionManagement(session -> session
							.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
					.authorizeHttpRequests(authorize -> authorize
							.requestMatchers(HttpMethod.GET, "/api/v2/saved-place-cards/**")
									.authenticated()
							.anyRequest().denyAll())
					.exceptionHandling(exceptions -> exceptions
							.authenticationEntryPoint((request, response, failure) ->
									problems.write(request, response,
											com.pinpop.auth.application.port.in.session
													.AuthSessionException.Code.AUTH_ACCESS_MISSING))
							.accessDeniedHandler((request, response, failure) ->
									problems.write(request, response,
											com.pinpop.auth.application.port.in.session
													.AuthSessionException.Code.AUTH_FORBIDDEN)))
					.addFilterBefore(authentication, AnonymousAuthenticationFilter.class);
			return http.build();
		}
	}

	/** Request-local typed reports. Only bootstrap opens/propagates scopes; no MDC or wire input. */
	static final class QueryTraceContext {
		private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
		private QueryTraceContext() { }
		private static Invocation currentInvocation() {
			Scope scope = CURRENT.get(); return scope == null ? null : scope.invocation;
		}

		public static Scope open(Function<SavedPlaceCardTraceEvent, Delivery> sink) {
			return open(sink, Clock.systemUTC(), System::nanoTime);
		}

		/** Diagnostic clocks only, never the business query/lease/deadline clock. */
		static Scope open(Function<SavedPlaceCardTraceEvent, Delivery> sink, Clock clock,
				java.util.function.LongSupplier monotonic) {
			Invocation invocation = new Invocation(sink, clock, monotonic);
			Scope scope = new Scope(invocation, true);
			report(Stage.INVOCATION, Branch.INVOCATION_OPEN, Outcome.STARTED, Reason.NO_JOB);
			return scope;
		}

		/** Explicit child-thread propagation, never inheritance or a new business invocation. */
		public static Captured capture() { return new Captured(currentInvocation()); }
		public record Captured(Invocation invocation) {
			public Scope attach() { return new Scope(invocation, false); }
		}

		public static String jobTrace(UUID job) {
			if (job == null || job.version() != 4 || job.variant() != 2) return "NOT_BOUND";
			try {
				return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
						("pinpop.place-enrichment.trace.v1\0" + job).getBytes(StandardCharsets.UTF_8)));
			}
			catch (NoSuchAlgorithmException unavailable) { return "NOT_BOUND"; }
		}

		public static void bindJob(UUID alreadyReadJob, int attempt, int callOrdinal) {
			Invocation invocation = currentInvocation();
			if (invocation == null) return;
			String trace = jobTrace(alreadyReadJob);
			if (trace.equals("NOT_BOUND") ){
				report(Stage.INVOCATION, Branch.JOB_BIND, Outcome.UNKNOWN, Reason.INVALID_JOB_TRACE);
				return;
			}
			if (!invocation.jobTrace.equals("NOT_BOUND") && !invocation.jobTrace.equals(trace)) {
				report(Stage.INVOCATION, Branch.JOB_BIND, Outcome.GAP, Reason.CONTEXT_MISMATCH);
				return;
			}
			invocation.jobTrace = trace;
			invocation.attempt = attempt;
			invocation.callOrdinal = callOrdinal;
			report(Stage.INVOCATION, Branch.JOB_BIND, Outcome.PASSED, Reason.JOB_BOUND);
		}

		public static void ordinal(int callOrdinal) {
			Invocation invocation = currentInvocation();
			if (invocation != null) invocation.callOrdinal = callOrdinal;
		}

		public static void unexpected(Branch boundary) {
			Invocation invocation = currentInvocation();
			if (invocation != null) report(invocation.lastStage, boundary, Outcome.THROWN, Reason.UNEXPECTED_INTERNAL);
		}

		/** Identity is retained only in the live bounded invocation; only its ordinal leaves it. */
		public static int sourceOrdinal(String identity) {
			Invocation invocation = currentInvocation();
			return invocation == null ? -1 : invocation.ordinal(invocation.sources, identity, 12);
		}

		public static int factOrdinal(String identity) {
			Invocation invocation = currentInvocation();
			return invocation == null ? -1 : invocation.ordinal(invocation.facts, identity, 128);
		}



		/** Preserve the already evaluated business value/exception; never inspect or serialize it. */






		public static void report(Stage stage, Branch branch, Outcome outcome, Reason reason) {
			report(stage, branch, outcome, reason, Field.NONE, SourceKind.NONE, Block.NONE,
					Coverage.NONE, -1, -1, 0, 0, 0, false);
		}

		public static void report(Stage stage, Branch branch, Outcome outcome, Reason reason,
				Field field, SourceKind sourceKind, Block block, Coverage coverage,
				int sourceOrdinal, int factOrdinal, int inputCount, int outputCount,
				int byteCount, boolean present) {
			Invocation invocation = currentInvocation();
			if (invocation == null) return;
			invocation.report(stage, branch, outcome, reason, field, sourceKind, block, coverage,
					sourceOrdinal, factOrdinal, inputCount, outputCount, byteCount, present);
		}

		public static final class Scope implements AutoCloseable {
			private final Invocation invocation;
			private final Scope previous;
			private final Thread thread = Thread.currentThread();
			private final boolean owner;
			private boolean closed;
			private Scope(Invocation invocation, boolean owner) {
				this.previous = CURRENT.get(); this.invocation = invocation; this.owner = owner;
				CURRENT.set(this);
			}
			@Override public void close() {
				if (closed )return;
				if (thread != Thread.currentThread() || CURRENT.get() != this) return;
				closed = true;
				try { if (owner && invocation != null) invocation.finish(); }
				finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
			}
		}

		public static final class Invocation {
			private final Function<SavedPlaceCardTraceEvent, Delivery> sink;
			private final Clock clock;
			private final java.util.function.LongSupplier monotonic;
			private final String trace = UUID.randomUUID().toString();
			private final long started;
			private final AtomicLong sequence = new AtomicLong();
			private final AtomicLong dropped = new AtomicLong();
			private volatile String jobTrace = "NOT_BOUND";
			private volatile int attempt = -1;
			private volatile int callOrdinal = -1;
			private volatile Stage lastStage = Stage.INVOCATION;
			private volatile Outcome terminal = Outcome.UNKNOWN;
			private volatile boolean finished;
			private final java.util.Map<String, Integer> sources = new java.util.LinkedHashMap<>();
			private final java.util.Map<String, Integer> facts = new java.util.LinkedHashMap<>();
			private Invocation(Function<SavedPlaceCardTraceEvent, Delivery> sink, Clock clock,
					java.util.function.LongSupplier monotonic) {
				this.sink = sink; this.clock = clock; this.monotonic = monotonic; this.started = monotonic.getAsLong();
			}
			private synchronized int ordinal(java.util.Map<String, Integer> ordinals, String identity, int capacity) {
				if (identity == null) return -1;
				Integer existing = ordinals.get(identity);
				if (existing != null) return existing;
				if (ordinals.size() >= capacity || finished) return -1;
				int next = ordinals.size();
				ordinals.put(identity, next);
				return next;
			}
			private synchronized void report(Stage stage, Branch branch, Outcome outcome, Reason reason,
					Field field, SourceKind sourceKind, Block block, Coverage coverage,
					int sourceOrdinal, int factOrdinal, int inputs, int outputs, int bytes, boolean present) {
				if (finished ){
					// A propagated callback after END must invalidate read-back completeness,
					// not silently disappear behind a previously emitted successful marker.
					drop();
					try {
						long next = sequence.incrementAndGet();
						SavedPlaceCardTraceEvent gap = new SavedPlaceCardTraceEvent(Kind.GAP,
								jobTrace, trace, next, next, next, 1, clock.millis(), elapsed(), attempt,
							callOrdinal, stage, branch, Outcome.GAP,
								Reason.AFTER_INVOCATION_END, Field.NONE, SourceKind.NONE, Block.NONE,
								Coverage.NONE, -1, -1, 0, 0, 0, false, 0, 0, 0);
						if (sink != null) sink.apply(gap);
					}
					catch (RuntimeException unavailable) { /* No sink acknowledgement: UNKNOWN. */ }
					return;
				}
				if (sequenceLimited(stage, branch) )return;
				long next = sequence.incrementAndGet();
				lastStage = stage;
				if (reason == Reason.ACTUAL_ACK_RETURNED || reason == Reason.ACTUAL_NACK_RETURNED
						|| reason == Reason.ACTUAL_REJECT_RETURNED || reason == Reason.QUERY_RESPONSE_RETURNED)
					terminal = outcome;
				try {
					SavedPlaceCardTraceEvent event = new SavedPlaceCardTraceEvent(Kind.DECISION,
							jobTrace, trace, next, next, next, 1, clock.millis(), elapsed(), attempt,
							callOrdinal, stage, branch, outcome, reason, field, sourceKind, block,
							coverage, sourceOrdinal, factOrdinal, inputs, outputs, bytes, present, 0, 0, 0);
					Delivery delivery = sink == null ? null : sink.apply(event);
					if (delivery == null || delivery == Delivery.DROPPED) drop();
				}
				catch (RuntimeException observationFailure) { drop(); }
			}
			private boolean sequenceLimited(Stage stage, Branch branch) {
				// Reserve one position for an explicit gap and the final position for END.
				// This limits diagnostics only; the already evaluated business value is unchanged.
				if (sequence.get() < COUNT_CAP - 2) return false;
				drop();
				if (sequence.get() == COUNT_CAP - 2) {
					long next = sequence.incrementAndGet();
					lastStage = stage;
					try {
						SavedPlaceCardTraceEvent gap = new SavedPlaceCardTraceEvent(Kind.GAP,
								jobTrace, trace, next, next, next, 1, clock.millis(), elapsed(), attempt,
								callOrdinal, stage, branch, Outcome.GAP, Reason.SEQUENCE_LIMIT,
								Field.NONE, SourceKind.NONE, Block.NONE, Coverage.NONE, -1, -1,
								0, 0, 0, false, 0, 0, 0);
						if (sink != null) sink.apply(gap);
					}
					catch (RuntimeException unavailable) { /* Gap unconfirmed: UNKNOWN, never COMPLETE. */ }
				}
				return true;
			}
			private void drop() { dropped.updateAndGet(value -> Math.min(COUNT_CAP, value + 1)); }
			private long elapsed() { return Math.min(86_400_000L, Math.max(0, (monotonic.getAsLong() - started) / 1_000_000)); }
			private synchronized void finish() {
				if (finished )return;
				finished = true;
				sources.clear(); facts.clear();
				long expected = sequence.get();
				try {
					long next = sequence.incrementAndGet();
					SavedPlaceCardTraceEvent marker = new SavedPlaceCardTraceEvent(Kind.INVOCATION_END,
							jobTrace, trace, next, next, next, 1, clock.millis(), elapsed(), attempt,
							callOrdinal, lastStage, Branch.INVOCATION_CLOSE, terminal,
							Reason.MARKER_UNCONFIRMED, Field.NONE, SourceKind.NONE, Block.NONE,
							Coverage.NONE, -1, -1, 0, 0, 0, false, expected, 0, dropped.get());
					Delivery delivery = sink == null ? null : sink.apply(marker);
					if (delivery == null || delivery == Delivery.DROPPED) drop();
				}
				catch (RuntimeException observationFailure) { drop(); }
			}
		}
	}


	/** Fixed-order closed JSON; never delegates an arbitrary object to a serializer. */
	static final class QueryDiagnosticEncoder {
		private QueryDiagnosticEncoder() { }
		public static String encode(SavedPlaceCardTraceEvent event) {
			StringBuilder json = new StringBuilder(768);
			json.append("{\"schema\":\"").append(SavedPlaceCardTraceEvent.SCHEMA)
					.append("\",\"policy\":\"").append(SavedPlaceCardTraceEvent.POLICY)
					.append("\",\"job_trace\":\"").append(event.jobTrace())
					.append("\",\"invocation_trace\":\"").append(event.invocationTrace())
					.append("\",\"kind\":\"").append(event.kind().name())
					.append("\",\"seq\":").append(event.sequence())
					.append(",\"first_seq\":").append(event.firstSequence())
					.append(",\"last_seq\":").append(event.lastSequence())
					.append(",\"count\":").append(event.count())
					.append(",\"time_ms\":").append(event.eventTimeMillis())
					.append(",\"duration_ms\":").append(event.durationMillis())
					.append(",\"attempt\":").append(number(event.attempt()))
					.append(",\"call_ordinal\":").append(number(event.callOrdinal()))
					.append(",\"stage\":\"").append(event.stage().name())
					.append("\",\"branch\":\"").append(event.branch().name())
					.append("\",\"outcome\":\"").append(event.outcome().name())
					.append("\",\"reason\":\"").append(event.reason().name())
					.append("\",\"field\":\"").append(event.field().name())
					.append("\",\"source_kind\":\"").append(event.sourceKind().name())
					.append("\",\"block\":\"").append(event.block().name())
					.append("\",\"coverage\":\"").append(event.coverage().name())
					.append("\",\"source_ordinal\":").append(number(event.sourceOrdinal()))
					.append(",\"fact_ordinal\":").append(number(event.factOrdinal()))
					.append(",\"inputs\":").append(event.inputCount())
					.append(",\"outputs\":").append(event.outputCount())
					.append(",\"bytes\":").append(event.byteCount())
					.append(",\"present\":").append(event.present())
					.append(",\"expected\":").append(event.expected())
					.append(",\"emitted\":").append(event.emitted())
					.append(",\"dropped\":").append(event.dropped()).append('}');
			String encoded = json.toString();
			if (encoded.getBytes(StandardCharsets.UTF_8).length > SavedPlaceCardTraceEvent.EVENT_BYTE_CAP)
				throw new IllegalArgumentException("diagnostic encoding exceeds byte cap");
			return encoded;
		}
		private static String number(int value) { return value == -1 ? "\"UNKNOWN\"" : Integer.toString(value); }
	}


	/** Nonblocking, bounded diagnostics. Accepted enqueue is not logger or collector persistence. */
	static final class QueuedSavedQueryDiagnostics implements AutoCloseable {
		private final ArrayBlockingQueue<SavedPlaceCardTraceEvent> queue;
		private final Consumer<String> writer;
		private final Consumer<Reason> dropObservation;
		private final Consumer<SavedPlaceCardTraceEvent> emittedObservation;
		private final AtomicBoolean accepting = new AtomicBoolean(true);
		private final Map<Reason, AtomicLong> drops = new java.util.EnumMap<>(Reason.class);
		private final Map<String, Counts> invocations = new LinkedHashMap<>();
		private final Map<HoldKey, SavedPlaceCardTraceEvent> holds = new LinkedHashMap<>();
		private final Thread worker;

		public QueuedSavedQueryDiagnostics(Consumer<String> writer, Consumer<Reason> dropObservation) {
			this(writer, dropObservation, event -> {}, QUEUE_CAP, true);
		}

		public QueuedSavedQueryDiagnostics(Consumer<String> writer, Consumer<Reason> dropObservation,
				Consumer<SavedPlaceCardTraceEvent> emittedObservation) {
			this(writer, dropObservation, emittedObservation, QUEUE_CAP, true);
		}

		QueuedSavedQueryDiagnostics(Consumer<String> writer, Consumer<Reason> dropObservation,
				int capacity, boolean startWorker) {
			this(writer, dropObservation, event -> {}, capacity, startWorker);
		}

		QueuedSavedQueryDiagnostics(Consumer<String> writer, Consumer<Reason> dropObservation,
				Consumer<SavedPlaceCardTraceEvent> emittedObservation, int capacity, boolean startWorker) {
			if (capacity < 1 || capacity > QUEUE_CAP) throw new IllegalArgumentException("diagnostic queue bound");
			this.queue = new ArrayBlockingQueue<>(capacity);
			this.writer = Objects.requireNonNull(writer);
			this.dropObservation = Objects.requireNonNull(dropObservation);
			this.emittedObservation = Objects.requireNonNull(emittedObservation);
			for (Reason reason : new Reason[] {Reason.ENCODE_REJECTED, Reason.QUEUE_OVERFLOW,
					Reason.WRITE_FAILED, Reason.AFTER_INVOCATION_END}) drops.put(reason, new AtomicLong());
			this.worker = startWorker ? Thread.ofPlatform().daemon(true)
					.name("pinpop-saved-query-diagnostics").start(this::run) : null;
		}

		public Delivery record(SavedPlaceCardTraceEvent event) {
			try {
				if (!accepting.get()) { drop(Reason.AFTER_INVOCATION_END); return Delivery.DROPPED; }
				QueryDiagnosticEncoder.encode(event);
				if (!queue.offer(event)) { drop(Reason.QUEUE_OVERFLOW); return Delivery.DROPPED; }
				return Delivery.QUEUED_LOCAL;
			}
			catch (RuntimeException malformed) { drop(Reason.ENCODE_REJECTED); return Delivery.DROPPED; }
		}

		public long dropped(Reason reason) {
			AtomicLong count = drops.get(reason);
			return count == null ? 0 : count.get();
		}

		private void drop(Reason reason) {
			AtomicLong counter = drops.get(reason);
			if (counter == null) return;
			long previous = counter.getAndUpdate(value -> Math.min(COUNT_CAP, value + 1));
			if (previous < COUNT_CAP) {
				try { dropObservation.accept(reason); }
				catch (RuntimeException unavailable) { /* No available channel means observation UNKNOWN. */ }
			}
		}

		private void run() {
			try {
				while (accepting.get() || !queue.isEmpty()) {
					SavedPlaceCardTraceEvent event = queue.poll(100, TimeUnit.MILLISECONDS);
					// An idle poll is not invocation completion; END/eviction/close own HOLD flush.
					if (event != null) consume(event);
				}
				flushHolds(null);
			}
			catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				accepting.set(false);
				drop(Reason.WRITE_FAILED);
			}
			catch (RuntimeException unavailable) {
				accepting.set(false);
				drop(Reason.WRITE_FAILED);
			}
		}

		/** Test-local deterministic drain, with the same production consumer and aggregation. */
		void drain() {
			SavedPlaceCardTraceEvent event;
			while ((event = queue.poll()) != null) consume(event);
			flushHolds(null);
		}

		private void consume(SavedPlaceCardTraceEvent event) {
			Counts counts = invocations.get(event.invocationTrace());
			if (counts == null) {
				if (invocations.size() >= QUEUE_CAP) evictOrphan();
				counts = new Counts();
				invocations.put(event.invocationTrace(), counts);
			}
			counts.last = event;
			if (event.kind() == Kind.INVOCATION_END) {
				flushHolds(event.invocationTrace());
				write(event.totals(counts.emitted, Math.min(COUNT_CAP, counts.dropped + event.dropped())), counts);
				invocations.remove(event.invocationTrace());
				return;
			}
			if (event.outcome() == Outcome.HOLD) {
				HoldKey key = new HoldKey(event.invocationTrace(), event.stage(), event.branch(), event.reason());
				try {
					if (!holds.containsKey(key) && holds.size() >= QUEUE_CAP) flushHolds(null);
					holds.merge(key, event, SavedPlaceCardTraceEvent::aggregate);
				}
				catch (RuntimeException invalidAggregate) {
					counts.dropped = Math.min(COUNT_CAP, counts.dropped + event.count());
					drop(Reason.ENCODE_REJECTED);
				}
				return;
			}
			write(event, counts);
		}

		/** A lost END cannot permanently exhaust state for unrelated later invocations. */
		private void evictOrphan() {
			String oldest = invocations.keySet().iterator().next();
			flushHolds(oldest);
			Counts counts = invocations.remove(oldest);
			drop(Reason.QUEUE_OVERFLOW);
			SavedPlaceCardTraceEvent last = counts.last;
			// Reuse the last observed position, not an invented business sequence or terminal marker.
			// An explicit GAP (or no available writer) keeps this orphan UNKNOWN even if a late END arrives.
			write(new SavedPlaceCardTraceEvent(Kind.GAP, last.jobTrace(), oldest,
					last.sequence(), last.sequence(), last.sequence(), 1,
					last.eventTimeMillis(), last.durationMillis(), last.attempt(), last.callOrdinal(),
					Stage.SINK, Branch.DIAGNOSTIC_GAP, Outcome.GAP, Reason.QUEUE_OVERFLOW,
					Field.NONE, SourceKind.NONE, Block.NONE, Coverage.NONE, -1, -1,
					0, 0, 0, false, 0, 0, 0), null);
		}

		private void flushHolds(String invocation) {
			for (HoldKey key : new ArrayList<>(holds.keySet())) {
				if (invocation == null || key.invocation.equals(invocation)) {
					SavedPlaceCardTraceEvent event = holds.remove(key);
					write(event, invocations.get(key.invocation));
				}
			}
		}

		private void write(SavedPlaceCardTraceEvent event, Counts counts) {
			try {
				writer.accept(QueryDiagnosticEncoder.encode(event));
				if (event.kind() != Kind.INVOCATION_END && counts != null)
					counts.emitted = Math.min(COUNT_CAP, counts.emitted + event.count());
				// A metric sink failure is not a failed logger write or a second business action.
				try { emittedObservation.accept(event); } catch (RuntimeException unavailable) { }
			}
			catch (RuntimeException unavailable) {
				if (counts != null) counts.dropped = Math.min(COUNT_CAP, counts.dropped + event.count());
				drop(Reason.WRITE_FAILED);
			}
		}

		@Override public void close() {
			accepting.set(false);
			if (worker == null) { drain(); return; }
			try {
				worker.join(3_000L);
				if (worker.isAlive() )drop(Reason.WRITE_FAILED);
			}
			catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				drop(Reason.WRITE_FAILED);
			}
		}

		private record HoldKey(String invocation, Stage stage, Branch branch, Reason reason) { }
		private static final class Counts { long emitted; long dropped; SavedPlaceCardTraceEvent last; }
	}


	static final class QueryDiagnosticMetrics {
			private final io.micrometer.core.instrument.MeterRegistry registry;
			QueryDiagnosticMetrics(io.micrometer.core.instrument.MeterRegistry registry) { this.registry = registry; }
			void emitted(SavedPlaceCardTraceEvent event) {
				if (registry == null) return;
				registry.counter("pinpop.place.enrichment.diagnostics.events", "kind", event.kind().name(),
						"stage", event.stage().name(), "outcome", event.outcome().name(), "reason", event.reason().name()).increment(event.count());
			}
			void dropped(SavedPlaceCardTraceEvent.Reason reason) {
				if (registry == null) return;
				switch (reason ){
					case ENCODE_REJECTED, QUEUE_OVERFLOW, WRITE_FAILED, AFTER_INVOCATION_END ->
							registry.counter("pinpop.place.enrichment.diagnostics.dropped", "reason", reason.name()).increment();
					default -> { }
				}
			}
		}
}
