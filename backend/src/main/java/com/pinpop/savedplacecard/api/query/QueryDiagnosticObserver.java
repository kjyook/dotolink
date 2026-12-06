package com.pinpop.savedplacecard.api.query;

/** JDK-only HTTP seam; bootstrap owns the request context and feature translation. */
public interface QueryDiagnosticObserver {
	Scope open();
	void event(Boundary boundary, Result result, int bytes);




	enum Boundary { OWNER, USE_CASE, REQUEST_DECODE, SELECTOR, PROJECTION, QUERY_RETURN }
	enum Result { PASSED, NO_JOB, LEGACY, MAP_FIRST, INVALID, OVERSIZE, RETURNED, UNEXPECTED, UNAVAILABLE }
	interface Scope extends AutoCloseable { @Override void close(); }
	QueryDiagnosticObserver NONE = new QueryDiagnosticObserver() {
		public Scope open() { return () -> {}; }
		public void event(Boundary boundary, Result result, int bytes) { }
	};
	static QueryDiagnosticObserver safe(QueryDiagnosticObserver observer) {
		QueryDiagnosticObserver delegate = observer == null ? NONE : observer;
		return new QueryDiagnosticObserver() {
			public Scope open() {
				try {
					Scope scope = delegate.open();
					var context = QueryDiagnosticContext.open(this);
					return () -> { if (context.closeCurrent() ){ try { if (scope != null) scope.close(); } catch (RuntimeException unavailable) { } } };
				}
				catch (RuntimeException unavailable) { return () -> {}; }
			}
			public void event(Boundary boundary, Result result, int bytes) {
				try { delegate.event(boundary, result, bytes); } catch (RuntimeException unavailable) { }
			}

		};
	}
}
