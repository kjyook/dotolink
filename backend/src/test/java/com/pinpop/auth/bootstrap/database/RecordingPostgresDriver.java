package com.pinpop.auth.bootstrap.database;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.Enumeration;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Stands in for the PostgreSQL driver and counts every attempt to open a connection.
 *
 * <p>Asserting that a capability-off process holds no DataSource bean is necessary but not
 * sufficient. The contract is that such a process makes no connection attempt at all, and a bean
 * count cannot see an attempt made from anywhere else. Counting at the driver is the only place
 * that observes the thing the contract actually forbids.
 *
 * <p>The real driver is unregistered while this one is installed. Leaving both registered would let
 * either answer, and a test that accidentally reached the real driver would try to open a socket.
 */
public final class RecordingPostgresDriver implements Driver {

	private static final AtomicInteger ATTEMPTS = new AtomicInteger();

	private static volatile RecordingPostgresDriver installed;

	private static Driver displaced;

	private volatile StubJdbc.Script script = StubJdbc.Script.healthy();

	private volatile Properties lastProperties;

	public static void install() throws SQLException {
		if (installed != null) {
			return;
		}
		// Force the service-loader registration to happen before anything is removed, otherwise the
		// real driver would register itself again on the next DriverManager call.
		Enumeration<Driver> registered = DriverManager.getDrivers();
		while (registered.hasMoreElements()) {
			Driver driver = registered.nextElement();
			if (driver.getClass().getName().startsWith("org.postgresql.")) {
				displaced = driver;
			}
		}
		if (displaced != null) {
			DriverManager.deregisterDriver(displaced);
		}
		installed = new RecordingPostgresDriver();
		DriverManager.registerDriver(installed);
		ATTEMPTS.set(0);
	}

	public static void uninstall() throws SQLException {
		if (installed == null) {
			return;
		}
		DriverManager.deregisterDriver(installed);
		installed = null;
		if (displaced != null) {
			DriverManager.registerDriver(displaced);
			displaced = null;
		}
	}

	public static int attempts() {
		return ATTEMPTS.get();
	}

	public static void resetAttempts() {
		ATTEMPTS.set(0);
	}

	public static void script(StubJdbc.Script script) {
		if (installed != null) {
			installed.script = script;
		}
	}

	/**
	 * The properties the pool actually handed the driver on the last attempt. Transport is
	 * configured as a driver property rather than a URL parameter, so this is where a test can see
	 * whether it was applied at all.
	 */
	/** Clears the record so one test cannot read what an earlier one's pool handed the driver. */
	public static void forgetConnectProperties() {
		if (installed != null) {
			installed.lastProperties = null;
		}
	}

	public static Properties lastConnectProperties() {
		Properties last = installed != null ? installed.lastProperties : null;
		return last != null ? (Properties) last.clone() : new Properties();
	}

	@Override
	public Connection connect(String url, Properties info) {
		if (!acceptsURL(url)) {
			return null;
		}
		ATTEMPTS.incrementAndGet();
		this.lastProperties = info != null ? (Properties) info.clone() : new Properties();
		// Read through to the current script rather than capturing it, so a pooled connection can
		// outlive the state it was opened in the way a real one does.
		return StubJdbc.connection(() -> this.script, new StubJdbc.Recorder());
	}

	@Override
	public boolean acceptsURL(String url) {
		return url != null && url.startsWith("jdbc:postgresql://");
	}

	@Override
	public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
		return new DriverPropertyInfo[0];
	}

	@Override
	public int getMajorVersion() {
		return 1;
	}

	@Override
	public int getMinorVersion() {
		return 0;
	}

	@Override
	public boolean jdbcCompliant() {
		return false;
	}

	@Override
	public Logger getParentLogger() {
		return Logger.getLogger(RecordingPostgresDriver.class.getName());
	}

}
