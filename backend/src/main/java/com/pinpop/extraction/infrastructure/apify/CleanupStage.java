package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.util.Map;

import com.pinpop.extraction.infrastructure.apify.ApifyConfiguration;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.CleanupTarget;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Cleanup for one request: confirm the run is terminal, then delete its three default storages and
 * the finished run record.
 *
 * <p>This stage runs even when the client has already disconnected or cancelled, so it never
 * propagates a failure outward — every call is best-effort inside a single bounded deadline. It
 * does, however, remember whether it swallowed a cancellation, so the caller can restore the
 * thread's interrupt status once the deletions are done.
 *
 * <p>Nothing here is promoted to success optimistically: an unconfirmed terminal state keeps
 * cleanup failed because a still-active Actor can recreate storages after they are deleted.
 */
final class CleanupStage {

	private final ApifyHttp http;
	private final ObjectMapper objectMapper;
	private final ApifyConfiguration configuration;
	private final RequestTelemetry telemetry;
	private final boolean requireStableStorageIdentity;

	private long deadlineNanos;
	private boolean interruptObserved;
	private boolean storageIdentityConflict;

	CleanupStage(
			ApifyHttp http,
			ObjectMapper objectMapper,
			ApifyConfiguration configuration,
			RequestTelemetry telemetry) {
		this(http, objectMapper, configuration, telemetry, false);
	}

	CleanupStage(
			ApifyHttp http,
			ObjectMapper objectMapper,
			ApifyConfiguration configuration,
			RequestTelemetry telemetry,
			boolean requireStableStorageIdentity) {
		this.http = http;
		this.objectMapper = objectMapper;
		this.configuration = configuration;
		this.telemetry = telemetry;
		this.requireStableStorageIdentity = requireStableStorageIdentity;
	}

	/**
	 * @param interrupted whether a cancellation was swallowed so that cleanup could finish; the
	 * caller must restore the thread's interrupt status when this is set
	 */
	record Result(CleanupOutcome outcome, RunSnapshot latestRun, boolean interrupted) {
	}

	Result execute(RunSnapshot initial) {
		return execute(initial, ApifyProtocol.CLEANUP_DEADLINE);
	}

	Result execute(RunSnapshot initial, java.time.Duration budget) {
		this.deadlineNanos =
				this.http.deadlineFrom(this.http.nowNanos(), budget);

		// Cleanup deliberately does not consult shapeValid(). A snapshot only carries facts when the
		// payload identified itself as this run, so a shape defect elsewhere in an attributed
		// response does not make its own terminal status or storage identifiers somebody else's.
		// The identity check in RunSnapshot.parse is what keeps that true; weakening it back into
		// partial adoption would silently make this trust wrong again.
		RunSnapshot latest = confirmTerminal(initial);
		boolean terminalConfirmed = latest.isTerminal();
		this.telemetry.recordCleanupTarget(
				CleanupTarget.TERMINAL_CONFIRMATION,
				terminalConfirmed,
				this.telemetry.cleanupControlCalls());

		// A terminal snapshot missing its identifiers is a malformed response: previously seen
		// identifiers are still deleted, but they cannot make cleanup succeed.
		boolean identifiersValid = latest.requiredStorageIdsValidInSnapshot();
		boolean storagesDeleted = (terminalConfirmed || !this.requireStableStorageIdentity) && deleteStorages(latest);

		if (!terminalConfirmed) {
			this.telemetry.recordCleanupTarget(CleanupTarget.RUN, false, 0);
			return result(
					ProviderOutcomes.cleanupFailed(ProviderOutcomes.CLEANUP_UNCONFIRMED), latest);
		}

		boolean runDeleted = deleteTarget(
				ApifyProtocol.RUN_PATH_PREFIX + latest.id(), CleanupTarget.RUN);
		if (identifiersValid && storagesDeleted && runDeleted && !this.storageIdentityConflict) {
			return result(ProviderOutcomes.cleanupSucceeded(), latest);
		}
		return result(ProviderOutcomes.cleanupFailed(ProviderOutcomes.CLEANUP_FAILED), latest);
	}

	private Result result(CleanupOutcome outcome, RunSnapshot latest) {
		return new Result(outcome, latest, this.interruptObserved);
	}

	/** Aborts a still-running run, then polls a bounded number of times for a terminal status. */
	private RunSnapshot confirmTerminal(RunSnapshot initial) {
		RunSnapshot latest = initial;
		if (latest.isTerminal()) {
			return latest;
		}
		latest = abort(latest);
		for (int poll = 0;
				!latest.isTerminal() && poll < ApifyProtocol.MAX_CLEANUP_POLLS
						&& !this.http.deadlineExpired(this.deadlineNanos);
				poll++) {
			latest = poll(latest);
		}
		return latest;
	}

	private RunSnapshot abort(RunSnapshot current) {
		if (this.http.deadlineExpired(this.deadlineNanos)) {
			return current;
		}
		HttpRequest.Builder request = controlRequest(
				ApifyProtocol.RUN_PATH_PREFIX + current.id() + ApifyProtocol.ABORT_PATH_SUFFIX,
				Map.of("gracefully", "false"));
		return sendControl(current, request.POST(HttpRequest.BodyPublishers.noBody()).build());
	}

	private RunSnapshot poll(RunSnapshot current) {
		HttpRequest.Builder request = controlRequest(
				ApifyProtocol.RUN_PATH_PREFIX + current.id(),
				Map.of("waitForFinish", ApifyProtocol.CLEANUP_WAIT_FOR_FINISH_SECONDS));
		return sendControl(current, request.GET().build());
	}

