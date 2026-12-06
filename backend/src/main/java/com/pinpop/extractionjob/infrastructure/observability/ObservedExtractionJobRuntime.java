package com.pinpop.extractionjob.infrastructure.observability;

import com.pinpop.extractionjob.application.port.out.ExtractionPushGateway;
import com.pinpop.extractionjob.infrastructure.observability.ExtractionJobRuntimeObservation.Outcome;
import com.pinpop.extractionjob.infrastructure.observability.ExtractionJobRuntimeObservation.PushOutcome;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/** Observation failures cannot change the original result, exception or broker disposition. */
public final class ObservedExtractionJobRuntime {
	private final ExtractionJobRuntimeObservation observation;
	public ObservedExtractionJobRuntime(ExtractionJobRuntimeObservation observation) {
		this.observation = Objects.requireNonNull(observation);
	}

	public <T> T run(Supplier<T> action, Function<T, Outcome> disposition) {
		long start = System.nanoTime();
		T result;
		try { result = action.get(); }
		catch (RuntimeException | Error failure) {
			observe(() -> this.observation.processed(Outcome.EXCEPTION, System.nanoTime() - start));
			throw failure;
		}
		observe(() -> this.observation.processed(disposition.apply(result), System.nanoTime() - start));
		return result;
	}

	public void maintain(Runnable action) {
		action.run();
		observe(this.observation::cleanupSucceeded);
	}

	public ExtractionPushGateway push(ExtractionPushGateway delegate) {
		return request -> {
			ExtractionPushGateway.Response result;
			try { result = delegate.send(request); }
			catch (RuntimeException | Error failure) {
				observe(() -> this.observation.pushed(PushOutcome.TRANSPORT_UNKNOWN));
				throw failure;
			}
			observe(() -> this.observation.pushed(classify(result)));
			return result;
		};
	}

	private static PushOutcome classify(ExtractionPushGateway.Response response) {
		int status = response.status();
		if (status == 200) return PushOutcome.ACCEPTED;
		if (status == 403) return PushOutcome.CREDENTIAL_REJECTED;
		if (status == 410 || status == 400 && ("BadDeviceToken".equals(response.reason())
				|| "DeviceTokenNotForTopic".equals(response.reason()))) return PushOutcome.DEVICE_INVALID;
		if (status == 429) return PushOutcome.RATE_LIMITED;
		if (status >= 500 && status <= 599) return PushOutcome.SERVER_ERROR;
		return PushOutcome.OTHER_REJECTED;
	}

	private static void observe(Runnable action) {
		try { action.run(); }
		catch (RuntimeException ignored) { /* No private diagnostic output or business side effects. */ }
	}
}
