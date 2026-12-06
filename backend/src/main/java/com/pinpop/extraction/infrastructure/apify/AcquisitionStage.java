package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.function.BooleanSupplier;

import com.pinpop.extraction.infrastructure.apify.ApifyConfiguration;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Observation;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Target;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Normalizer;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.SourceDocument;
import com.pinpop.extraction.application.port.out.SourcePreviewObservation;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail.Failure;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.PricingCategory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Acquisition for one request: create exactly one Actor run, poll it to a terminal state, and read
 * its dataset.
 *
 * <p>The stage is single-use and remembers the run as soon as an identifier exists, because from
 * that moment the caller owes a cleanup even if this stage then fails or is cancelled. Callers read
 * {@link #currentRun()} to discover that obligation.
 *
 * <p>There is no create retry, restart, reboot, resurrect, alternate Actor or fallback fetcher by
 * design: a second create could bill a second run and orphan the first.
 */
final class AcquisitionStage {

	private final ApifyHttp http;
	private final ObjectMapper objectMapper;
	private final com.pinpop.extraction.infrastructure.diagnostics.ApifyAcquisitionDiagnostics diagnostics;
	private final DatasetBinder binder;
	private final NormalizedInstagramUrl target;
	private final ApifyConfiguration configuration;
	private final CaptionAcquisitionProfile profile;
	private final RequestTelemetry telemetry;
	private final long deadlineNanos;
	private final Target tiktok;
	private final java.time.Clock clock;
	private final BooleanSupplier dispatchAllowed;
	private final Normalizer normalize;
	private int acquisitionPolls;
	private Instant tiktokFinishedAt;
	private boolean tiktokCostConfirmed;

    private final com.pinpop.extraction.application.port.out.RemoteRunCapacity capacity;
    private final String requestId;
    private com.pinpop.extraction.application.port.out.RemoteRunCapacity.Permit capacityPermit;
    private static final ObjectMapper NONCREATION_JSON = tools.jackson.databind.json.JsonMapper.builder(
            tools.jackson.core.json.JsonFactory.builder()
                    .enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder()
                            .maxNestingDepth(8).maxStringLength(ApifyProtocol.RUN_RESPONSE_CAP_BYTES)
                            .maxDocumentLength(ApifyProtocol.RUN_RESPONSE_CAP_BYTES).build()).build()).build();
    private boolean createTransportInvoked;
    private boolean explicitNoncreation;
	private RunSnapshot run;

	AcquisitionStage(
			ApifyHttp http,
			ObjectMapper objectMapper,
			DatasetBinder binder,
			NormalizedInstagramUrl target,
			ApifyConfiguration configuration,
			CaptionAcquisitionProfile profile,
            RequestTelemetry telemetry,
            com.pinpop.extraction.application.port.out.RemoteRunCapacity capacity, String requestId,
            com.pinpop.extraction.infrastructure.diagnostics.ApifyAcquisitionDiagnostics diagnostics) {
        this.diagnostics = diagnostics;
        this.capacity = capacity;
        this.requestId = requestId;
		this.http = http;
		this.objectMapper = objectMapper;
		this.binder = binder;
		this.target = target;
		this.configuration = configuration;
		this.profile = profile;
		this.telemetry = telemetry;
		this.tiktok = null;
		this.clock = null;
		this.dispatchAllowed = () -> true;
		this.normalize = null;
		this.deadlineNanos =
				http.deadlineFrom(telemetry.startedNanos(), ApifyProtocol.ACQUISITION_DEADLINE);
	}

    AcquisitionStage(ApifyHttp http, ObjectMapper objectMapper, Target target,
            ApifyConfiguration configuration, RequestTelemetry telemetry,
            com.pinpop.extraction.application.port.out.RemoteRunCapacity capacity, String requestId,
            java.time.Clock clock, Duration acquisitionBudget, BooleanSupplier dispatchAllowed, Normalizer normalize) {
        this.http = http;
        this.objectMapper = objectMapper;
        this.tiktok = target;
        this.configuration = configuration;
        this.telemetry = telemetry;
        this.capacity = capacity;
        this.requestId = requestId;
        this.clock = clock;
        this.dispatchAllowed = dispatchAllowed;
        this.normalize = normalize;
        this.diagnostics = null;
        this.binder = null;
        this.target = null;
        this.profile = null;
        this.deadlineNanos = http.deadlineFrom(telemetry.startedNanos(), acquisitionBudget);
    }

    void finishCapacity(boolean terminalAndCleanupConfirmed) {
        if (capacityPermit != null) {
            try {
                if (capacityPermit.dispatchResponseUnknown()) capacityPermit.finish(false);
                else if (!createTransportInvoked || explicitNoncreation) capacityPermit.notCreated();
                else capacityPermit.finish(terminalAndCleanupConfirmed);
            }
            finally { capacityPermit.close(); }
        }
    }

	/** The run this request is responsible for cleaning up, or {@code null} if none exists yet. */
	RunSnapshot currentRun() {
		return this.run;
	}

    boolean runMayExist() {
        return this.run != null || createTransportInvoked && !explicitNoncreation
                || capacityPermit != null && capacityPermit.dispatchResponseUnknown();
    }

    boolean tiktokCostConfirmed() { return this.tiktokCostConfirmed; }

	/**
	 * @param cleanupWhenNoRun the cleanup outcome to publish when no run identifier was ever
	 * obtained; unread once {@link #currentRun()} is non-null, because the cleanup stage then
	 * produces the real outcome. It defaults to the fail-closed unconfirmed outcome so a future
	 * failure path that precedes the run identifier cannot publish an absent cleanup.
	 */
	record Result(
			AcquisitionOutcome outcome,
			SourceDocument document,
			SourcePreviewObservation sourcePreview,
			CleanupOutcome cleanupWhenNoRun,
			Observation tiktokObservation) {

		Result(AcquisitionOutcome outcome, SourceDocument document, SourcePreviewObservation sourcePreview,
				CleanupOutcome cleanupWhenNoRun) {
			this(outcome, document, sourcePreview, cleanupWhenNoRun, null);
		}

		private static Result failure(AcquisitionOutcome outcome) {
			return new Result(
					outcome,
					null,
					null,
					ProviderOutcomes.cleanupFailed(ProviderOutcomes.CLEANUP_UNCONFIRMED));
		}

		private static Result withoutRun(AcquisitionOutcome outcome, CleanupOutcome cleanup) {
			return new Result(outcome, null, null, cleanup);
		}
	}

	Result execute()
			throws IOException, InterruptedException, ResponseTooLargeException,
			ApifyProtocolException {
		Result created = createRun();
		if (created != null) {
			return created;
		}
		Result polled = pollUntilTerminal();
		if (polled != null) {
			return polled;
		}
		if (this.tiktok != null) {
			this.tiktokCostConfirmed = confirmTikTokCost();
			if (!this.tiktokCostConfirmed) return Result.failure(ProviderOutcomes.failed("APIFY_RESULT_SHAPE_INVALID"));
		}
		TerminalMapping terminal = mapTerminalStatus(this.run.status());
		if (!terminal.canReadDataset()) {
			return Result.failure(terminal.outcome());
		}
		return readDataset();
	}

	/** @return the terminating result, or {@code null} when the run was created and is usable */
	private Result createRun()
			throws IOException, InterruptedException, ResponseTooLargeException,
			ApifyProtocolException {
        this.telemetry.createDetail().begin();
        try { return createRunObserved(); }
        catch (IOException | InterruptedException | ResponseTooLargeException | ApifyProtocolException | RuntimeException failure) {
            this.telemetry.createDetail().failed(failure);
            throw failure;
        } finally { this.telemetry.createDetail().freeze(); }
    }

    private Result createRunObserved()
            throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
        try {
            this.capacityPermit = this.capacity.open(this.requestId, java.time.Duration.ofNanos(
                    Math.max(0, this.deadlineNanos-this.http.nowNanos())));
        } catch (InterruptedException notSubmitted) {
            // Capacity acquisition has not reached the provider transport or dispatch CAS.
            throw new JdkApifyHttpTransport.BeforeSubmissionInterruptedException();
        }
        if (this.http.deadlineExpired(this.deadlineNanos) || !this.dispatchAllowed.getAsBoolean())
            return Result.withoutRun(ProviderOutcomes.timedOut(), ProviderOutcomes.cleanupNotApplicable());
		HttpRequest request = this.http
			.request(
					this.tiktok == null ? ApifyProtocol.RUN_CREATE_PATH : TikTokActorProtocol.CREATE_PATH,
					createQuery(),
					this.configuration.credential(),
					this.http.boundedTimeout(this.deadlineNanos, ApifyProtocol.CREATE_TIMEOUT))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofByteArray(
					this.objectMapper.writeValueAsBytes(actorInput())))
			.build();

        if (Thread.currentThread().isInterrupted()) throw new JdkApifyHttpTransport.BeforeSubmissionInterruptedException();
        if (!this.capacityPermit.start()) {
            if (this.capacityPermit.dispatchResponseUnknown()) return Result.failure(ProviderOutcomes.failed("APIFY_RUN_ID_UNKNOWN"));
            if (this.capacityPermit.interruptedBeforeDispatch()) throw new JdkApifyHttpTransport.BeforeSubmissionInterruptedException();
            return Result.withoutRun(ProviderOutcomes.failed("APIFY_RUN_FAILED"), ProviderOutcomes.cleanupNotApplicable());
        }
        // The durable CAS can block. Recheck the original deadline and cancellation after it.
        if (Thread.currentThread().isInterrupted()) throw new JdkApifyHttpTransport.BeforeSubmissionInterruptedException();
        if (this.http.deadlineExpired(this.deadlineNanos) || !this.dispatchAllowed.getAsBoolean())
            return Result.withoutRun(ProviderOutcomes.timedOut(), ProviderOutcomes.cleanupNotApplicable());
        request = HttpRequest.newBuilder(request, (name,value) -> true)
                .timeout(this.http.boundedTimeout(this.deadlineNanos, ApifyProtocol.CREATE_TIMEOUT)).build();
        createTransportInvoked = true;
        BoundedResponse response;
        try {
            this.telemetry.createDetail().requestTimeout(request.timeout().orElse(null));
            response = this.http.send(request, ApifyProtocol.RUN_RESPONSE_CAP_BYTES, ApifyHttp.Operation.CREATE, this.deadlineNanos, this.telemetry.createDetail());
        } catch (JdkApifyHttpTransport.BeforeSubmissionInterruptedException notSubmitted) {
            explicitNoncreation = true;
            throw notSubmitted;
        } finally {
            // The typed transport boundary proves zero submission. Responses and ambiguous
            // failures still count one attempt, without inventing an Actor for a proven nonstart.
            if (!explicitNoncreation) this.telemetry.countRunCreate();
        }
        String observedOutcome = "invalid_response";
        try {
		if (!response.isSuccess()) {
            this.telemetry.createDetail().failure(Failure.HTTP_NON_2XX);
            explicitNoncreation = provesNoncreation(response);
			return Result.withoutRun(
					mapCreateRejection(response.statusCode()), ProviderOutcomes.cleanupNotApplicable());
		}

        JsonNode root;
        try { root = parse(response); }
        catch (ApifyProtocolException invalid) {
            this.telemetry.createDetail().failure(Failure.RESPONSE_JSON_INVALID);
            throw invalid;
        }
        JsonNode data;
        try { data = ApifyJson.requiredObject(root, "data"); }
        catch (ApifyProtocolException invalid) {
            this.telemetry.createDetail().failure(Failure.RESPONSE_DATA_INVALID);
            throw invalid;
        }
		String id;
        try { id = ApifyJson.optionalText(data, "id"); }
        catch (ApifyProtocolException invalid) {
            this.telemetry.createDetail().failure(Failure.RESPONSE_RUN_ID_INVALID);
            throw invalid;
        }
		if (!ApifyProtocol.isValidProviderId(id)) {
            this.telemetry.createDetail().failure(Failure.RESPONSE_RUN_ID_INVALID);
			// The run may well exist, so cleanup is unconfirmed rather than not applicable.
			return Result.withoutRun(
					ProviderOutcomes.failed("APIFY_RUN_ID_UNKNOWN"),
					ProviderOutcomes.cleanupFailed(ProviderOutcomes.CLEANUP_UNCONFIRMED));
		}

        this.telemetry.createDetail().knownId();
		this.run = RunSnapshot.parse(data, id, response.body());
		if (this.tiktok != null) rememberTikTokFinish(data);
        if (!this.run.shapeValid() || !this.run.hasKnownStatus())
            this.telemetry.createDetail().failure(Failure.KNOWN_ID_INVALID_RUN);
		this.telemetry.observeAcquisitionRun(this.run, this.configuration);
		observedOutcome = this.run.shapeValid() && this.run.hasKnownStatus() ? "success" : "invalid_response";
		if (this.tiktok != null && !compatibleTikTokPricing(this.run)) {
			return Result.failure(ProviderOutcomes.failed("APIFY_COST_LIMIT_UNAVAILABLE"));
		}
		return failureOrContinue(RunInvariants.check(this.run, this.configuration, false));
		} finally { response.complete(observedOutcome); }
	}

    private boolean provesNoncreation(BoundedResponse response) {
        // Run Actor documents 404 + record-not-found for an absent requested Actor.
        // https://docs.apify.com/api/v2/actors-runs-post#responses
        // No other non-2xx, malformed body or transport exception proves noncreation.
        if (response.statusCode()!=404) return false;
        try {
            JsonNode body=ApifyJson.parseSingle(NONCREATION_JSON,response.body());
            return body.isObject() && body.size()==1 && body.path("error").isObject()
                    && body.path("error").path("type").isString()
                    && "record-not-found".equals(body.path("error").path("type").stringValue())
                    && body.path("error").path("message").isString();
        } catch (ApifyProtocolException malformed) { return false; }
    }

	/** @return the terminating result, or {@code null} when the run reached a usable terminal state */
	private Result pollUntilTerminal()
			throws IOException, InterruptedException, ResponseTooLargeException,
			ApifyProtocolException {
		if (this.run.isTerminal()) {
			return failureOrContinue(RunInvariants.check(this.run, this.configuration, true));
		}
		for (int poll = 0;
				poll < ApifyProtocol.MAX_ACQUISITION_POLLS && !this.http.deadlineExpired(this.deadlineNanos);
				poll++) {
			HttpRequest request = this.http
				.request(
						ApifyProtocol.RUN_PATH_PREFIX + this.run.id(),
						Map.of("waitForFinish", ApifyProtocol.ACQUISITION_WAIT_FOR_FINISH_SECONDS),
						this.configuration.credential(),
						this.http.boundedTimeout(this.deadlineNanos, ApifyProtocol.CONTROL_TIMEOUT))
				.GET()
				.build();

			this.telemetry.countAcquisitionControl();
			this.acquisitionPolls++;
			BoundedResponse response = this.http.send(request, ApifyProtocol.RUN_RESPONSE_CAP_BYTES, ApifyHttp.Operation.OBSERVE, this.deadlineNanos);
			String observedOutcome = "invalid_response";
			try {
			AcquisitionOutcome rejection = mapControlRejection(response.statusCode());
			if (rejection != null) {
				return Result.failure(rejection);
			}

			JsonNode data = ApifyJson.requiredObject(parse(response), "data");
			var observed = RunSnapshot.parse(data, this.run.id(), response.body());
			if (this.tiktok != null) {
				if (observed.conflictsWithStorageIdsOf(this.run)) {
					return Result.failure(ProviderOutcomes.failed("APIFY_RESULT_SHAPE_INVALID"));
				}
				if (!compatibleTikTokPricing(observed)) {
					return Result.failure(ProviderOutcomes.failed("APIFY_COST_LIMIT_UNAVAILABLE"));
				}
			}
			this.run = observed.withIdentifiersRetainedFrom(this.run);
			if (this.tiktok != null) rememberTikTokFinish(data);
			this.telemetry.observeAcquisitionRun(this.run, this.configuration);

			AcquisitionOutcome invariantFailure =
					RunInvariants.check(this.run, this.configuration, this.run.isTerminal());
			if (invariantFailure != null) {
				return Result.failure(invariantFailure);
			}
			observedOutcome = this.run.shapeValid() && this.run.hasKnownStatus() ? "success" : "invalid_response";
			if (this.run.isTerminal()) {
				return null;
			}
			} finally { response.complete(observedOutcome); }
		}
		return Result.failure(ProviderOutcomes.timedOut());
	}

    private static boolean compatibleTikTokPricing(RunSnapshot observed) {
        return switch (observed.pricingCategory()) {
            case UNAVAILABLE, PAY_PER_EVENT -> true;
            default -> false;
        };
    }

    private void rememberTikTokFinish(JsonNode data) {
        if (!this.run.isTerminal() || !data.path("finishedAt").isString()) return;
        try { this.tiktokFinishedAt = Instant.parse(data.path("finishedAt").stringValue()); }
        catch (DateTimeParseException invalid) { this.tiktokFinishedAt = null; }
    }

    private boolean confirmTikTokCost()
            throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
        if (this.tiktokFinishedAt == null || this.acquisitionPolls >= ApifyProtocol.MAX_ACQUISITION_POLLS
                || this.tiktokFinishedAt.isAfter(this.clock.instant())) return false;
        // The provider documents that its first terminal observation can contain preliminary cost.
        Duration wait = Duration.between(this.clock.instant(), this.tiktokFinishedAt.plusSeconds(10));
        if (wait.isPositive()) {
            if (wait.toNanos() >= this.deadlineNanos - this.http.nowNanos()) return false;
            Thread.sleep(wait);
        }
        if (this.http.deadlineExpired(this.deadlineNanos)) return false;
        var request = this.http.request(ApifyProtocol.RUN_PATH_PREFIX + this.run.id(), Map.of(),
                this.configuration.credential(), this.http.boundedTimeout(this.deadlineNanos, ApifyProtocol.CONTROL_TIMEOUT))
                .GET().build();
        this.telemetry.countAcquisitionControl();
        this.acquisitionPolls++;
        var response = this.http.send(request, ApifyProtocol.RUN_RESPONSE_CAP_BYTES, ApifyHttp.Operation.OBSERVE, this.deadlineNanos);
        boolean accepted = false;
        try {
            if (!response.isSuccess()) return false;
            var data = ApifyJson.requiredObject(parse(response), "data");
            var actual = RunSnapshot.parse(data, this.run.id(), response.body());
            if (actual.conflictsWithStorageIdsOf(this.run) || !actual.requiredStorageIdsValidInSnapshot()
                    || actual.pricingCategory() != PricingCategory.PAY_PER_EVENT)
                return false;
            var observed = actual.withIdentifiersRetainedFrom(this.run);
            if (!observed.isTerminal() || !this.run.status().equals(observed.status())
                    || RunInvariants.check(observed, this.configuration, true) != null)
                return false;
            var originalFinish = this.tiktokFinishedAt;
            this.tiktokFinishedAt = null;
            this.run = observed;
            rememberTikTokFinish(data);
            var cost = observed.usageTotalUsd();
            if (!originalFinish.equals(this.tiktokFinishedAt) || cost == null || cost.signum() < 0
                    || cost.compareTo(this.configuration.maxTotalChargeUsd()) > 0) return false;
            this.telemetry.observeAcquisitionRun(observed, this.configuration);
            accepted = true;
            return true;
        } finally {
            response.complete(accepted ? "success" : "invalid_response");
        }
    }

	private Result readDataset()
			throws IOException, InterruptedException, ResponseTooLargeException,
			ApifyProtocolException {
		if (!ApifyProtocol.isValidProviderId(this.run.defaultDatasetId())) {
			return Result.failure(ProviderOutcomes.failed("APIFY_RESULT_SHAPE_INVALID"));
		}
		// The dataset read is inside the acquisition deadline, not additional to it.
		if (this.http.deadlineExpired(this.deadlineNanos)) {
			return Result.failure(ProviderOutcomes.timedOut());
		}

		HttpRequest request = this.http
			.request(
					ApifyProtocol.DATASET_PATH_PREFIX + this.run.defaultDatasetId()
							+ ApifyProtocol.DATASET_ITEMS_PATH_SUFFIX,
					datasetQuery(),
					this.configuration.credential(),
					this.http.boundedTimeout(this.deadlineNanos, ApifyProtocol.CONTROL_TIMEOUT))
			.GET()
			.build();

		this.telemetry.countDataset();
		BoundedResponse response = this.http.send(request, ApifyProtocol.DATASET_RESPONSE_CAP_BYTES, ApifyHttp.Operation.RESULT_READ, this.deadlineNanos);
		String observedOutcome = "invalid_response";
		try {
		AcquisitionOutcome rejection = mapControlRejection(response.statusCode());
		if (rejection != null) {
			return Result.failure(rejection);
		}

        JsonNode root = parse(response);
        if (this.tiktok != null) {
            Observation observation = TikTokActorProtocol.bind(root, this.tiktok, this.clock.instant(), this.normalize);
            if (observation == null) return Result.failure(ProviderOutcomes.failed("APIFY_RESULT_SHAPE_INVALID"));
            observedOutcome = "success";
            return new Result(ProviderOutcomes.succeeded(), null, null,
                    ProviderOutcomes.cleanupFailed(ProviderOutcomes.CLEANUP_UNCONFIRMED), observation);
        }
		DatasetBinder.Binding binding =
				this.binder.bind(root, this.target, this.run, this.configuration, this.profile);
        capturePrivate(root, binding);
		this.telemetry.observeProviderError(binding.providerError());
		// A dataset read only happens with a known run, so the cleanup stage owns the outcome.
		observedOutcome = binding.outcome().status() == com.pinpop.extraction.application.port.out.AcquisitionStatus.SUCCEEDED ? "success" : "invalid_response";
		return new Result(
				binding.outcome(),
				binding.document(),
				binding.sourcePreview(),
				ProviderOutcomes.cleanupFailed(ProviderOutcomes.CLEANUP_UNCONFIRMED));
		} finally { response.complete(observedOutcome); }
	}

    private void capturePrivate(JsonNode root, DatasetBinder.Binding binding) {
        try {
            if (!this.diagnostics.enabled() || !DatasetBinder.privateCaptureEligible(root, this.profile)) return;
            JsonNode item = root.get(0);
            var known = new java.util.ArrayList<String>();
            java.util.Collections.addAll(known, this.target.normalizedUrl(), this.target.shortcode(),
                    this.requestId, this.configuration.credential(), this.run.id(), this.run.defaultDatasetId(),
                    this.run.defaultKeyValueStoreId(), this.run.defaultRequestQueueId());
            JsonNode caption = item.get("caption");
            if (caption != null && caption.isString()) known.add(caption.stringValue());
            var projection = com.pinpop.extraction.infrastructure.diagnostics.ApifyDiagnosticProjection.project(item, known);
            if (projection != null) this.diagnostics.capture(projection, binding.outcome(), binding.providerError());
        } catch (RuntimeException ignored) {
            // No diagnostics exception, body or identifier can escape to product results or logs.
        }
    }

	private JsonNode parse(BoundedResponse response) throws ApifyProtocolException {
		return ApifyJson.parseSingle(this.objectMapper, response.body());
	}

	private static Result failureOrContinue(AcquisitionOutcome invariantFailure) {
		return invariantFailure == null ? null : Result.failure(invariantFailure);
	}

	private Map<String, String> createQuery() {
		Map<String, String> query = new LinkedHashMap<>();
		query.put("build", this.configuration.providerBuild());
		query.put("timeout", ApifyProtocol.ACTOR_TIMEOUT_SECONDS);
		query.put("waitForFinish", ApifyProtocol.ACQUISITION_WAIT_FOR_FINISH_SECONDS);
		query.put("maxTotalChargeUsd", this.configuration.maxTotalChargeUsdQueryValue());
		query.put("restartOnError", "false");
		return query;
	}

	private Map<String, String> datasetQuery() {
		Map<String, String> query = new LinkedHashMap<>();
		query.put("limit", ApifyProtocol.DATASET_LIMIT);
		query.put("fields", this.tiktok == null
				? String.join(",", ApifyProtocol.datasetFields(this.profile)) : TikTokActorProtocol.DATASET_FIELDS);
		return query;
	}

	/**
	 * The approved Actor input. {@code maxItems} is deliberately absent: it is a pay-per-result
	 * charge option and does not bound result cardinality.
	 */
	private Map<String, Object> actorInput() {
		if (this.tiktok != null) return TikTokActorProtocol.input(this.tiktok);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("directUrls", List.of(providerTargetUrl(this.target)));
		body.put("resultsLimit", ApifyProtocol.RESULTS_LIMIT);
		body.put("resultsType", resultsType(this.target.inputRouteKind()));
		body.put("addParentData", false);
		return body;
	}

	private static String resultsType(InputRouteKind routeKind) {
		return routeKind == InputRouteKind.POST
				? ApifyProtocol.RESULTS_TYPE_POSTS
				: ApifyProtocol.RESULTS_TYPE_REELS;
	}

	/**
	 * Rewrites a {@code /reels/} input to the {@code /reel/} spelling the Actor's input schema
	 * requires. The public normalized URL keeps its original route, and this alias is never used as
	 * evidence of content type.
	 */
	private static String providerTargetUrl(NormalizedInstagramUrl target) {
		if (target.inputRouteKind() != InputRouteKind.REELS) {
			return target.normalizedUrl();
		}
		return "https://" + target.host() + "/reel/" + target.shortcode() + "/";
	}

	private static TerminalMapping mapTerminalStatus(String status) {
		return switch (status) {
			case "SUCCEEDED" -> new TerminalMapping(ProviderOutcomes.succeeded(), true);
			case "FAILED", "ABORTED" ->
					new TerminalMapping(ProviderOutcomes.failed("APIFY_RUN_FAILED"), false);
			default -> new TerminalMapping(ProviderOutcomes.timedOut(), false);
		};
	}

	private static AcquisitionOutcome mapCreateRejection(int statusCode) {
		if (statusCode == 429) {
			return ProviderOutcomes.rateLimited();
		}
		if (statusCode == 400 || statusCode == 422) {
			// The only run option Apify can reject here is the mandatory cost cap.
			return ProviderOutcomes.failed("APIFY_COST_LIMIT_UNAVAILABLE");
		}
		if (statusCode == 404) {
			return ProviderOutcomes.failed("APIFY_BUILD_UNAVAILABLE");
		}
		if (statusCode >= 500) {
			return ProviderOutcomes.upstreamUnavailable();
		}
		return ProviderOutcomes.failed("APIFY_RUN_FAILED");
	}

	/** @return the failure for a rejected control or dataset call, or {@code null} when accepted */
	private static AcquisitionOutcome mapControlRejection(int statusCode) {
		if (statusCode == 429) {
			return ProviderOutcomes.rateLimited();
		}
		if (statusCode >= 500) {
			return ProviderOutcomes.upstreamUnavailable();
		}
		if (statusCode < 200 || statusCode >= 300) {
			return ProviderOutcomes.failed("APIFY_RUN_FAILED");
		}
		return null;
	}

	private record TerminalMapping(AcquisitionOutcome outcome, boolean canReadDataset) {
	}
}
