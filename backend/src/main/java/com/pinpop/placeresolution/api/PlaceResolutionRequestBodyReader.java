package com.pinpop.placeresolution.api;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Reads at most {@code cap + 1} bytes so chunked and declared bodies share one hard limit. */
public final class PlaceResolutionRequestBodyReader {

	sealed interface Result permits Accepted, TooLarge, TimedOut, Unreadable {
	}

	record Accepted(byte[] bytes) implements Result {

		Accepted {
			bytes = bytes.clone();
		}

		@Override
		public byte[] bytes() {
			return this.bytes.clone();
		}
	}

	record TooLarge() implements Result {
	}

	record TimedOut() implements Result {
	}

	record Unreadable() implements Result {
	}

	Result read(InputStream input, long declaredLength, int capBytes) {
		return readBlocking(input, declaredLength, capBytes);
	}

	Result read(
			InputStream input,
			long declaredLength,
			int capBytes,
			Duration remainingRequestBudget) {
		if (input == null || capBytes < 1) {
			throw new IllegalArgumentException("input and a positive cap are required");
		}
		if (declaredLength > capBytes) {
			return new TooLarge();
		}
		if (remainingRequestBudget == null
				|| remainingRequestBudget.isZero()
				|| remainingRequestBudget.isNegative()) {
			return new TimedOut();
		}

		FutureTask<Result> readTask =
				new FutureTask<>(() -> readBlocking(input, declaredLength, capBytes));
		Thread.ofVirtual()
			.name("pinpop-place-resolution-request-body")
			.start(readTask);
		try {
			return readTask.get(
					remainingRequestBudget.toNanos(), TimeUnit.NANOSECONDS);
		}
		catch (TimeoutException exception) {
			readTask.cancel(true);
			return new TimedOut();
		}
		catch (InterruptedException exception) {
			readTask.cancel(true);
			Thread.currentThread().interrupt();
			return new TimedOut();
		}
		catch (ExecutionException exception) {
			return new Unreadable();
		}
	}

	private static Result readBlocking(InputStream input, long declaredLength, int capBytes) {
		if (input == null || capBytes < 1) {
			throw new IllegalArgumentException("input and a positive cap are required");
		}
		if (declaredLength > capBytes) {
			return new TooLarge();
		}
		try {
			byte[] bytes = input.readNBytes(capBytes + 1);
			return bytes.length > capBytes ? new TooLarge() : new Accepted(bytes);
		}
		catch (IOException exception) {
			return new Unreadable();
		}
	}
}
