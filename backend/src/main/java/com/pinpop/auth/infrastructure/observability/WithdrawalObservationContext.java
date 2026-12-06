package com.pinpop.auth.infrastructure.observability;

import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;

/** Request-local day-0 channel context; it never carries an identity or credential. */
public final class WithdrawalObservationContext {

	private final ThreadLocal<Entry> current = new ThreadLocal<>();

	public Scope open(Channel channel) {
		Entry previous = this.current.get();
		Entry entry = new Entry(channel);
		this.current.set(entry);
		return new Scope(previous);
	}

	public Entry current() {
		return this.current.get();
	}

	public final class Scope implements AutoCloseable {

		private final Entry previous;

		private boolean closed;

		private Scope(Entry previous) {
			this.previous = previous;
		}

		@Override
		public void close() {
			if (this.closed) {
				return;
			}
			this.closed = true;
			if (this.previous == null) {
				current.remove();
			}
			else {
				current.set(this.previous);
			}
		}
	}

	public static final class Entry {

		private final Channel channel;

		private boolean providerObserved;

		private Entry(Channel channel) {
			this.channel = channel;
		}

		public Channel channel() {
			return this.channel;
		}

		public boolean providerObserved() {
			return this.providerObserved;
		}

		public void markProviderObserved() {
			this.providerObserved = true;
		}
	}
}
