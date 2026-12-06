package com.pinpop.placeenrichment.infrastructure.tavily;

import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.security.MessageDigest;

import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.*;
import com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort;
import com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort.SubmissionAccessFailure;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyTelemetry.*;
import tools.jackson.databind.JsonNode;

/** Called by the async Worker only: bounded polling with durable at-most-once creation. */
public final class TavilyStructuredResearchAdapter implements PlaceResearchPort {
	private static final int BODY_CAP = 262_144;
	private final TavilyEndpoint endpoint;
	private final TavilyHttpTransport transport;
	private final TavilyTelemetry telemetry;
	private final ResearchSubmissionPort submissions;
	private final TavilyPlaceResearchAdapter extract;
	private final Duration pollInterval;
	private final com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver usageObserver;

	public TavilyStructuredResearchAdapter(TavilyEndpoint endpoint, TavilyHttpTransport transport,
			TavilyTelemetry telemetry, ResearchSubmissionPort submissions) {
		this(endpoint, transport, telemetry, submissions, Duration.ofSeconds(5));
	}
	TavilyStructuredResearchAdapter(TavilyEndpoint endpoint, TavilyHttpTransport transport,
			TavilyTelemetry telemetry, ResearchSubmissionPort submissions, Duration pollInterval) {
		this.usageObserver = transport instanceof ObservedTavilyHttpTransport observed ? observed.observer()
				: com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.noop();
		this.endpoint = Objects.requireNonNull(endpoint);
		this.transport = Objects.requireNonNull(transport);
		this.telemetry = Objects.requireNonNull(telemetry);
		this.submissions = Objects.requireNonNull(submissions);
		this.extract = new TavilyPlaceResearchAdapter(endpoint, transport, telemetry);
		this.pollInterval = Objects.requireNonNull(pollInterval);
	}

	@Override
	public Result research(Request request) {
		Objects.requireNonNull(request, "request");
		StageResult rejected = failure(FailureReason.PROVIDER_POLICY_REJECTED);
		return new Result(rejected, rejected);
	}

