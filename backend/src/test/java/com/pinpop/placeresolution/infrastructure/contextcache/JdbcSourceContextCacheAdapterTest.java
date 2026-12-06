package com.pinpop.placeresolution.infrastructure.contextcache;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite;
import com.pinpop.placeresolution.infrastructure.context.SourceContextCanonicalizer;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV2;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.AbstractDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class JdbcSourceContextCacheAdapterTest {

	private static final String[] FORBIDDEN = {
		"https://www.instagram.com/p/R7CacheCode99/", "R7CacheCode99",
		"R7_CACHE_FORBIDDEN_CAPTION", "R7_CACHE_FORBIDDEN_EVIDENCE",
		"R7_CACHE_FORBIDDEN_QUERY", "R7_CACHE_FORBIDDEN_PLACE",
		"R7_CACHE_FORBIDDEN_PROMPT", "R7_CACHE_FORBIDDEN_SCHEMA",
		"R7_CACHE_FORBIDDEN_PROVIDER_BODY", "R7_CACHE_FORBIDDEN_PROVIDER_MESSAGE",
		"R7_CACHE_FORBIDDEN_PROVIDER_ID", "R7_CACHE_FORBIDDEN_CREDENTIAL",
		"R7_CACHE_FORBIDDEN_PROOF", "R7_CACHE_FORBIDDEN_PRINCIPAL",
		"R7_CACHE_FORBIDDEN_CANONICAL_JSON", "R7_CACHE_FORBIDDEN_DIGEST",
		"R7_CACHE_FORBIDDEN_STACK", "LOCAL_PIPELINE_DIAGNOSTIC"
	};

	@Test
	void lookupAndFillEmitOneClosedSafeEventForMissWinnerHitAndExistingWinner() {
		String caption = "R7_CACHE_FORBIDDEN_PLACE R7_CACHE_FORBIDDEN_CAPTION";
		SourceContextSnapshot snapshot = snapshot("R7_CACHE_FORBIDDEN_PLACE", 0);
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		SourceContextCacheWrite write = write(caption, snapshot, digests);
		Stored stored = stored(write);
		List<String> missSteps = new ArrayList<>();
		List<String> wonSteps = new ArrayList<>();
		List<String> hitSteps = new ArrayList<>();
		List<String> lostSteps = new ArrayList<>();

		try (CapturedCacheLogs logs = new CapturedCacheLogs();
				JdbcSourceContextCacheAdapter miss = new JdbcSourceContextCacheAdapter(
						dataSource(connection(null, false, missSteps), missSteps));
				JdbcSourceContextCacheAdapter won = new JdbcSourceContextCacheAdapter(
						dataSource(connection(stored, true, wonSteps), wonSteps));
				JdbcSourceContextCacheAdapter hit = new JdbcSourceContextCacheAdapter(
						dataSource(connection(stored, false, hitSteps), hitSteps));
				JdbcSourceContextCacheAdapter lost = new JdbcSourceContextCacheAdapter(
						dataSource(connection(stored, false, lostSteps), lostSteps))) {
			assertThat(miss.find(write.key(), caption, 750))
					.isEqualTo(new SourceContextCacheResult.NotFound());
			assertThat(((SourceContextCacheResult.Found) won.insertOrRead(write, 750)).origin())
					.isEqualTo(SourceContextCacheResult.Origin.MISS_WON);
			assertThat(((SourceContextCacheResult.Found) hit.find(write.key(), caption, 750)).origin())
					.isEqualTo(SourceContextCacheResult.Origin.HIT);
			assertThat(((SourceContextCacheResult.Found) lost.insertOrRead(write, 750)).origin())
					.isEqualTo(SourceContextCacheResult.Origin.MISS_LOST);

			assertThat(logs.messages()).containsExactly(
					"pipeline stage=CACHE_LOOKUP event=OBSERVED outcome=INELIGIBLE reason=NONE diagnostic=NONE",
					"pipeline stage=CACHE_FILL event=OBSERVED outcome=MISS_WON reason=NONE diagnostic=NONE",
					"pipeline stage=CACHE_LOOKUP event=OBSERVED outcome=HIT reason=NONE diagnostic=NONE",
					"pipeline stage=CACHE_FILL event=OBSERVED outcome=MISS_LOST reason=NONE diagnostic=NONE");
			logs.assertSafe();
		}
		assertThat(missSteps).containsExactly(
				"CONNECTION", "SETTINGS", "SELECT_PARENT", "COMMIT", "CLOSE");
		assertThat(wonSteps).containsExactly(
				"CONNECTION", "SETTINGS", "INSERT_PARENT", "INSERT_CHILDREN",
				"SELECT_PARENT", "SELECT_CHILDREN", "COMMIT", "CLOSE");
		assertThat(hitSteps).containsExactly(
				"CONNECTION", "SETTINGS", "SELECT_PARENT", "SELECT_CHILDREN",
				"COMMIT", "CLOSE");
		assertThat(lostSteps).containsExactly(
				"CONNECTION", "SETTINGS", "INSERT_PARENT", "SELECT_PARENT",
				"SELECT_CHILDREN", "COMMIT", "CLOSE");
	}

	@Test
	void forgedCaptionSnapshotAndEveryDigestOrJsonMismatchUseZeroConnectionsAndSql() {
		SourceContextSnapshot snapshot = snapshot("카페", 0);
		SourceContextDigests digests = new SourceContextCanonicalizer().digests("카페", snapshot);
		List<SourceContextCacheWrite> forged = List.of(
				write("다른 캡션", snapshot, digests),
				write("카페", snapshot("다른", 0), digests),
				write("카페", snapshot("카페", 10), digests),
				write("카페", snapshot, new SourceContextDigests(new byte[32],
						digests.extractionContractSha256(), digests.extractionOutputSha256(), digests.canonicalOutputJson())),
				write("카페", snapshot, new SourceContextDigests(digests.sourceContentSha256(),
						new byte[32], digests.extractionOutputSha256(), digests.canonicalOutputJson())),
				write("카페", snapshot, new SourceContextDigests(digests.sourceContentSha256(),
						digests.extractionContractSha256(), new byte[32], digests.canonicalOutputJson())),
				write("카페", snapshot, new SourceContextDigests(digests.sourceContentSha256(),
						digests.extractionContractSha256(), digests.extractionOutputSha256(), " " + digests.canonicalOutputJson())));
		RejectingDataSource dataSource = new RejectingDataSource("08006");
		try (CapturedCacheLogs logs = new CapturedCacheLogs();
				JdbcSourceContextCacheAdapter cache = new JdbcSourceContextCacheAdapter(dataSource)) {
			for (SourceContextCacheWrite write : forged) {
				assertThat(cache.insertOrRead(write, 750)).isEqualTo(new SourceContextCacheResult.Failed(
						SourceContextCacheResult.Reason.INTEGRITY_FAILURE));
				assertThat(dataSource.connections).hasValue(0);
			}
			assertThat(cache.insertOrRead(forged.getFirst(), 0)).isEqualTo(new SourceContextCacheResult.Failed(
					SourceContextCacheResult.Reason.TIMED_OUT));
			assertThat(dataSource.connections).hasValue(0);
			assertThat(cache.insertOrRead(write("카페", snapshot, digests), 750))
					.isEqualTo(new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.UNAVAILABLE));
			assertThat(dataSource.connections).hasValue(1);
			assertThat(logs.messages()).hasSize(9);
			assertThat(logs.messages().subList(0, 7)).allSatisfy(message -> assertThat(message)
					.isEqualTo("pipeline stage=CACHE_INTEGRITY event=OBSERVED outcome=INELIGIBLE "
							+ "reason=INTEGRITY_FAILURE diagnostic=PRE_SQL_INTEGRITY"));
			assertThat(logs.messages().get(7)).isEqualTo(
					"pipeline stage=CACHE_FILL event=OBSERVED outcome=INELIGIBLE "
							+ "reason=TIMED_OUT diagnostic=BUDGET_EXHAUSTED");
			assertThat(logs.messages().get(8)).isEqualTo(
					"pipeline stage=CACHE_FILL event=OBSERVED outcome=INELIGIBLE "
							+ "reason=UNAVAILABLE diagnostic=SQL_UNAVAILABLE");
			logs.assertSafe();
		}
	}

	@Test
	void storedIntegrityAndSqlTimeoutHaveDistinctClosedDiagnostics() {
		String caption = "R7_CACHE_FORBIDDEN_PLACE R7_CACHE_FORBIDDEN_CAPTION";
		SourceContextSnapshot snapshot = snapshot("R7_CACHE_FORBIDDEN_PLACE", 0);
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		SourceContextCacheWrite write = write(caption, snapshot, digests);
		Stored stored = stored(write);
		SourceContextCacheKey wrongKey = new SourceContextCacheKey(
				new byte[32], digests.extractionContractSha256());

		try (CapturedCacheLogs logs = new CapturedCacheLogs();
				JdbcSourceContextCacheAdapter corrupt = new JdbcSourceContextCacheAdapter(
						dataSource(connection(stored, false, new ArrayList<>()), new ArrayList<>()));
				JdbcSourceContextCacheAdapter timedOut = new JdbcSourceContextCacheAdapter(
						new RejectingDataSource("57014"))) {
			assertThat(corrupt.find(wrongKey, caption, 750)).isEqualTo(
					new SourceContextCacheResult.Failed(
							SourceContextCacheResult.Reason.INTEGRITY_FAILURE));
			assertThat(timedOut.find(write.key(), caption, 750)).isEqualTo(
					new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.TIMED_OUT));
			assertThat(logs.messages()).containsExactly(
					"pipeline stage=CACHE_INTEGRITY event=OBSERVED outcome=INELIGIBLE "
							+ "reason=INTEGRITY_FAILURE diagnostic=STORED_INTEGRITY",
					"pipeline stage=CACHE_LOOKUP event=OBSERVED outcome=INELIGIBLE "
							+ "reason=TIMED_OUT diagnostic=SQL_TIMEOUT");
			logs.assertSafe();
		}
	}

	@Test
	void loggerFailureDoesNotChangeResultConnectionSqlOrCleanupOrder() {
		String caption = "R7_CACHE_FORBIDDEN_PLACE R7_CACHE_FORBIDDEN_CAPTION";
		SourceContextSnapshot snapshot = snapshot("R7_CACHE_FORBIDDEN_PLACE", 0);
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		SourceContextCacheWrite write = write(caption, snapshot, digests);
		Stored stored = stored(write);
		List<String> steps = new ArrayList<>();
		org.slf4j.Logger throwingLogger = proxy(org.slf4j.Logger.class, (proxy, method, arguments) -> {
			if ("info".equals(method.getName())) {
				throw new IllegalStateException("R7_CACHE_FORBIDDEN_STACK");
			}
			return defaultValue(method.getReturnType());
		});

		try (JdbcSourceContextCacheAdapter cache = new JdbcSourceContextCacheAdapter(
				dataSource(connection(stored, true, steps), steps), throwingLogger)) {
			assertThat(((SourceContextCacheResult.Found) cache.insertOrRead(write, 750)).origin())
					.isEqualTo(SourceContextCacheResult.Origin.MISS_WON);
		}
		assertThat(steps).containsExactly(
				"CONNECTION", "SETTINGS", "INSERT_PARENT", "INSERT_CHILDREN",
				"SELECT_PARENT", "SELECT_CHILDREN", "COMMIT", "CLOSE");
	}

	@Test
	void uncheckedRuntimeKeepsLookupOrFillStageWithoutSynthesizingIntegrity() {
		String caption = "R7_CACHE_FORBIDDEN_PLACE R7_CACHE_FORBIDDEN_CAPTION";
		SourceContextSnapshot snapshot = snapshot("R7_CACHE_FORBIDDEN_PLACE", 0);
		SourceContextDigests digests = new SourceContextCanonicalizer().digests(caption, snapshot);
		SourceContextCacheWrite write = write(caption, snapshot, digests);
		Stored stored = stored(write);
		List<String> lookupSteps = new ArrayList<>();
		List<String> fillSteps = new ArrayList<>();

		try (CapturedCacheLogs logs = new CapturedCacheLogs();
				JdbcSourceContextCacheAdapter lookup = new JdbcSourceContextCacheAdapter(
						dataSource(connection(null, false, lookupSteps,
								RuntimeFailure.CONFIGURE), lookupSteps));
				JdbcSourceContextCacheAdapter fill = new JdbcSourceContextCacheAdapter(
						dataSource(connection(stored, true, fillSteps,
								RuntimeFailure.COMMIT), fillSteps))) {
			assertThat(lookup.find(write.key(), caption, 750)).isEqualTo(
					new SourceContextCacheResult.Failed(
							SourceContextCacheResult.Reason.INTEGRITY_FAILURE));
			assertThat(fill.insertOrRead(write, 750)).isEqualTo(
					new SourceContextCacheResult.Failed(
							SourceContextCacheResult.Reason.INTEGRITY_FAILURE));
			assertThat(logs.messages()).containsExactly(
					"pipeline stage=CACHE_LOOKUP event=OBSERVED outcome=INELIGIBLE "
							+ "reason=INTEGRITY_FAILURE diagnostic=RUNTIME_UNAVAILABLE",
					"pipeline stage=CACHE_FILL event=OBSERVED outcome=INELIGIBLE "
							+ "reason=INTEGRITY_FAILURE diagnostic=RUNTIME_UNAVAILABLE");
			logs.assertSafe();
		}
		assertThat(lookupSteps).containsExactly("CONNECTION", "SETTINGS", "CLOSE");
		assertThat(fillSteps).containsExactly(
				"CONNECTION", "SETTINGS", "INSERT_PARENT", "INSERT_CHILDREN",
				"SELECT_PARENT", "SELECT_CHILDREN", "COMMIT", "ROLLBACK", "CLOSE");
	}

	private static SourceContextCacheWrite write(String caption, SourceContextSnapshot snapshot,
			SourceContextDigests digests) {
		return new SourceContextCacheWrite(UUID.randomUUID(), caption, snapshot, digests, Instant.now());
	}

	private static SourceContextSnapshot snapshot(String name, int start) {
		var absent = SourceContextField.absent();
		var identity = new SourceContextSnapshot.IdentityContext(new SourceContextField(name,
				new CaptionEvidenceRef(EvidenceChannel.CAPTION, start, start + name.length()), List.of()),
				absent, absent, absent, absent);
		return new SourceContextSnapshot(SourceContextSnapshot.SCHEMA_VERSION,
				new SourceContextProfileV2().extraction(), new SourceContextSnapshot.ContextExtraction(
						ContextExtractionStatus.SUCCEEDED, null, false, List.of(), new ContextExtractionCounts(1, 1, 0, 0)),
				new SourceContextSnapshot.Collection(absent, new SourceContextSnapshot.IntegerField(null, null, List.of()),
						new SourceContextSnapshot.BooleanField(null, null, List.of())),
				new SourceContextSnapshot.SourcePresentation(SourceContextSnapshot.SourcePresentationStatus.NOT_STATED,
						new SourceContextSnapshot.Title(null, List.of()), List.of()), List.of(),
				List.of(new SourceContextSnapshot.Place("pc-1", 1, identity, new SourceContextSnapshot.PlaceContextDetails(
						SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE, null, List.of(), List.of(), List.of()))));
	}

	private static Stored stored(SourceContextCacheWrite write) {
		JsonNode root = JsonMapper.builder().build().readTree(
				write.digests().canonicalOutputJson());
		return new Stored(write.proposedSnapshotId(), write.snapshot(), write.digests(), root);
	}

	private static javax.sql.DataSource dataSource(Connection connection, List<String> steps) {
		return new AbstractDataSource() {
			@Override
			public Connection getConnection() {
				steps.add("CONNECTION");
				return connection;
			}

			@Override
			public Connection getConnection(String username, String password) {
				return getConnection();
			}
		};
	}

	private static Connection connection(
			Stored selected, boolean inserted, List<String> steps) {
		return connection(selected, inserted, steps, null);
	}

	private static Connection connection(
			Stored selected, boolean inserted, List<String> steps,
			RuntimeFailure runtimeFailure) {
		Statement settings = proxy(Statement.class, (proxy, method, arguments) -> {
			if ("execute".equals(method.getName())) {
				return true;
			}
			return defaultValue(method.getReturnType());
		});
		return proxy(Connection.class, (proxy, method, arguments) -> {
			String name = method.getName();
			if ("createStatement".equals(name)) {
				steps.add("SETTINGS");
				if (runtimeFailure == RuntimeFailure.CONFIGURE) {
					throw new IllegalStateException("R7_CACHE_FORBIDDEN_STACK");
				}
				return settings;
			}
			if ("prepareStatement".equals(name)) {
				String sql = (String) arguments[0];
				if (sql.contains("insert into pinpop.source_context_snapshots")) {
					steps.add("INSERT_PARENT");
					return prepared(parentInsertRows(inserted));
				}
				if (sql.contains("insert into pinpop.source_place_contexts")) {
					steps.add("INSERT_CHILDREN");
					return prepared(new int[] { 1 });
				}
				if (sql.contains("from pinpop.source_context_snapshots")) {
					steps.add("SELECT_PARENT");
					return prepared(parentRows(selected));
				}
				if (sql.contains("from pinpop.source_place_contexts")) {
					steps.add("SELECT_CHILDREN");
					return prepared(childRows(selected));
				}
				throw new AssertionError("unexpected SQL");
			}
			if ("commit".equals(name) || "rollback".equals(name)
					|| "close".equals(name)) {
				steps.add(name.toUpperCase());
				if ("commit".equals(name) && runtimeFailure == RuntimeFailure.COMMIT) {
					throw new IllegalStateException("R7_CACHE_FORBIDDEN_STACK");
				}
				return null;
			}
			if ("abort".equals(name)) {
				steps.add("ABORT");
				return null;
			}
			if ("isClosed".equals(name)) {
				return false;
			}
			return defaultValue(method.getReturnType());
		});
	}

	private static PreparedStatement prepared(Object result) {
		return proxy(PreparedStatement.class, (proxy, method, arguments) -> {
			return switch (method.getName()) {
				case "executeQuery" -> result;
				case "executeBatch" -> result;
				default -> defaultValue(method.getReturnType());
			};
		});
	}

	private static ResultSet parentInsertRows(boolean inserted) {
		AtomicInteger next = new AtomicInteger();
		return proxy(ResultSet.class, (proxy, method, arguments) -> "next".equals(method.getName())
				? next.getAndIncrement() == 0 && inserted
				: defaultValue(method.getReturnType()));
	}

	private static ResultSet parentRows(Stored stored) {
		AtomicInteger next = new AtomicInteger();
		return proxy(ResultSet.class, (proxy, method, arguments) -> {
			String name = method.getName();
			if ("next".equals(name)) {
				return stored != null && next.getAndIncrement() == 0;
			}
			if (stored == null) {
				return defaultValue(method.getReturnType());
			}
			int index = arguments == null ? -1 : ((Number) arguments[0]).intValue();
			if ("getObject".equals(name)) {
				return stored.id();
			}
			if ("getBytes".equals(name)) {
				return switch (index) {
					case 2 -> stored.digests().sourceContentSha256();
					case 3 -> stored.digests().extractionContractSha256();
					case 4 -> stored.digests().extractionOutputSha256();
					case 9 -> HexFormat.of().parseHex(stored.snapshot().extraction().promptSha256());
					case 10 -> HexFormat.of().parseHex(stored.snapshot().extraction().schemaSha256());
					default -> throw new AssertionError("unexpected parent bytes column " + index);
				};
			}
			if ("getString".equals(name)) {
				return switch (index) {
					case 5 -> stored.snapshot().schemaVersion();
					case 6 -> stored.snapshot().extraction().modelId();
					case 7 -> stored.snapshot().extraction().profileVersion();
					case 8 -> stored.snapshot().extraction().policyVersion();
					case 11 -> stored.snapshot().extraction().mapperContractVersion();
					case 12 -> stored.root().get("contextExtraction").toString();
					case 13 -> stored.root().get("collectionContext").toString();
					case 14 -> stored.root().get("sourcePresentation").toString();
					case 15 -> stored.root().get("sharedPlaceClaims").toString();
					default -> throw new AssertionError("unexpected parent string column " + index);
				};
			}
			return defaultValue(method.getReturnType());
		});
	}

	private static ResultSet childRows(Stored stored) {
		AtomicInteger next = new AtomicInteger();
		return proxy(ResultSet.class, (proxy, method, arguments) -> {
			String name = method.getName();
			if ("next".equals(name)) {
				return stored != null && next.getAndIncrement() == 0;
			}
			if (stored == null) {
				return defaultValue(method.getReturnType());
			}
			int index = arguments == null ? -1 : ((Number) arguments[0]).intValue();
			if ("getInt".equals(name)) {
				return stored.snapshot().placeContexts().getFirst().placeOrdinal();
			}
			if ("getString".equals(name)) {
				return switch (index) {
					case 1 -> stored.snapshot().placeContexts().getFirst().placeContextId();
					case 3 -> stored.root().get("placeContexts").get(0).get("identityContext").toString();
					case 4 -> stored.root().get("placeContexts").get(0).get("placeContext").toString();
					default -> throw new AssertionError("unexpected child string column " + index);
				};
			}
			return defaultValue(method.getReturnType());
		});
	}

	private static <T> T proxy(Class<T> type, InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(
				type.getClassLoader(), new Class<?>[] { type }, handler));
	}

	private static Object defaultValue(Class<?> type) {
		if (!type.isPrimitive() || type == void.class) {
			return null;
		}
		if (type == boolean.class) {
			return false;
		}
		if (type == char.class) {
			return '\0';
		}
		return 0;
	}

	private record Stored(UUID id, SourceContextSnapshot snapshot,
			SourceContextDigests digests, JsonNode root) { }

	private enum RuntimeFailure { CONFIGURE, COMMIT }

	private static final class CapturedCacheLogs implements AutoCloseable {

		private final Logger logger =
				(Logger) LoggerFactory.getLogger(JdbcSourceContextCacheAdapter.class);

		private final Level originalLevel = this.logger.getLevel();

		private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

		CapturedCacheLogs() {
			this.appender.start();
			this.logger.setLevel(Level.INFO);
			this.logger.addAppender(this.appender);
		}

		List<String> messages() {
			return this.appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
		}

		void assertSafe() {
			assertThat(this.appender.list).isNotEmpty();
			for (ILoggingEvent event : this.appender.list) {
				assertThat(event.getLevel()).isEqualTo(Level.INFO);
				assertThat(event.getMessage()).isEqualTo(
						"pipeline stage={} event=OBSERVED outcome={} reason={} diagnostic={}");
				assertThat(event.getMessage()).doesNotContain(FORBIDDEN);
				assertThat(event.getFormattedMessage()).doesNotContain(FORBIDDEN);
				assertThat(event.getThrowableProxy()).isNull();
				assertThat(String.valueOf(event.getArgumentArray()[0]))
						.isIn("CACHE_LOOKUP", "CACHE_FILL", "CACHE_INTEGRITY");
				assertThat(String.valueOf(event.getArgumentArray()[1]))
						.isIn("HIT", "MISS_WON", "MISS_LOST", "INELIGIBLE");
				for (Object argument : event.getArgumentArray()) {
					assertThat(argument).isInstanceOf(Enum.class);
					assertThat(String.valueOf(argument)).doesNotContain(FORBIDDEN);
				}
			}
		}

		@Override
		public void close() {
			this.logger.detachAppender(this.appender);
			this.logger.setLevel(this.originalLevel);
			this.appender.stop();
		}
	}

	private static final class RejectingDataSource extends AbstractDataSource {
		private final AtomicInteger connections = new AtomicInteger();
		private final String sqlState;

		private RejectingDataSource(String sqlState) {
			this.sqlState = sqlState;
		}

		@Override
		public Connection getConnection() throws SQLException {
			this.connections.incrementAndGet();
			throw new SQLException("R7_CACHE_FORBIDDEN_PROVIDER_MESSAGE", this.sqlState);
		}

		@Override
		public Connection getConnection(String username, String password) throws SQLException {
			return getConnection();
		}
	}

	@Test
	void oneMillisecondBudgetReturnsTypedTimeoutInsteadOfThrowing() throws Exception {
		LateConnectionDataSource dataSource = new LateConnectionDataSource();
		try (JdbcSourceContextCacheAdapter cache =
				new JdbcSourceContextCacheAdapter(dataSource)) {
			SourceContextCacheResult result = cache.find(
					new SourceContextCacheKey(new byte[32], new byte[32]), "caption", 1);

			assertThat(result).isEqualTo(new SourceContextCacheResult.Failed(
					SourceContextCacheResult.Reason.TIMED_OUT));
			dataSource.releaseCheckout.countDown();
		}
	}

	@Test
	void timedOutCheckoutClosesAConnectionThatArrivesAfterCancellation() throws Exception {
		LateConnectionDataSource dataSource = new LateConnectionDataSource();
		try (JdbcSourceContextCacheAdapter cache =
				new JdbcSourceContextCacheAdapter(dataSource)) {
			SourceContextCacheResult result = cache.find(
					new SourceContextCacheKey(new byte[32], new byte[32]), "caption", 10);

			assertThat(result).isEqualTo(new SourceContextCacheResult.Failed(
					SourceContextCacheResult.Reason.TIMED_OUT));
			assertThat(dataSource.checkoutStarted.await(1, TimeUnit.SECONDS)).isTrue();
			dataSource.releaseCheckout.countDown();
			assertThat(dataSource.connectionClosed.await(1, TimeUnit.SECONDS)).isTrue();
			assertThat(dataSource.closed).isTrue();
		}
	}

	private static final class LateConnectionDataSource extends AbstractDataSource {

		private final CountDownLatch checkoutStarted = new CountDownLatch(1);

		private final CountDownLatch releaseCheckout = new CountDownLatch(1);

		private final CountDownLatch connectionClosed = new CountDownLatch(1);

		private final AtomicBoolean closed = new AtomicBoolean();

		@Override
		public Connection getConnection() throws SQLException {
			this.checkoutStarted.countDown();
			boolean released = false;
			while (!released) {
				try {
					released = this.releaseCheckout.await(1, TimeUnit.SECONDS);
				}
				catch (InterruptedException ignored) {
					// Deliberately model a pool/driver checkout that ignores interruption.
				}
			}
			return (Connection) Proxy.newProxyInstance(
					Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
					(proxy, method, arguments) -> {
						if ("close".equals(method.getName())) {
							this.closed.set(true);
							this.connectionClosed.countDown();
							return null;
						}
						if ("isClosed".equals(method.getName())) {
							return this.closed.get();
						}
						throw new UnsupportedOperationException(method.getName());
					});
		}

		@Override
		public Connection getConnection(String username, String password) throws SQLException {
			return getConnection();
		}
	}
}
