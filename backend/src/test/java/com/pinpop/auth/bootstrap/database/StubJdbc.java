package com.pinpop.auth.bootstrap.database;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import javax.sql.DataSource;

/**
 * A scripted PostgreSQL stand-in.
 *
 * <p>Readiness is a set of assertions about what the database says about itself, so testing it
 * needs a database that can be told what to say. Everything below is a proxy over the JDBC
 * interfaces that answers the readiness queries from a script and rejects anything else, which
 * keeps the test asserting the indicator's logic rather than a driver's behaviour.
 */
public final class StubJdbc {

	private StubJdbc() {
	}

	/** What the stub database claims about itself. */
	public record Script(
			String database,
			String user,
			String schema,
			String searchPath,
			long successfulExpectedVersion,
			long retainedFailures,
			long missingRelations,
			long privilegeDifferences,
			long routinePrivilegeDifferences,
			SQLException failure,
			long statementDelayMillis,
			List<String> successfulVersions
	) {
		public Script {
			successfulVersions = List.copyOf(successfulVersions);
		}

		public static Script healthy() {
			return new Script("pinpop", "pinpop_auth_runtime", "pinpop", "pinpop,public", 1,
					0, 0, 0, 0, null, 0, List.of("2"));
		}

		public Script withDatabase(String value) {
			return new Script(value, this.user, this.schema, this.searchPath,
					this.successfulExpectedVersion, this.retainedFailures, this.missingRelations,
					this.privilegeDifferences, this.routinePrivilegeDifferences,
					this.failure, this.statementDelayMillis, this.successfulVersions);
		}

		public Script withUser(String value) {
			return new Script(this.database, value, this.schema, this.searchPath,
					this.successfulExpectedVersion, this.retainedFailures, this.missingRelations,
					this.privilegeDifferences, this.routinePrivilegeDifferences,
					this.failure, this.statementDelayMillis, this.successfulVersions);
		}

		public Script withSchema(String value) {
			return new Script(this.database, this.user, value, this.searchPath,
					this.successfulExpectedVersion, this.retainedFailures, this.missingRelations,
					this.privilegeDifferences, this.routinePrivilegeDifferences,
					this.failure, this.statementDelayMillis, this.successfulVersions);
		}

		public Script withSearchPath(String value) {
			return new Script(this.database, this.user, this.schema, value,
					this.successfulExpectedVersion, this.retainedFailures, this.missingRelations,
					this.privilegeDifferences, this.routinePrivilegeDifferences,
					this.failure, this.statementDelayMillis, this.successfulVersions);
		}

		public Script withSuccessfulExpectedVersion(long value) {
			return new Script(this.database, this.user, this.schema, this.searchPath, value,
					this.retainedFailures, this.missingRelations, this.privilegeDifferences,
					this.routinePrivilegeDifferences, this.failure,
					this.statementDelayMillis, StubJdbc.successfulVersions(value));
		}

		public Script withSuccessfulVersions(String... versions) {
			return new Script(this.database, this.user, this.schema, this.searchPath,
					this.successfulExpectedVersion, this.retainedFailures, this.missingRelations,
					this.privilegeDifferences, this.routinePrivilegeDifferences, this.failure,
					this.statementDelayMillis, List.of(versions));
		}

		public Script withRetainedFailures(long value) {
			return new Script(this.database, this.user, this.schema, this.searchPath,
					this.successfulExpectedVersion, value, this.missingRelations,
					this.privilegeDifferences, this.routinePrivilegeDifferences, this.failure,
					this.statementDelayMillis, this.successfulVersions);
		}

		public Script withMissingRelations(long value) {
			return new Script(this.database, this.user, this.schema, this.searchPath,
					this.successfulExpectedVersion, this.retainedFailures, value,
					this.privilegeDifferences, this.routinePrivilegeDifferences, this.failure,
					this.statementDelayMillis, this.successfulVersions);
		}

		public Script withPrivilegeDifferences(long value) {
			return new Script(this.database, this.user, this.schema, this.searchPath,
					this.successfulExpectedVersion, this.retainedFailures, this.missingRelations,
					value, this.routinePrivilegeDifferences, this.failure, this.statementDelayMillis,
					this.successfulVersions);
		}

		public Script withRoutinePrivilegeDifferences(long value) {
			return new Script(this.database, this.user, this.schema, this.searchPath,
					this.successfulExpectedVersion, this.retainedFailures, this.missingRelations,
					this.privilegeDifferences, value, this.failure, this.statementDelayMillis,
					this.successfulVersions);
		}

		public Script withFailure(SQLException value) {
			return new Script(this.database, this.user, this.schema, this.searchPath,
					this.successfulExpectedVersion, this.retainedFailures, this.missingRelations,
					this.privilegeDifferences, this.routinePrivilegeDifferences,
					value, this.statementDelayMillis, this.successfulVersions);
		}

		public Script withStatementDelayMillis(long value) {
			return new Script(this.database, this.user, this.schema, this.searchPath,
					this.successfulExpectedVersion, this.retainedFailures, this.missingRelations,
					this.privilegeDifferences, this.routinePrivilegeDifferences,
					this.failure, value, this.successfulVersions);
		}

	}

	/** Records what the indicator actually asked the connection to do. */
	public static final class Recorder {

		private final List<String> statements = new ArrayList<>();

		private final List<Integer> queryTimeouts = new ArrayList<>();

		private final List<Integer> networkTimeouts = new ArrayList<>();

		private final List<List<Object>> arrays = new ArrayList<>();

		private final AtomicInteger connections = new AtomicInteger();

		public List<String> statements() {
			return List.copyOf(this.statements);
		}

		public List<Integer> queryTimeouts() {
			return List.copyOf(this.queryTimeouts);
		}

