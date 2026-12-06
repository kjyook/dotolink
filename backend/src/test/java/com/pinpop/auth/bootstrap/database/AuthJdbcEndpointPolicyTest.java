package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * The endpoint policy is the only thing standing between a deployment typo and a runtime that talks
 * plaintext to a database it was not meant to reach, so both directions are pinned: what it must
 * refuse, and what it must keep accepting.
 */
class AuthJdbcEndpointPolicyTest {

	private static final String LOCAL_COMPOSE_URL = "jdbc:postgresql://postgres:5432/pinpop";

	@Test
	void aRemoteEndpointIsAcceptedAndGetsVerifyingTls() {
		AuthJdbcEndpointPolicy.Decision decision =
				validate("jdbc:postgresql://auth-db.internal:5432/pinpop", "pinpop_auth_runtime");

		assertThat(decision.requiresTls())
			.describedAs("a non-loopback endpoint was accepted without transport security")
			.isTrue();
	}

	@Test
	void loopbackIsAcceptedWithoutTls() {
		for (String host : new String[] { "localhost", "127.0.0.1", "127.5.4.3", "[::1]" }) {
			AuthJdbcEndpointPolicy.Decision decision =
					validate("jdbc:postgresql://" + host + ":5432/pinpop", "anyone");

			assertThat(decision.requiresTls())
				.describedAs("loopback host %s was forced onto TLS it cannot terminate", host)
				.isFalse();
		}
	}

	@Test
	void theLocalComposeTupleIsAcceptedWithoutTls() {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("local-compose");

		AuthJdbcEndpointPolicy.Decision decision = AuthJdbcEndpointPolicy
			.validate(properties(LOCAL_COMPOSE_URL, "pinpop_auth_runtime"), environment);

		assertThat(decision.requiresTls())
			.describedAs("the approved local Compose endpoint was forced onto TLS")
			.isFalse();
	}

	@Test
	void theLocalComposeProfileRejectsAnyOtherEndpointOrRole() {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("local-compose");

		assertThatIllegalStateException()
			.describedAs("the profile accepted an endpoint other than the approved one")
			.isThrownBy(() -> AuthJdbcEndpointPolicy.validate(
					properties("jdbc:postgresql://elsewhere:5432/pinpop", "pinpop_auth_runtime"),
					environment));

		assertThatIllegalStateException()
			.describedAs("the profile accepted a role other than the approved runtime role")
			.isThrownBy(() -> AuthJdbcEndpointPolicy
				.validate(properties(LOCAL_COMPOSE_URL, "postgres"), environment));
	}

	@Test
	void theLocalComposeEndpointStillNeedsTlsWithoutItsProfile() {
		AuthJdbcEndpointPolicy.Decision decision = validate(LOCAL_COMPOSE_URL, "pinpop_auth_runtime");

		assertThat(decision.requiresTls())
			.describedAs("the plaintext exception applied without the profile that declares it")
			.isTrue();
	}

	@Test
	void everyQueryParameterIsRejected() {
		String[] rejected = {
			"jdbc:postgresql://db:5432/pinpop?currentSchema=pinpop",
			"jdbc:postgresql://db:5432/pinpop?search_path=pinpop,public",
			"jdbc:postgresql://db:5432/pinpop?ssl=true",
			"jdbc:postgresql://db:5432/pinpop?sslmode=verify-full",
			"jdbc:postgresql://db:5432/pinpop?",
		};

		for (String url : rejected) {
			assertThatIllegalStateException()
				.describedAs("a query parameter survived: %s", url)
				.isThrownBy(() -> validate(url, "pinpop_auth_runtime"));
		}
	}

	@Test
	void anEmbeddedCredentialIsRejected() {
		assertThatIllegalStateException()
			.describedAs("a credential embedded in the URL was accepted")
			.isThrownBy(() -> validate(
					"jdbc:postgresql://pinpop_auth_runtime:secret@db:5432/pinpop",
					"pinpop_auth_runtime"));
	}

	@Test
	void anyOtherShapeIsRejected() {
		String[] rejected = {
			"jdbc:postgresql://db:5432/other",
			"jdbc:postgresql://db:5432/",
			"jdbc:postgresql://db:5432",
			"jdbc:postgresql://db/pinpop",
			"jdbc:postgresql:///pinpop",
			"jdbc:mysql://db:5432/pinpop",
			"postgresql://db:5432/pinpop",
			"jdbc:postgresql://db:5432/pinpop/",
			"jdbc:postgresql://db:5432/pinpop#fragment",
			"jdbc:postgresql://db:0/pinpop",
			"jdbc:postgresql://db:65536/pinpop",
			"jdbc:postgresql://db:05432/pinpop",
		};

		for (String url : rejected) {
			assertThatIllegalStateException()
				.describedAs("a malformed endpoint was accepted: %s", url)
				.isThrownBy(() -> validate(url, "pinpop_auth_runtime"));
		}
	}

	@Test
	void aBlankEndpointOrCredentialIsRejected() {
		assertThatIllegalStateException()
			.isThrownBy(() -> AuthJdbcEndpointPolicy
				.validate(properties("", "pinpop_auth_runtime"), new MockEnvironment()));
		assertThatIllegalStateException()
			.isThrownBy(() -> AuthJdbcEndpointPolicy
				.validate(properties(LOCAL_COMPOSE_URL, " "), new MockEnvironment()));

		AuthDatabaseProperties blankPassword = properties(LOCAL_COMPOSE_URL, "pinpop_auth_runtime");
		blankPassword.setPassword("");
		assertThatIllegalStateException()
			.describedAs("a blank password was accepted, so the runtime would have no credential")
			.isThrownBy(() -> AuthJdbcEndpointPolicy.validate(blankPassword, new MockEnvironment()));
	}

	@Test
	void rejectionMessagesRepeatNoConfiguredValue() {
		AuthDatabaseProperties properties =
				properties("jdbc:postgresql://secret-host:5432/pinpop?sslmode=disable", "secret-role");
		properties.setPassword("secret-password");

		assertThatCode(() -> AuthJdbcEndpointPolicy.validate(properties, new MockEnvironment()))
			.isInstanceOf(IllegalStateException.class)
			.satisfies(failure -> assertThat(failure.getMessage())
				.describedAs("the rejection copied the private endpoint or the credential into a"
						+ " message that reaches logs")
				.doesNotContain("secret-host", "secret-role", "secret-password"));
	}

	private static AuthJdbcEndpointPolicy.Decision validate(String url, String username) {
		return AuthJdbcEndpointPolicy.validate(properties(url, username), new MockEnvironment());
	}

	private static AuthDatabaseProperties properties(String url, String username) {
		AuthDatabaseProperties properties = new AuthDatabaseProperties();
		properties.setJdbcUrl(url);
		properties.setUsername(username);
		properties.setPassword("configured-password");
		return properties;
	}

}
