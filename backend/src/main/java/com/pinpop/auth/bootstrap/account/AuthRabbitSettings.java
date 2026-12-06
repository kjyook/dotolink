package com.pinpop.auth.bootstrap.account;

import java.util.Arrays;

import org.springframework.core.env.Environment;

/** Exact Rabbit endpoint and credential validator for active unlink capabilities. */
public final class AuthRabbitSettings {

	private final String host;

	private final int port;

	private final String virtualHost;

	private final String username;

	private final char[] password;

	private final boolean tls;

	private AuthRabbitSettings(String host, int port, String virtualHost, String username,
			char[] password, boolean tls) {
		this.host = host;
		this.port = port;
		this.virtualHost = virtualHost;
		this.username = username;
		this.password = Arrays.copyOf(password, password.length);
		this.tls = tls;
	}

	public static AuthRabbitSettings from(Environment environment) {
		String host = required(environment, "PINPOP_RABBITMQ_HOST");
		String portWire = required(environment, "PINPOP_RABBITMQ_PORT");
		String virtualHost = required(environment, "PINPOP_RABBITMQ_VHOST");
		String username = required(environment, "PINPOP_RABBITMQ_USERNAME");
		String password = required(environment, "PINPOP_RABBITMQ_PASSWORD");
		String tlsWire = required(environment, "PINPOP_RABBITMQ_TLS_ENABLED");
		if (!("true".equals(tlsWire) || "false".equals(tlsWire))) {
			throw new IllegalArgumentException("Rabbit TLS flag must be exact lowercase boolean");
		}
		int port;
		try {
			port = Integer.parseInt(portWire);
		}
		catch (NumberFormatException failure) {
			throw new IllegalArgumentException("invalid Rabbit port", failure);
		}
		if (port < 1 || port > 65_535 || !virtualHost.startsWith("/")) {
			throw new IllegalArgumentException("invalid Rabbit endpoint");
		}
		boolean tls = Boolean.parseBoolean(tlsWire);
		boolean localComposeProfile = environment.matchesProfiles("local-compose");
		boolean exactLocalCompose = localComposeProfile && "rabbitmq".equals(host) && port == 5_672
				&& "/pinpop".equals(virtualHost) && "pinpop".equals(username) && !tls;
		if (localComposeProfile && !exactLocalCompose) {
			throw new IllegalArgumentException("local-compose Rabbit endpoint must match the exact tracked tuple");
		}
		boolean loopback = "localhost".equals(host) || "127.0.0.1".equals(host)
				|| "::1".equals(host);
		if (!tls && !(loopback || exactLocalCompose)) {
			throw new IllegalArgumentException("non-loopback Rabbit requires TLS");
		}
		return new AuthRabbitSettings(host, port, virtualHost, username,
				password.toCharArray(), tls);
	}

	public String host() {
		return this.host;
	}

	public int port() {
		return this.port;
	}

	public String virtualHost() {
		return this.virtualHost;
	}

	public String username() {
		return this.username;
	}

	public String password() {
		return new String(this.password);
	}

	public boolean tls() {
		return this.tls;
	}

	@Override
	public String toString() {
		return "AuthRabbitSettings[redacted]";
	}

	private static String required(Environment environment, String key) {
		String value = environment.getProperty(key);
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(key + " is required");
		}
		return value;
	}
}
