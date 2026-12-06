package com.pinpop.savedplacecard.application.port.out.query;

import java.util.UUID;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.*;

/** Own-feature request-local reports; cross-feature translation is bootstrap-only. */
public final class SavedPlaceCardDiagnosticContext {
	private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
	private static SavedPlaceCardDiagnosticPort current() {
		var frame = CURRENT.get(); return frame == null ? null : frame.sink;
	}
	private SavedPlaceCardDiagnosticContext() { }
	public static Scope open(SavedPlaceCardDiagnosticPort sink) { return new Scope(sink); }
	public static void job(UUID alreadyReadJob) {
		try { var sink = current(); if (sink != null) sink.job(alreadyReadJob); }
		catch (RuntimeException unavailable) { gap(); }
	}
	public static void report(Boundary branch, Outcome outcome, Reason reason, Field field,
			int inputs, int outputs, int bytes, boolean present) {
		try {
			var sink = current();
			if (sink != null) sink.record(new Event(branch, outcome, reason, field, inputs, outputs, bytes, present));
		}
		catch (RuntimeException unavailable) { gap(); }
	}
	private static void gap() {
		try {
			var sink = current();
			if (sink != null) sink.record(new Event(Boundary.DIAGNOSTIC_GAP, Outcome.GAP, Reason.INVALID_DIAGNOSTIC, Field.NONE, 0, 0, 0, false));
		}
		catch (RuntimeException unavailable) { /* No available sink: observation UNKNOWN, never COMPLETE. */ }
	}
	public static void report(Boundary branch, Outcome outcome, Reason reason) {
		report(branch, outcome, reason, Field.NONE, 0, 0, 0, false);
	}








	public static Field field(String storedLiteral) {
		return switch (storedLiteral == null ? "" : storedLiteral) {
			case "MENU" -> Field.MENU; case "PRICE" -> Field.PRICE; case "PARKING" -> Field.PARKING;
			case "BUSINESS_HOURS" -> Field.BUSINESS_HOURS; case "FEATURE_REVIEW" -> Field.FEATURE_REVIEW;
			default -> {
				report(Boundary.FIELD_PROJECT, Outcome.GAP, Reason.UNKNOWN_FIELD);
				yield Field.NONE;
			}
		};
	}
	public static final class Scope implements AutoCloseable {
		private final SavedPlaceCardDiagnosticPort sink;
		private final Scope previous;
		private final Thread owner = Thread.currentThread();
		private boolean closed;
		private Scope(SavedPlaceCardDiagnosticPort sink) {
			this.sink = sink; this.previous = CURRENT.get(); CURRENT.set(this);
		}
		public boolean closeCurrent() {
			if (closed || owner != Thread.currentThread() || CURRENT.get() != this) return false;
			closed = true;
			if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
			return true;
		}
		public void close() { closeCurrent(); }
	}
}
