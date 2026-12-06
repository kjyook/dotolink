package com.pinpop.extraction.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;

class BoundedRequestBodyReaderTest {

	private final BoundedRequestBodyReader reader = new BoundedRequestBodyReader();

	@Test
	void rejectsDeclaredLengthBeforeReadingTheBody() {
		AtomicReadInputStream input = new AtomicReadInputStream();
		assertThat(this.reader.read(input, 4_097, 4_096))
				.isInstanceOf(BoundedRequestBodyReader.TooLarge.class);
		assertThat(input.readCalls).isZero();
	}

	@Test
	void rejectsChunkedStreamingOverflowAtCapPlusOne() {
		byte[] bytes = new byte[4_097];
		assertThat(this.reader.read(new ByteArrayInputStream(bytes), -1, 4_096))
				.isInstanceOf(BoundedRequestBodyReader.TooLarge.class);
	}

	@Test
	void acceptsExactlyTheCurrentCap() {
		byte[] bytes = new byte[4_096];
		BoundedRequestBodyReader.Result result =
				this.reader.read(new ByteArrayInputStream(bytes), bytes.length, 4_096);
		assertThat(result).isInstanceOf(BoundedRequestBodyReader.Accepted.class);
		assertThat(((BoundedRequestBodyReader.Accepted) result).bytes()).hasSize(4_096);
	}

	@Test
	void disconnectWhileReadingBecomesUnreadableInsteadOfAnExceptionEcho() {
		InputStream disconnected = new InputStream() {
			@Override
			public int read() throws IOException {
				throw new IOException("raw URL and connection details must not escape");
			}
		};
		assertThat(this.reader.read(disconnected, -1, 4_096))
				.isInstanceOf(BoundedRequestBodyReader.Unreadable.class);
	}

	@Test
	void stalledBodyIsCanceledAtTheRemainingRequestDeadline() {
		CountDownLatch neverReleased = new CountDownLatch(1);
		InputStream stalled = new InputStream() {
			@Override
			public int read() throws IOException {
				try {
					neverReleased.await();
					return -1;
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					throw new IOException("request body read canceled", exception);
				}
			}
		};

		assertThat(this.reader.read(stalled, -1, 4_096, Duration.ofMillis(20)))
				.isInstanceOf(BoundedRequestBodyReader.TimedOut.class);
	}

	private static final class AtomicReadInputStream extends InputStream {

		private int readCalls;

		@Override
		public int read() {
			this.readCalls++;
			return -1;
		}
	}
}
