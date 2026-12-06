package com.pinpop.auth.bootstrap.database;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The three approved auth database keys. They are bound only inside the capability-gated
 * configuration, so a process without the capability never resolves them.
 *
 * <p>None of them carries a default. A missing endpoint or credential is a startup failure for a
 * process that asked for the capability, not a silent fallback to some local database.
 */
@ConfigurationProperties("pinpop.auth.db")
public class AuthDatabaseProperties {

	/** Queryless PostgreSQL JDBC URL with no embedded credential. */
	private String jdbcUrl = "";

	/** Runtime role name, separate from the URL. */
	private String username = "";

	/** Runtime role password, separate from the URL. */
	private String password = "";

	public String getJdbcUrl() {
		return this.jdbcUrl;
	}

	public void setJdbcUrl(String jdbcUrl) {
		this.jdbcUrl = jdbcUrl;
	}

	public String getUsername() {
		return this.username;
	}

	public void setUsername(String username) {
		this.username = username;
	}

	public String getPassword() {
		return this.password;
	}

	public void setPassword(String password) {
		this.password = password;
	}

}