	@Override
	public Result research(Request request, ExecutionContext execution, long budgetMillis) {
		Objects.requireNonNull(request, "request");
		if (execution == null || budgetMillis < 0 || budgetMillis > 180_000) {
			StageResult rejected = failure(FailureReason.PROVIDER_POLICY_REJECTED);
			return new Result(rejected, rejected);
		}
		if (budgetMillis == 0) {
			StageResult timedOut = failure(FailureReason.PROVIDER_TIMEOUT);
			return new Result(timedOut, timedOut);
		}
		long deadline = System.nanoTime() + Duration.ofMillis(budgetMillis).toNanos();
		StageResult kakao;
		long extractBudget = Math.min(30_000,
				Math.max(0, Duration.ofNanos(deadline - System.nanoTime()).toMillis()));
		try { kakao = this.extract.researchBusinessHours(request, extractBudget); }
		catch (RuntimeException invalid) { kakao = failure(FailureReason.PROVIDER_RESPONSE_INVALID); }
		Result research;
		try { research = structured(request, execution, deadline); }
		catch (SubmissionAccessFailure databaseUnavailable) { throw databaseUnavailable; }
		catch (CallFailure failed) { research = new Result(failed.stage, empty()); }
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			research = new Result(failure(FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE), empty());
		}
		catch (RuntimeException invalid) { research = new Result(failure(FailureReason.PROVIDER_RESPONSE_INVALID), empty()); }
		// Never mix days across sources. A usable exact Kakao schedule wins as a whole.
		StageResult hours = !kakao.facts().isEmpty() ? kakao
				: research.businessHours().status() != StageStatus.NOT_FOUND ? research.businessHours() : kakao;
		return new Result(research.general(), hours);
	}

	private Result structured(Request request, ExecutionContext execution, long deadline)
			throws InterruptedException {
		if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
		byte[] body = JsonSupport.JSON.writeValueAsBytes(TavilyResearchSchema.body(request));
		byte[] digest;
		try { digest = MessageDigest.getInstance("SHA-256").digest(
				(TavilyResearchSchema.VERSION + "\u0000" + request.providerPlaceId() + "\u0000"
						+ request.name() + "\u0000" + request.preferredAddress())
						.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
		catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
		if (System.nanoTime() >= deadline) throw new CallFailure(failure(FailureReason.PROVIDER_TIMEOUT));
		ResearchSubmissionPort.Reservation reserved = this.submissions.reserve(execution, digest);
		var usage = this.usageObserver.open("research_run","none");
		boolean[] createdAttempt = {false};
		boolean observedCredits = false;
		try {
		String id = reserved.requestId();
		long durableRemaining = Math.max(0,
				Duration.between(reserved.databaseNow(), reserved.expiresAt()).toNanos());
		deadline = Math.min(deadline, System.nanoTime() + durableRemaining);
		if (reserved.maySubmit()) {
			if (deadline-System.nanoTime()<=0) throw new CallFailure(failure(FailureReason.PROVIDER_TIMEOUT));
			ResearchResponse created = exchange(this.endpoint.researchUri(), body, deadline, Operation.RESEARCH_CREATE, () -> createdAttempt[0] = true);
            String outcome = "invalid_response";
            try { id = identifier(created.document()); outcome = "success"; }
            finally { created.wire().complete(outcome); }
			if (!this.submissions.accepted(execution, id))
				throw new CallFailure(failure(FailureReason.PROVIDER_POLICY_REJECTED));
		}
		else if (id == null) {
			record(Operation.RESEARCH_CREATE, failure(FailureReason.PROVIDER_POLICY_REJECTED),
					Diagnostic.SUBMISSION_UNKNOWN, 0, 0);
			throw new CallFailure(failure(FailureReason.PROVIDER_POLICY_REJECTED));
		}
		for (int polls = 0; polls < 36; polls++) {
			if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
			long remaining = deadline - System.nanoTime();
			if (remaining <= this.pollInterval.toNanos()) break;
			Thread.sleep(this.pollInterval);
			if (!this.submissions.reservePoll(execution, id)) break;
            ResearchResponse delivered = exchange(this.endpoint.researchStatusUri(id), null, deadline, Operation.RESEARCH_POLL);
            String outcome = "invalid_response";
            try {
                JsonNode response = delivered.document();
                if (!id.equals(identifier(response))) throw new CallFailure(failure(FailureReason.PROVIDER_RESPONSE_INVALID));
                JsonNode statusNode = response.get("status");
                String status = statusNode != null && statusNode.isTextual() ? statusNode.textValue() : "";
                if (status.equals("pending") || status.equals("in_progress")) { outcome = "success"; continue; }
                if (status.equals("failed")) { outcome = "success"; throw new CallFailure(failure(FailureReason.PROVIDER_CLIENT_ERROR)); }
                if (!status.equals("completed")) throw new CallFailure(failure(FailureReason.PROVIDER_RESPONSE_INVALID));
                java.math.BigDecimal observedCredit = delivered.credits();
                if (reserved.maySubmit()) {
                    usage.usage(observedCredit == null ? java.util.Map.of() : java.util.Map.of("credit", observedCredit), observedCredit != null, null, null);
                    observedCredits = true;
                }
                JsonNode credits = response.path("usage").path("credits");
                if (credits.isNumber() && Double.isFinite(credits.doubleValue()) && credits.doubleValue() >= 0)
                    this.telemetry.researchCredits(credits.doubleValue());
                Result parsed = TavilyResearchResultParser.parse(response, request);
                if (parsed.general().failure() == null && parsed.businessHours().failure() == null) outcome = "success";
                record(Operation.RESEARCH_RESULT, parsed.general(), Diagnostic.NONE, 0, 0);
                return parsed;
            } finally { delivered.wire().complete(outcome); }
		}
		throw new CallFailure(failure(FailureReason.PROVIDER_TIMEOUT));
		} finally {
			if (!reserved.maySubmit()) usage.usage(java.util.Map.of(),false,"resumed_unaccounted",null);
			else if (createdAttempt[0] && !observedCredits) usage.usage(java.util.Map.of(),false,null,null);
		}
	}

	private ResearchResponse exchange(java.net.URI uri, byte[] body, long deadline, Operation operation)
			throws InterruptedException {
		return exchange(uri,body,deadline,operation,() -> { });
	}

	private ResearchResponse exchange(java.net.URI uri, byte[] body, long deadline, Operation operation, Runnable dispatched)
			throws InterruptedException {
		long started = System.nanoTime();
		long remaining = deadline - started;
		if (remaining <= 0) throw new CallFailure(failure(FailureReason.PROVIDER_TIMEOUT));
		HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
				.timeout(Duration.ofNanos(Math.min(Duration.ofSeconds(20).toNanos(), remaining)))
				.header("Accept", "application/json").header("Accept-Encoding", "identity");
		if (this.endpoint.production()) builder.header("Authorization", "Bearer " + this.endpoint.credential());
		HttpRequest wire = body == null ? builder.GET().build() : builder.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
		try {
			dispatched.run();
			TavilyBoundedResponse response = this.transport.send(wire, BODY_CAP);
			String observedOutcome = "invalid_response";
            boolean handedOff = false;
			try {
			int code = response.statusCode();
			boolean success = body == null ? code == 200 || code == 202 : code == 200 || code == 201;
			if (!success) { observedOutcome = "http_error"; throw new CallFailure(Objects.requireNonNullElseGet(
					TavilyPlaceResearchAdapter.status(response), () -> failure(FailureReason.PROVIDER_RESPONSE_INVALID))); }
			String type = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].trim();
			if (System.nanoTime() >= deadline) { observedOutcome = "timeout"; throw new CallFailure(failure(FailureReason.PROVIDER_TIMEOUT)); }
			if (!type.equalsIgnoreCase("application/json"))
				throw new CallFailure(failure(FailureReason.PROVIDER_RESPONSE_INVALID));
			JsonNode value = JsonSupport.JSON.readTree(response.body());
			if (value == null || !value.isObject()) throw new CallFailure(failure(FailureReason.PROVIDER_RESPONSE_INVALID));
			record(operation, empty(), Diagnostic.NONE, 1, started);
			handedOff = true;
            return new ResearchResponse(value, response, ObservedTavilyHttpTransport.credits(response.body()));
            } finally { if (!handedOff) response.complete(observedOutcome); }
		}
		catch (InterruptedException interrupted) { throw interrupted; }
		catch (CallFailure failed) { record(operation, failed.stage, Diagnostic.NONE, 1, started); throw failed; }
		catch (Exception exception) {
			StageResult failed = failure(exception instanceof HttpTimeoutException ? FailureReason.PROVIDER_TIMEOUT
					: exception instanceof TavilyResponseTooLargeException ? FailureReason.PROVIDER_RESPONSE_TOO_LARGE
					: exception instanceof java.io.IOException ? FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE
					: FailureReason.PROVIDER_RESPONSE_INVALID);
			record(operation, failed, TavilyPlaceResearchAdapter.transportDiagnostic(exception), 1, started);
			throw new CallFailure(failed);
		}
	}

    private record ResearchResponse(JsonNode document, TavilyBoundedResponse wire, java.math.BigDecimal credits) { }

	private static String identifier(JsonNode value) {
		JsonNode id = value.get("request_id");
		if (id == null || !id.isTextual() || !id.textValue().matches("[A-Za-z0-9_-]{1,128}"))
			throw new CallFailure(failure(FailureReason.PROVIDER_RESPONSE_INVALID));
		return id.textValue();
	}
	private void record(Operation operation, StageResult result, Diagnostic diagnostic, int calls, long started) {
		this.telemetry.record(new Event(Provider.TAVILY, operation, Stage.TAVILY_RESEARCH,
				Outcome.valueOf(result.status().name()), result.failure() == null ? Reason.NONE
						: Reason.valueOf(result.failure().reason().name()), diagnostic,
				"tavily-place-research-repair.v5", calls, 0, 0, 0, 0, 0, 0,
				result.facts().size(), result.facts().size(), 0, 0, 0, 0,
				started == 0 ? 0 : Duration.ofNanos(System.nanoTime() - started).toMillis()));
	}
	private static StageResult empty() { return new StageResult(StageStatus.NOT_FOUND, List.of(), null, false, false); }
	private static StageResult failure(FailureReason reason) {
		boolean retry = reason == FailureReason.PROVIDER_TIMEOUT || reason == FailureReason.PROVIDER_TRANSPORT_UNAVAILABLE;
		return StageResult.failed(new Failure(reason, retry, retry ? 60 : 0));
	}
	private static final class CallFailure extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final StageResult stage;
		private CallFailure(StageResult stage) { super("research stage failed", null, false, false); this.stage = stage; }
	}
}