		public List<Integer> networkTimeouts() {
			return List.copyOf(this.networkTimeouts);
		}

		public List<List<Object>> arrays() {
			return List.copyOf(this.arrays);
		}

		public int connections() {
			return this.connections.get();
		}

	}

	public static DataSource dataSource(Script script, Recorder recorder) {
		return dataSource(() -> script, recorder);
	}

	/**
	 * A DataSource whose script is read again on every checkout, so one instance can go from outage
	 * to healthy. Testing recovery with a fresh instance proves nothing: a new object cannot have
	 * latched anything.
	 */
	public static DataSource dataSource(Supplier<Script> scripts, Recorder recorder) {
		return (DataSource) Proxy.newProxyInstance(
				StubJdbc.class.getClassLoader(),
				new Class<?>[] { DataSource.class },
				(proxy, method, args) -> {
					if ("getConnection".equals(method.getName())) {
						recorder.connections.incrementAndGet();
						Script script = scripts.get();
						if (script.failure() != null) {
							throw script.failure();
						}
						return connection(scripts, recorder);
					}
					return defaultValue(method);
				});
	}

	public static Connection connection(Script script, Recorder recorder) {
		return connection(() -> script, recorder);
	}

	/**
	 * A connection that reads the script again on every statement. A pool keeps a connection alive
	 * across many health polls, so a script captured once could never describe a database that
	 * changes underneath a live process.
	 */
	public static Connection connection(Supplier<Script> scripts, Recorder recorder) {
		return (Connection) Proxy.newProxyInstance(
				StubJdbc.class.getClassLoader(),
				new Class<?>[] { Connection.class },
				new ConnectionHandler(scripts, recorder));
	}

	private record ConnectionHandler(Supplier<Script> scripts, Recorder recorder)
			implements InvocationHandler {

		@Override
		public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
			return switch (method.getName()) {
				case "setNetworkTimeout" -> {
					this.recorder.networkTimeouts.add((Integer) args[1]);
					yield null;
				}
				case "prepareStatement" -> statement(this.scripts.get(), this.recorder, (String) args[0]);
				case "createArrayOf" -> {
					Object[] elements = (Object[]) args[1];
					this.recorder.arrays.add(List.of(elements));
					yield array(elements);
				}
				case "isValid" -> Boolean.TRUE;
				case "isClosed" -> Boolean.FALSE;
				case "getMetaData" -> metaData();
				default -> defaultValue(method);
			};
		}

	}

	private static PreparedStatement statement(Script script, Recorder recorder, String sql) {
		recorder.statements.add(sql);
		return (PreparedStatement) Proxy.newProxyInstance(
				StubJdbc.class.getClassLoader(),
				new Class<?>[] { PreparedStatement.class },
				(proxy, method, args) -> switch (method.getName()) {
					case "setQueryTimeout" -> {
						recorder.queryTimeouts.add((Integer) args[0]);
						yield null;
					}
					case "executeQuery" -> {
						if (script.statementDelayMillis() > 0) {
							Thread.sleep(script.statementDelayMillis());
						}
						yield resultSet(script, sql);
					}
					default -> defaultValue(method);
				});
	}

	private static ResultSet resultSet(Script script, String sql) {
		boolean identity = sql.contains("current_database()");
		boolean routinePrivilege = sql.contains("managed_routine");
		boolean migration = sql.contains("flyway_schema_history");
		boolean privilege = sql.contains("has_table_privilege");
		AtomicInteger rows = new AtomicInteger();
		return (ResultSet) Proxy.newProxyInstance(
				StubJdbc.class.getClassLoader(),
				new Class<?>[] { ResultSet.class },
				(proxy, method, args) -> switch (method.getName()) {
					case "next" -> !sql.contains("holders where kid") && rows.getAndIncrement() == 0;
					case "getString" -> identity ? identityColumn(script, (Integer) args[0]) : null;
					case "getLong" -> {
						if (routinePrivilege) {
							yield script.routinePrivilegeDifferences();
						}
						if (migration) {
							yield "successful".equals(args[0])
									? script.successfulExpectedVersion()
									: script.retainedFailures();
						}
						yield privilege ? script.privilegeDifferences() : script.missingRelations();
					}
					case "getArray" -> migration
							? array(script.successfulVersions().toArray(String[]::new)) : null;
					default -> defaultValue(method);
				});
	}

	private static List<String> successfulVersions(long count) {
		String[] catalog = { "2", "3", "4", "5", "6", "7", "8", "9" };
		int length = Math.toIntExact(Math.min(Math.max(count, 0), catalog.length));
		return List.of(java.util.Arrays.copyOf(catalog, length));
	}

	private static String identityColumn(Script script, int column) {
		return switch (column) {
			case 1 -> script.database();
			case 2 -> script.user();
			case 3 -> script.schema();
			default -> script.searchPath();
		};
	}

	private static Array array(Object[] elements) {
		return (Array) Proxy.newProxyInstance(
				StubJdbc.class.getClassLoader(),
				new Class<?>[] { Array.class },
				(proxy, method, args) -> "getArray".equals(method.getName()) ? elements
						: defaultValue(method));
	}

	private static DatabaseMetaData metaData() {
		return (DatabaseMetaData) Proxy.newProxyInstance(
				StubJdbc.class.getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class },
				(proxy, method, args) -> defaultValue(method));
	}

	private static Object defaultValue(Method method) {
		Class<?> type = method.getReturnType();
		if (!type.isPrimitive()) {
			return null;
		}
		if (type == boolean.class) {
			return Boolean.FALSE;
		}
		if (type == void.class) {
			return null;
		}
		if (type == long.class) {
			return 0L;
		}
		if (type == int.class) {
			return 0;
		}
		return 0;
	}

}