	private HttpRequest.Builder controlRequest(String path, Map<String, String> query) {
		return this.http.request(
				path,
				query,
				this.configuration.credential(),
				this.http.boundedTimeout(this.deadlineNanos, ApifyProtocol.CLEANUP_CALL_TIMEOUT));
	}

	/** @return the refreshed snapshot, or the current one when the call did not yield a usable run */
	private RunSnapshot sendControl(RunSnapshot current, HttpRequest request) {
		try {
			this.telemetry.countCleanupControl();
			BoundedResponse response = this.http.send(request, ApifyProtocol.RUN_RESPONSE_CAP_BYTES, ApifyHttp.Operation.CLEANUP_CONTROL, this.deadlineNanos, this.telemetry.cleanupObserver(false));
			String observedOutcome = "invalid_response";
			try {
			if (!response.isSuccess()) {
				return current;
			}
			JsonNode data = ApifyJson.requiredObject(
					ApifyJson.parseSingle(this.objectMapper, response.body()), "data");
			RunSnapshot observed = RunSnapshot.parse(data, current.id(), response.body());
			if (this.requireStableStorageIdentity && observed.conflictsWithStorageIdsOf(current)) {
				this.storageIdentityConflict = true;
				return current;
			}
			RunSnapshot latest = observed.withIdentifiersRetainedFrom(current);
			this.telemetry.observeCleanupRun(latest, this.configuration);
			observedOutcome = latest.shapeValid() && latest.hasKnownStatus() ? "success" : "invalid_response";
			return latest;
			} finally { response.complete(observedOutcome); }
		}
		catch (IOException | ResponseTooLargeException | ApifyProtocolException exception) {
			return current;
		}
		catch (InterruptedException exception) {
			this.interruptObserved = true;
			return current;
		}
		finally {
			absorbInterrupt();
		}
	}

	/** All three storage deletes are attempted even after one fails, so none is silently skipped. */
	private boolean deleteStorages(RunSnapshot latest) {
		boolean datasetDeleted = deleteKnownStorage(
				ApifyProtocol.DATASET_PATH_PREFIX, latest.defaultDatasetId(), CleanupTarget.DATASET);
		boolean keyValueStoreDeleted = deleteKnownStorage(
				ApifyProtocol.KEY_VALUE_STORE_PATH_PREFIX,
				latest.defaultKeyValueStoreId(),
				CleanupTarget.KEY_VALUE_STORE);
		boolean requestQueueDeleted = deleteKnownStorage(
				ApifyProtocol.REQUEST_QUEUE_PATH_PREFIX,
				latest.defaultRequestQueueId(),
				CleanupTarget.REQUEST_QUEUE);
		return datasetDeleted && keyValueStoreDeleted && requestQueueDeleted;
	}

	private boolean deleteKnownStorage(String pathPrefix, String id, CleanupTarget target) {
		if (!ApifyProtocol.isValidProviderId(id)) {
			// An unusable identifier must never be concatenated into an outbound path.
			this.telemetry.recordCleanupTarget(target, false, 0);
			return false;
		}
		return deleteTarget(pathPrefix + id, target);
	}

	/**
	 * Deletes one target with the single approved retry. HTTP 204, or an authenticated 404
	 * {@code record-not-found} for the exact run-derived target, counts as deleted.
	 */
	private boolean deleteTarget(String path, CleanupTarget target) {
		int callsBefore = this.telemetry.cleanupDeleteCalls();
		for (int attempt = 0; attempt < ApifyProtocol.MAX_DELETE_ATTEMPTS; attempt++) {
			if (this.http.deadlineExpired(this.deadlineNanos)) {
				break;
			}
			if (attemptDelete(path)) {
				this.telemetry.recordCleanupTarget(
						target, true, this.telemetry.cleanupDeleteCalls() - callsBefore);
				return true;
			}
		}
		this.telemetry.recordCleanupTarget(
				target, false, this.telemetry.cleanupDeleteCalls() - callsBefore);
		return false;
	}

	private boolean attemptDelete(String path) {
		try {
			HttpRequest request = this.http
				.request(
						path,
						Map.of(),
						this.configuration.credential(),
						this.http.boundedTimeout(this.deadlineNanos, ApifyProtocol.CLEANUP_CALL_TIMEOUT))
				.DELETE()
				.build();
			this.telemetry.countCleanupDelete();
			BoundedResponse response = this.http.send(request, ApifyProtocol.RUN_RESPONSE_CAP_BYTES, ApifyHttp.Operation.CLEANUP_DELETE, this.deadlineNanos, this.telemetry.cleanupObserver(true));
			try { return response.statusCode() == 204 || isAuthenticatedRecordNotFound(response); }
			finally { response.complete(response.statusCode() == 204 ? "success" : "invalid_response"); }
		}
		catch (IOException | ResponseTooLargeException | ApifyProtocolException exception) {
			return false;
		}
		catch (InterruptedException exception) {
			this.interruptObserved = true;
			return false;
		}
		finally {
			absorbInterrupt();
		}
	}

	private boolean isAuthenticatedRecordNotFound(BoundedResponse response)
			throws ApifyProtocolException {
		if (response.statusCode() != 404) {
			return false;
		}
		JsonNode root = ApifyJson.parseSingle(this.objectMapper, response.body());
		JsonNode error = root.get("error");
		return error != null && error.isObject()
				&& "record-not-found".equals(ApifyJson.optionalText(error, "type"));
	}

	/**
	 * Clears any pending interrupt so the remaining bounded cleanup calls can still run, recording
	 * it so the caller can restore the cancellation afterwards.
	 */
	private void absorbInterrupt() {
		if (Thread.interrupted()) {
			this.interruptObserved = true;
		}
	}
}
