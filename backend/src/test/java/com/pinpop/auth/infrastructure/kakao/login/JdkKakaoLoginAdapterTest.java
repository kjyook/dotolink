package com.pinpop.auth.infrastructure.kakao.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.AuthorizationRequest;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.FailureKind;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.FailureStage;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyDescriptor;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyOutcome;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyRequest;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyResult;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderFailure;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderProfile;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderSubject;
import com.pinpop.auth.bootstrap.login.AuthLoginSettings;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.infrastructure.kakao.login.JdkKakaoLoginAdapter.ProviderSettings;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class JdkKakaoLoginAdapterTest {

	@ParameterizedTest
	@EnumSource(AuthChannel.class)
	void channelUsesIdenticalRedirectForAuthorizationAndTokenExchange(AuthChannel channel) {
		String webRedirect = "http://localhost:3000/api/v1/auth/kakao/callback";
		String nativeRedirect = "https://api.example.test/api/v1/auth/kakao/callback";
		PolicyDescriptor policy = new PolicyDescriptor(null, null, null, null);
		ProviderSettings settings = new ProviderSettings("rest-key", "client-secret",
				webRedirect, nativeRedirect, policy, URI.create(base() + "/oauth/authorize"),
				URI.create(base() + "/oauth/token"), URI.create(base() + "/v2/user/me"),
				URI.create(base() + "/v2/user/service_terms"));
		JdkKakaoLoginAdapter adapter = new JdkKakaoLoginAdapter(HttpClient.newHttpClient(), settings);
		String expected = channel == AuthChannel.WEB ? webRedirect : nativeRedirect;
		String encoded = java.net.URLEncoder.encode(expected, StandardCharsets.UTF_8);
		var request = new AuthorizationRequest(LoginProtocol.opaque32(bytes(1)),
				LoginProtocol.opaque32(bytes(2)), policy);
		assertSensitiveContains(adapter.authorizationUrl(channel, request),
				"&redirect_uri=" + encoded + "&");

		validToken();
		validProfile();
		try (var interaction = adapter.exchangeAndReadProfile(channel, "code",
				LoginProtocol.opaque32(bytes(3)), Duration.ofSeconds(9))) {
			assertSensitiveEquals(interaction.profile().subject(), new ProviderSubject("42"));
		}
		assertThat(this.requests).hasSize(2);
		assertSensitiveContains(this.requests.get(0).body(), "&redirect_uri=" + encoded + "&");
		assertSensitiveEquals(settings.toString(), "ProviderSettings[redacted]");
	}

	@Test
	void missingChannelNeverMakesAProviderRequest() {
		PolicyDescriptor policy = new PolicyDescriptor(null, null, null, null);
		var request = new AuthorizationRequest(LoginProtocol.opaque32(bytes(1)),
				LoginProtocol.opaque32(bytes(2)), policy);
		assertThatThrownBy(() -> adapter(false).authorizationUrl(null, request))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile(null, "code",
				LoginProtocol.opaque32(bytes(3)), Duration.ofSeconds(9)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(this.requests).isEmpty();
	}

	private HttpServer server;

	private final Map<String, StubResponse> responses = new ConcurrentHashMap<>();

	private final List<RecordedRequest> requests = new ArrayList<>();

	@BeforeEach
	void startServer() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		for (String path : List.of("/oauth/token", "/v2/user/me",
				"/v2/user/service_terms", "/v1/user/access_token_info")) {
			this.server.createContext(path, this::handle);
		}
		this.server.start();
	}

	@AfterEach
	void stopServer() {
		if (this.server != null) {
			this.server.stop(0);
		}
	}

	@Test
	void providerSettingsNeverRendersCredentials() {
		ProviderSettings settings = new ProviderSettings("REST_KEY_SENTINEL",
				"CLIENT_SECRET_SENTINEL", "http://127.0.0.1/callback",
				new PolicyDescriptor(null, null, null, null),
				URI.create("http://127.0.0.1/oauth/authorize"),
				URI.create("http://127.0.0.1/oauth/token"),
				URI.create("http://127.0.0.1/v2/user/me"),
				URI.create("http://127.0.0.1/v2/user/service_terms"));

		assertSensitiveEquals(settings.toString(), "ProviderSettings[redacted]");
		assertSensitiveExcludes(settings.toString(), "REST_KEY_SENTINEL",
				"CLIENT_SECRET_SENTINEL");
	}

	@Test
	void providerAndTestDiagnosticsNeverRenderPrivateWireMaterial() {
		String privateValue = "PRIVATE_PROVIDER_SENTINEL";
		ProviderSubject subject = new ProviderSubject(privateValue);
		for (Object diagnostic : List.of(
				new AuthorizationRequest(privateValue, privateValue,
						new PolicyDescriptor(privateValue, privateValue,
								privateValue, privateValue)),
				new PolicyDescriptor(privateValue, privateValue, privateValue, privateValue),
				subject,
				new ProviderProfile(subject, privateValue, privateValue),
				new PolicyRequest(subject, privateValue, privateValue, Duration.ofSeconds(1)),
				new PolicyResult(PolicyOutcome.EXACT_PROOF,
						Instant.parse("2026-08-20T00:00:00Z"),
						Instant.parse("2026-08-20T00:00:01Z")),
				new StubResponse(200, privateValue, privateValue, privateValue),
				new RecordedRequest("POST", privateValue, privateValue, privateValue,
						privateValue, privateValue))) {
			assertSensitiveExcludes(diagnostic.toString(), privateValue);
		}
	}

	@Test
	void sensitiveAssertionFailuresNeverRenderPrivateWireMaterial() {
		String actual = "ACTUAL_PRIVATE_PROVIDER_SENTINEL";
		String expected = "EXPECTED_PRIVATE_PROVIDER_SENTINEL";
		AssertionError equalityFailure = captureAssertion(
				() -> assertSensitiveEquals(actual, expected));
		AssertionError containsFailure = captureAssertion(
				() -> assertSensitiveContains(actual, expected));
		AssertionError exclusionFailure = captureAssertion(
				() -> assertSensitiveExcludes(actual, actual));

		assertSensitiveExcludes(equalityFailure.getMessage(), actual, expected);
		assertSensitiveExcludes(containsFailure.getMessage(), actual, expected);
		assertSensitiveExcludes(exclusionFailure.getMessage(), actual, expected);
	}

	@ParameterizedTest
	@EnumSource(AuthChannel.class)
	void authorizeWireHasTheExactSevenOrEightOrderedFields(AuthChannel channel) {
		String state = LoginProtocol.opaque32(bytes(1));
		String challenge = LoginProtocol.opaque32(bytes(2));
		for (boolean sync : List.of(false, true)) {
			PolicyDescriptor policy = sync
					? new PolicyDescriptor("terms-v1", "privacy-v1", "terms_tag", "privacy_tag")
					: new PolicyDescriptor(null, null, null, null);
			String actual = adapter(sync).authorizationUrl(channel,
					new AuthorizationRequest(state, challenge, policy));
			assertSensitiveEquals(actual, base() + "/oauth/authorize?client_id=rest-key"
					+ "&redirect_uri=http%3A%2F%2F127.0.0.1%3A18080%2Fapi%2Fv1%2Fauth%2Fkakao%2Fcallback"
					+ "&response_type=code&scope=account_email%2Cprofile_nickname"
					+ (sync ? "&service_terms=terms_tag%2Cprivacy_tag" : "")
					+ "&state=" + state + "&code_challenge=" + challenge
					+ "&code_challenge_method=S256");
		}
	}

	@Test
	void authorizationRequestMustMatchCanonicalStateChallengeAndRuntimePolicy() {
		String state = LoginProtocol.opaque32(bytes(21));
		String challenge = LoginProtocol.opaque32(bytes(22));
		PolicyDescriptor absent = new PolicyDescriptor(null, null, null, null);

		assertThatThrownBy(() -> adapter(false).authorizationUrl(
				new AuthorizationRequest("short", challenge, absent)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> adapter(false).authorizationUrl(
				new AuthorizationRequest(state, "short", absent)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> adapter(false).authorizationUrl(
				new AuthorizationRequest(state, challenge,
						new PolicyDescriptor("terms-v1", "privacy-v1", "terms_tag",
								"privacy_tag"))))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> adapter(true).authorizationUrl(
				new AuthorizationRequest(state, challenge,
						new PolicyDescriptor("terms-v1", "privacy-v1", "wrong",
								"privacy_tag"))))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void tokenProfileAndOptionalTermsUseExactBoundedWireAndProof() {
		respond("/oauth/token", 200,
				"{\"token_type\":\"bearer\",\"access_token\":\"provider-token\"}");
		respond("/v2/user/me", 200,
				"{\"id\":42,\"connected_at\":\"2026-08-31T00:00:00Z\","
						+ "\"synched_at\":\"2026-08-31T00:00:01Z\","
						+ "\"kakao_account\":{\"profile_nickname_needs_agreement\":false,"
						+ "\"has_email\":true,\"email_needs_agreement\":false,"
						+ "\"is_email_valid\":true,\"is_email_verified\":true,"
						+ "\"email\":\"user@example.test\",\"profile\":{"
						+ "\"nickname\":\"Pin Pop\",\"is_default_nickname\":false}}}");
		respond("/v2/user/service_terms", 200,
				"{\"id\":42,\"service_terms\":["
						+ "{\"tag\":\"terms_tag\",\"required\":true,\"agreed\":true,"
						+ "\"revocable\":false,\"agreed_at\":\"2026-08-20T00:00:00Z\","
						+ "\"agreed_by\":\"KAUTH\"},"
						+ "{\"tag\":\"privacy_tag\",\"required\":true,\"agreed\":true,"
						+ "\"revocable\":true,\"agreed_at\":\"2026-08-20T00:00:01Z\","
						+ "\"agreed_by\":\"KAUTH\"}]}");

		String verifier = LoginProtocol.opaque32(bytes(3));
		try (var interaction = adapter(true).exchangeAndReadProfile("authorization-code",
				verifier, Duration.ofSeconds(9))) {
			assertSensitiveEquals(interaction.profile().subject(), new ProviderSubject("42"));
			assertSensitiveEquals(interaction.profile().email(), "user@example.test");
			assertSensitiveEquals(interaction.profile().nickname(), "Pin Pop");
			var proof = interaction.readCurrentPolicy(new PolicyRequest(
					new ProviderSubject("42"), "terms_tag", "privacy_tag",
					Duration.ofSeconds(3)));
			assertThat(proof.outcome()).isEqualTo(PolicyOutcome.EXACT_PROOF);
			assertSensitiveEquals(proof.termsAgreedAt(),
					Instant.parse("2026-08-20T00:00:00Z"));
		}

		assertThat(this.requests).hasSize(3);
		RecordedRequest token = this.requests.get(0);
		assertThat(token.method()).isEqualTo("POST");
		assertSensitiveEquals(token.pathAndQuery(), "/oauth/token");
		assertThat(token.contentType())
				.isEqualTo("application/x-www-form-urlencoded;charset=utf-8");
		assertThat(token.acceptEncoding()).isEqualTo("identity");
		assertSensitiveEquals(token.body(), "grant_type=authorization_code&client_id=rest-key"
				+ "&redirect_uri=http%3A%2F%2F127.0.0.1%3A18080%2Fapi%2Fv1%2Fauth%2Fkakao%2Fcallback"
				+ "&code=authorization-code&code_verifier=" + verifier
				+ "&client_secret=client-secret");

		RecordedRequest profile = this.requests.get(1);
		assertSensitiveEquals(profile.pathAndQuery(), "/v2/user/me");
		assertSensitiveEquals(profile.authorization(), "Bearer provider-token");
		assertSensitiveEquals(profile.body(),
				"property_keys=%5B%22id%22%2C%22kakao_account.email%22%2C%22kakao_account.profile%22%5D");

		RecordedRequest terms = this.requests.get(2);
		assertThat(terms.method()).isEqualTo("GET");
		assertSensitiveEquals(terms.pathAndQuery(),
				"/v2/user/service_terms?result=app_service_terms&tags=terms_tag%2Cprivacy_tag");
		assertThat(terms.contentType()).isNull();
		assertThat(terms.body().isEmpty()).isTrue();
	}

	@Test
	void everyProviderCallUsesTheExactThreeSecondTimeoutAtFullBudget() {
		List<HttpRequest> captured = new ArrayList<>();
		AtomicLong ticker = new AtomicLong();
		HttpClient client = scriptedClient(captured,
				"{\"token_type\":\"bearer\",\"access_token\":\"provider-token\"}",
				profileJson("Pin Pop"), "{\"id\":42,\"service_terms\":[]}");

		try (var interaction = adapter(true, ticker::get, client)
				.exchangeAndReadProfile("authorization-code",
						LoginProtocol.opaque32(bytes(29)), Duration.ofSeconds(9))) {
			assertThat(interaction.readCurrentPolicy(policyRequest()).outcome())
					.isEqualTo(PolicyOutcome.NO_PROOF);
		}

		assertThat(captured.size()).isEqualTo(3);
		assertSensitiveEquals(captured.get(0).uri().getPath(), "/oauth/token");
		assertSensitiveEquals(captured.get(1).uri().getPath(), "/v2/user/me");
		assertSensitiveEquals(captured.get(2).uri().getPath(),
				"/v2/user/service_terms");
		for (HttpRequest request : captured) {
			Duration timeout = request.timeout().orElse(Duration.ZERO);
			assertThat(timeout.compareTo(Duration.ofSeconds(3)) <= 0).isTrue();
			assertThat(timeout.equals(Duration.ofSeconds(3))).isTrue();
		}
	}

	@Test
	void aggregateBudgetExpiryPreventsAnyAdditionalProviderCall() {
		List<HttpRequest> captured = new ArrayList<>();
		AtomicLong ticker = new AtomicLong();
		HttpClient client = scriptedClient(captured,
				"{\"token_type\":\"bearer\",\"access_token\":\"provider-token\"}",
				profileJson("Pin Pop"));

		try (var interaction = adapter(true, ticker::get, client)
				.exchangeAndReadProfile("authorization-code",
						LoginProtocol.opaque32(bytes(30)), Duration.ofSeconds(9))) {
			assertThat(captured.size()).isEqualTo(2);
			ticker.set(Duration.ofSeconds(9).toNanos());
			assertThat(interaction.readCurrentPolicy(policyRequest()).outcome())
					.isEqualTo(PolicyOutcome.UNAVAILABLE);
			assertThat(captured.size()).isEqualTo(2);
		}
	}

	@Test
	void profileAcceptsEveryOptionalSubsetAndIgnoresEveryOptionalValueShape() {
		List<OptionalProfileField> optionalFields = optionalProfileFields();
		for (int mask = 0; mask < (1 << optionalFields.size()); mask++) {
			List<String> rootFields = validRootFields();
			List<String> accountFields = validAccountFields();
			for (int index = 0; index < optionalFields.size(); index++) {
				if ((mask & (1 << index)) != 0) {
					addOptionalField(rootFields, accountFields,
							optionalFields.get(index), optionalFields.get(index).typicalValue());
				}
			}
			assertProfileAccepted(profileJson(rootFields, accountFields));
		}

		for (OptionalProfileField field : optionalFields) {
			for (String value : List.of("null", "\"scalar\"", "42", "true",
					"{\"nested\":true}", "[1,2]")) {
				List<String> rootFields = validRootFields();
				List<String> accountFields = validAccountFields();
				addOptionalField(rootFields, accountFields, field, value);
				assertProfileAccepted(profileJson(rootFields, accountFields));
			}
		}
	}

	@Test
	void profileRejectsMissingRequiredUnknownAndDuplicateFieldsWithoutRetry() {
		List<String> invalidProfiles = new ArrayList<>();
		invalidProfiles.add(profileJson(List.of(), validAccountFields()));
		invalidProfiles.add(jsonObject(validRootFields()));

		for (int index = 0; index < validAccountFields().size(); index++) {
			List<String> missingAccountField = validAccountFields();
			missingAccountField.remove(index);
			invalidProfiles.add(profileJson(validRootFields(), missingAccountField));
		}

		List<String> unknownRoot = validRootFields();
		unknownRoot.add("\"unknown_root\":true");
		invalidProfiles.add(profileJson(unknownRoot, validAccountFields()));
		List<String> unknownAccount = validAccountFields();
		unknownAccount.add("\"unknown_account\":true");
		invalidProfiles.add(profileJson(validRootFields(), unknownAccount));

		List<String> duplicateRoot = validRootFields();
		duplicateRoot.add("\"id\":43");
		invalidProfiles.add(profileJson(duplicateRoot, validAccountFields()));
		List<String> duplicateAccount = validAccountFields();
		duplicateAccount.add("\"email\":\"other@example.test\"");
		invalidProfiles.add(profileJson(validRootFields(), duplicateAccount));
		for (OptionalProfileField field : optionalProfileFields()) {
			List<String> misplacedRootFields = validRootFields();
			List<String> misplacedAccountFields = validAccountFields();
			(field.level() == ProfileLevel.ROOT ? misplacedAccountFields : misplacedRootFields).add(
					"\"" + field.name() + "\":" + field.typicalValue());
			invalidProfiles.add(profileJson(misplacedRootFields, misplacedAccountFields));

			List<String> duplicateRootFields = validRootFields();
			List<String> duplicateAccountFields = validAccountFields();
			addOptionalField(duplicateRootFields, duplicateAccountFields, field,
					field.typicalValue());
			addOptionalField(duplicateRootFields, duplicateAccountFields, field,
					field.typicalValue());
			invalidProfiles.add(profileJson(duplicateRootFields, duplicateAccountFields));
		}

		for (String nested : List.of("{}", "null", "[]", "42", "\"profile\"",
				"{\"nickname\":\"Pin Pop\",\"nickname\":\"Other\"}",
				"{\"nickname\":\"Pin Pop\",\"is_default_nickname\":true,\"is_default_nickname\":false}")) {
			invalidProfiles.add(profileWithAccountField("profile", nested));
		}
		for (String rejected : List.of("name", "name_needs_agreement", "nickname",
				"profile_image_url", "thumbnail_image_url", "is_default_image", "unknown")) {
			List<String> account = validAccountFields();
			account.add("\"" + rejected + "\":true");
			invalidProfiles.add(profileJson(validRootFields(), account));
			invalidProfiles.add(profileWithAccountField("profile",
					"{\"nickname\":\"Pin Pop\",\"" + rejected + "\":true}"));
		}

		for (String profile : invalidProfiles) {
			assertProfileRejected(profile);
		}
	}

	@Test
	void profilePreservesConsumedFieldTypeValueAndLengthValidation() {
		assertProfileAccepted(profileJson(List.of("\"id\":" + Long.MAX_VALUE),
				validAccountFields()), Long.toString(Long.MAX_VALUE),
				"user@example.test", "Pin Pop");
		String maximumEmail = "a".repeat(254);
		assertProfileAccepted(profileWithAccountField("email",
				"\"" + maximumEmail + "\""), "42", maximumEmail, "Pin Pop");
		String maximumNicknameBytes = "😀".repeat(75);
		assertProfileAccepted(profileWithNickname(
				"\"" + maximumNicknameBytes + "\""), "42", "user@example.test",
				maximumNicknameBytes);

		List<String> invalidProfiles = new ArrayList<>();
		invalidProfiles.addAll(List.of("null", "42", "[]"));
		for (String id : List.of("null", "\"42\"", "true", "{}", "[]", "42.0",
				"0", "-1", "9223372036854775808")) {
			invalidProfiles.add(profileJson(List.of("\"id\":" + id),
					validAccountFields()));
		}
		for (String account : List.of("null", "\"account\"", "[]")) {
			invalidProfiles.add(jsonObject(List.of("\"id\":42",
					"\"kakao_account\":" + account)));
		}

		for (String field : List.of("email_needs_agreement", "is_email_valid",
				"is_email_verified", "profile_nickname_needs_agreement")) {
			String wrongLiteral = field.equals("is_email_valid")
					|| field.equals("is_email_verified") ? "false" : "true";
			invalidProfiles.add(profileWithAccountField(field, wrongLiteral));
			invalidProfiles.add(profileWithAccountField(field, "\"boolean\""));
		}

		for (String email : List.of("42", "\"\"", "\" user@example.test\"",
				"\"user@example.test \"", "\"user\\u0000@example.test\"",
				"\"" + "a".repeat(255) + "\"")) {
			invalidProfiles.add(profileWithAccountField("email", email));
		}
		for (String name : List.of("42", "\"\"", "\" Pin Pop\"", "\"Pin Pop \"",
				"\"Pin\\u0000Pop\"", "\"" + "😀".repeat(76) + "\"",
				"\"" + "é".repeat(101) + "\"")) {
			invalidProfiles.add(profileWithNickname(name));
		}

		for (String profile : invalidProfiles) {
			assertProfileRejected(profile);
		}
	}

	@Test
	void availabilityStatusOnlyWinsForProtocolCompliantBoundedResponses() {
		respond("/oauth/token", new StubResponse(503, "text/plain", null, "down"));
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(4)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class,
						failure -> assertThat(failure.kind()).isEqualTo(FailureKind.UNAVAILABLE));

		this.requests.clear();
		respond("/oauth/token", new StubResponse(503, "text/plain", "gzip",
				"down"));
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(4)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class,
						failure -> assertThat(failure.kind())
								.isEqualTo(FailureKind.UNSAFE_PROTOCOL));

		this.requests.clear();
		respond("/oauth/token", new StubResponse(503, "text/plain", null,
				"x".repeat(16 * 1024 + 1)));
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(4)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class,
						failure -> assertThat(failure.kind())
								.isEqualTo(FailureKind.UNSAFE_PROTOCOL));

		this.requests.clear();
		validToken();
		respond("/v2/user/me", new StubResponse(503, "text/plain", "gzip", "down"));
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(4)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class,
						failure -> {
							assertThat(failure.stage()).isEqualTo(FailureStage.PROFILE);
							assertThat(failure.kind()).isEqualTo(FailureKind.UNSAFE_PROTOCOL);
						});

		this.requests.clear();
		respond("/oauth/token", new StubResponse(200, "application/json", "gzip",
				"{\"token_type\":\"bearer\",\"access_token\":\"secret\"}"));
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(5)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class,
						failure -> assertThat(failure.kind()).isEqualTo(FailureKind.UNSAFE_PROTOCOL));
	}

	@Test
	void tokenAndProfileProtocolFailuresAreTerminalAndNeverRetried() {
		respond("/oauth/token", 200,
				"{\"token_type\":\"bearer\",\"access_token\":\"secret\",\"id_token\":\"oidc\"}");
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(6)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class,
						failure -> {
							assertThat(failure.stage()).isEqualTo(FailureStage.TOKEN);
							assertThat(failure.kind()).isEqualTo(FailureKind.UNSAFE_PROTOCOL);
						});
		assertThat(this.requests).hasSize(1);

		this.requests.clear();
		validToken();
		respond("/v2/user/me", 200,
				"{\"id\":42,\"kakao_account\":{\"email_needs_agreement\":false,"
						+ "\"is_email_valid\":true,\"is_email_verified\":true,"
						+ "\"email\":\"user@example.test\",\"profile_nickname_needs_agreement\":false,"
						+ "\"profile\":{\"nickname\":\" Pin Pop\"}}}");
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(7)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class,
						failure -> {
							assertThat(failure.stage()).isEqualTo(FailureStage.PROFILE);
							assertThat(failure.kind()).isEqualTo(FailureKind.UNSAFE_PROTOCOL);
						});
		assertThat(this.requests).hasSize(2);
	}

	@Test
	void profileAllowsUnicodeScalarsButRejectsSurrogatesAndEdgeSpaceCharacters() {
		validToken();
		profile("Pin 😀");
		try (var interaction = adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(23)), Duration.ofSeconds(9))) {
			assertSensitiveEquals(interaction.profile().nickname(), "Pin 😀");
		}

		for (String encodedName : List.of("\\uD800", "\\uDC00", "\\u00A0Pin Pop",
				"Pin Pop\\u00A0")) {
			this.requests.clear();
			validToken();
			respond("/v2/user/me", 200, profileJson(encodedName));
			assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
					LoginProtocol.opaque32(bytes(24)), Duration.ofSeconds(9)))
					.isInstanceOfSatisfying(ProviderFailure.class,
							failure -> assertThat(failure.kind())
									.isEqualTo(FailureKind.UNSAFE_PROTOCOL));
		}
	}

	@Test
	void optionalTermsAvailabilityAndProtocolFailuresAreAlwaysNonProof() {
		validToken();
		validProfile();
		respond("/v2/user/service_terms", new StubResponse(503, "text/plain", "gzip",
				"down"));
		try (var interaction = adapter(true).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(8)), Duration.ofSeconds(9))) {
			assertThat(interaction.readCurrentPolicy(policyRequest()).outcome())
					.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		}

		this.requests.clear();
		validToken();
		validProfile();
		respond("/v2/user/service_terms", new StubResponse(503, "text/plain", null,
				"x".repeat(16 * 1024 + 1)));
		try (var interaction = adapter(true).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(9)), Duration.ofSeconds(9))) {
			assertThat(interaction.readCurrentPolicy(policyRequest()).outcome())
					.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		}

		this.requests.clear();
		validToken();
		validProfile();
		respond("/v2/user/service_terms", new StubResponse(503, "text/plain", null,
				"down"));
		try (var interaction = adapter(true).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(9)), Duration.ofSeconds(9))) {
			assertThat(interaction.readCurrentPolicy(policyRequest()).outcome())
					.isEqualTo(PolicyOutcome.UNAVAILABLE);
		}

		this.requests.clear();
		validToken();
		validProfile();
		respond("/v2/user/service_terms", 200, "{malformed");
		try (var interaction = adapter(true).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(9)), Duration.ofSeconds(9))) {
			assertThat(interaction.readCurrentPolicy(policyRequest()).outcome())
					.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		}
		assertThat(this.requests).hasSize(3);
	}

	@Test
	void optionalTermsSeparatesSafeNoProofFromStructuralProtocolFailure() {
		assertThat(policyRootOutcome("{\"id\":42}"))
				.isEqualTo(PolicyOutcome.NO_PROOF);
		assertThat(policyOutcome("[]")).isEqualTo(PolicyOutcome.NO_PROOF);
		assertThat(policyOutcome("[" + term("terms_tag", true, true, true, "KAUTH")
				+ "]")).isEqualTo(PolicyOutcome.NO_PROOF);
		assertThat(policyOutcome("[42]")).isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		assertThat(policyOutcome("[" + term("terms_tag", true, true, true, "KAUTH")
				+ "," + term("terms_tag", true, true, true, "KAUTH") + "]"))
				.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		assertThat(policyOutcome("[" + term("unknown", true, true, true, "KAUTH")
				+ "]")).isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		assertThat(policyOutcome("[" + term("terms_tag", true, true, true, "KAUTH")
				+ "," + term("privacy_tag", true, true, true, "KAUTH") + ","
				+ term("extra", true, true, true, "KAUTH") + "]"))
				.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		assertThat(policyOutcome("[" + term("terms_tag", true, true, true, "KAPI")
				+ "," + malformedPrivacyTerm() + "]"))
				.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		assertThat(policyOutcome("[" + term("terms_tag", true, true, true, "KAPI")
				+ "," + term("privacy_tag", true, true, true, "KAUTH") + "]"))
				.isEqualTo(PolicyOutcome.NO_PROOF);
		assertThat(policyOutcome("[" + term("terms_tag", true, true, true, "OTHER")
				+ "," + term("privacy_tag", true, true, true, "KAUTH") + "]"))
				.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		assertThat(policyOutcome("[" + termWithoutProof("terms_tag", true, false, false)
				+ "," + termWithoutProof("privacy_tag", true, false, false) + "]"))
				.isEqualTo(PolicyOutcome.NO_PROOF);
		assertThat(policyOutcome("[" + termWithoutProof("terms_tag", false, true, true)
				+ "," + termWithoutProof("privacy_tag", false, true, true) + "]"))
				.isEqualTo(PolicyOutcome.NO_PROOF);
		assertThat(policyOutcome("[" + termWithoutProof("terms_tag", true, true, true)
				+ "," + term("privacy_tag", true, true, true, "KAUTH") + "]"))
				.isEqualTo(PolicyOutcome.NO_PROOF);
		assertThat(policyOutcome("[" + termWithoutAgreedBy("terms_tag")
				+ "," + term("privacy_tag", true, true, true, "KAUTH") + "]"))
				.isEqualTo(PolicyOutcome.NO_PROOF);
		assertThat(policyOutcome("[" + termWithInvalidAgreedAt("terms_tag")
				+ "," + term("privacy_tag", true, true, true, "KAUTH") + "]"))
				.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		assertThat(policyOutcome("[" + termWithInvalidAgreedByType("terms_tag")
				+ "," + term("privacy_tag", true, true, true, "KAUTH") + "]"))
				.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
		assertThat(policyOutcome("[" + termWithoutProof("terms_tag", true, false, false)
				+ "," + malformedPrivacyTerm() + "]"))
				.isEqualTo(PolicyOutcome.UNSAFE_PROTOCOL);
	}

	@Test
	void noPolicyAdvisoryBudgetExpiresAtSixSecondsWhileCloseAlwaysErases() {
		validToken();
		validProfile();
		AtomicLong ticker = new AtomicLong();
		var interaction = adapter(false, ticker::get).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(25)), Duration.ofSeconds(9));
		interaction.profile();
		ticker.set(Duration.ofSeconds(6).toNanos());

		assertThatThrownBy(interaction::advisoryBudget)
				.isInstanceOfSatisfying(ProviderFailure.class,
						failure -> {
							assertThat(failure.stage()).isEqualTo(FailureStage.PROFILE);
							assertThat(failure.kind()).isEqualTo(FailureKind.UNAVAILABLE);
						});
		interaction.close();
		assertThatThrownBy(interaction::profile)
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void subscriberAbortErasesPartialBytesAndRejectsEveryLateSignal() {
		BoundedLoginResponseSubscriber subscriber = new BoundedLoginResponseSubscriber(32);
		AtomicBoolean cancelled = new AtomicBoolean();
		Flow.Subscription subscription = new Flow.Subscription() {
			@Override
			public void request(long count) {
			}

			@Override
			public void cancel() {
				cancelled.set(true);
			}
		};
		subscriber.onSubscribe(subscription);
		subscriber.onNext(List.of(ByteBuffer.wrap("partial-secret".getBytes(
				StandardCharsets.US_ASCII))));
		assertThat(subscriber.bufferIsZeroed()).isFalse();

		subscriber.abortAndErase();
		subscriber.onNext(List.of(ByteBuffer.wrap("late-secret".getBytes(
				StandardCharsets.US_ASCII))));
		subscriber.onComplete();

		assertThat(cancelled.get()).isTrue();
		assertThat(subscriber.bufferIsZeroed()).isTrue();
		assertThat(subscriber.getBody().toCompletableFuture()).isCompletedExceptionally();
	}

	@Test
	void timeoutBeforeSubscriberInstallStillRejectsAndErasesEveryLateByte() {
		JdkKakaoLoginAdapter.SubscriberSlot slot = new JdkKakaoLoginAdapter.SubscriberSlot();
		slot.abort();
		BoundedLoginResponseSubscriber subscriber = new BoundedLoginResponseSubscriber(32);
		slot.install(subscriber);
		AtomicBoolean cancelled = new AtomicBoolean();
		subscriber.onSubscribe(new Flow.Subscription() {
			@Override
			public void request(long count) {
			}

			@Override
			public void cancel() {
				cancelled.set(true);
			}
		});
		subscriber.onNext(List.of(ByteBuffer.wrap("late-secret".getBytes(
				StandardCharsets.US_ASCII))));

		assertThat(cancelled.get()).isTrue();
		assertThat(subscriber.bufferIsZeroed()).isTrue();
		assertThat(subscriber.getBody().toCompletableFuture()).isCompletedExceptionally();
	}

	@Test
	void timeoutRaceErasesAnAlreadyCompletedResponseBody() {
		byte[] secret = "provider-secret".getBytes(StandardCharsets.US_ASCII);
		@SuppressWarnings("unchecked")
		HttpResponse<byte[]> response = mock(HttpResponse.class);
		when(response.body()).thenReturn(secret);
		CompletableFuture<HttpResponse<byte[]>> completed =
				CompletableFuture.completedFuture(response);

		JdkKakaoLoginAdapter.abort(completed, new JdkKakaoLoginAdapter.SubscriberSlot());

		assertThat(allBytesAreZero(secret)).isTrue();
	}

	@Test
	void timeoutAfterSubscriberCompletionErasesTheDeliveredBodyBeforeOuterResponse() {
		BoundedLoginResponseSubscriber subscriber = new BoundedLoginResponseSubscriber(32);
		subscriber.onSubscribe(new Flow.Subscription() {
			@Override
			public void request(long count) {
			}

			@Override
			public void cancel() {
			}
		});
		subscriber.onNext(List.of(ByteBuffer.wrap("provider-secret".getBytes(
				StandardCharsets.US_ASCII))));
		subscriber.onComplete();
		byte[] delivered = subscriber.getBody().toCompletableFuture().join();

		subscriber.abortAndErase();

		assertThat(allBytesAreZero(delivered)).isTrue();
		assertThat(subscriber.bufferIsZeroed()).isTrue();
	}

	@Test
	void providerEntityCapsRejectTheFirstOverflowWithoutRetry() {
		respond("/oauth/token", 200, "x".repeat(16 * 1024 + 1));

		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(10)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class,
						failure -> assertThat(failure.kind())
								.isEqualTo(FailureKind.UNSAFE_PROTOCOL));
		assertThat(this.requests).hasSize(1);

		this.requests.clear();
		validToken();
		respond("/v2/user/me", 200, "x".repeat(32 * 1024 + 1));
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(31)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class, failure -> {
					assertThat(failure.stage()).isEqualTo(FailureStage.PROFILE);
					assertThat(failure.kind()).isEqualTo(FailureKind.UNSAFE_PROTOCOL);
				});
		assertThat(this.requests).hasSize(2);
	}


    private JdkKakaoLoginAdapter nativeAdapter() {
        return new JdkKakaoLoginAdapter(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                new ProviderSettings("rest-key", "client-secret", "https://web.test/callback", "https://api.test/callback",
                        new PolicyDescriptor(null, null, null, null), URI.create(base()+"/oauth/authorize"),
                        URI.create(base()+"/oauth/token"), URI.create(base()+"/v2/user/me"),
                        URI.create(base()+"/v2/user/service_terms"), "42", URI.create(base()+"/v1/user/access_token_info")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"id\":42,\"app_id\":42,\"expires_in\":3600}",
            "{\"expiresInMillis\":3600000,\"id\":42,\"expires_in\":3600,\"app_id\":42,\"appId\":42}"
    })
    void nativeProofChecksAppExpiryAndMatchingSubjectWithoutCodeExchange(String tokenInfo) {
        respond("/v1/user/access_token_info", 200, tokenInfo);
        validProfile();
        try (var interaction = nativeAdapter().verifyNativeAccessToken("native-proof", Duration.ofSeconds(9))) {
            assertSensitiveEquals(interaction.profile().subject(), new ProviderSubject("42"));
        }
        assertThat(this.requests).hasSize(2);
        assertSensitiveEquals(this.requests.get(0).method(), "GET");
        assertSensitiveEquals(this.requests.get(0).pathAndQuery(), "/v1/user/access_token_info");
        assertSensitiveEquals(this.requests.get(0).authorization(), "Bearer native-proof");
        assertSensitiveEquals(this.requests.get(1).pathAndQuery(), "/v2/user/me");
    }

    @Test void nativeProofRejectsInvalidTokenInfoBeforeProfile() {
        for (String body : List.of(
                "{\"id\":42,\"app_id\":43,\"expires_in\":3600,\"appId\":42}",
                "{\"id\":0,\"app_id\":42,\"expires_in\":3600}",
                "{\"id\":\"42\",\"app_id\":42,\"expires_in\":3600}",
                "{\"id\":42,\"app_id\":42,\"expires_in\":0}",
                "{\"id\":42,\"app_id\":42,\"expires_in\":-1}",
                "{\"id\":42,\"app_id\":42,\"expires_in\":2147483648}",
                "{\"id\":42,\"app_id\":42,\"expires_in\":3600,\"unknown\":true}",
                "{\"id\":42,\"appId\":42,\"expires_in\":3600}",
                "{\"id\":42,\"app_id\":42,\"expiresInMillis\":3600000}")) {
            this.requests.clear(); respond("/v1/user/access_token_info", 200, body);
            assertThatThrownBy(() -> nativeAdapter().verifyNativeAccessToken("native-proof", Duration.ofSeconds(9)))
                    .isInstanceOf(com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.NativeCredentialInvalid.class);
            assertThat(this.requests).hasSize(1);
        }
    }

    @Test void nativeProofRejectsMismatchedProfileAndBoundsMalformedOrUnavailableProvider() {
        validProfile();
        respond("/v1/user/access_token_info", 200, "{\"id\":43,\"app_id\":42,\"expires_in\":3600}");
        assertThatThrownBy(() -> nativeAdapter().verifyNativeAccessToken("native-proof", Duration.ofSeconds(9)))
                .isInstanceOf(com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.NativeCredentialInvalid.class);
        for (int status : List.of(429, 500)) {
            respond("/v1/user/access_token_info", status, "{}");
            assertThatThrownBy(() -> nativeAdapter().verifyNativeAccessToken("native-proof", Duration.ofSeconds(9)))
                    .isInstanceOfSatisfying(ProviderFailure.class, failure -> assertThat(failure.kind()).isEqualTo(FailureKind.UNAVAILABLE));
        }
        for (String body : List.of("{", "x".repeat(17000), "{\"id\":42,\"id\":43}")) {
            respond("/v1/user/access_token_info", 200, body);
            assertThatThrownBy(() -> nativeAdapter().verifyNativeAccessToken("native-proof", Duration.ofSeconds(9)))
                    .isInstanceOf(ProviderFailure.class);
        }
    }

	private void validToken() {
		respond("/oauth/token", 200,
				"{\"token_type\":\"bearer\",\"access_token\":\"provider-token\"}");
	}

	private void validProfile() {
		profile("Pin Pop");
	}

	private void profile(String encodedName) {
		respond("/v2/user/me", 200, profileJson(encodedName));
	}

	private static String profileJson(String encodedName) {
		return profileJson(validRootFields(),
				validAccountFields("\"" + encodedName + "\""));
	}

	private void assertProfileAccepted(String profile) {
		assertProfileAccepted(profile, "42", "user@example.test", "Pin Pop");
	}

	private void assertProfileAccepted(String profile, String subject, String email,
			String name) {
		this.requests.clear();
		validToken();
		respond("/v2/user/me", 200, profile);
		try (var interaction = adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(27)), Duration.ofSeconds(9))) {
			assertSensitiveEquals(interaction.profile().subject(),
					new ProviderSubject(subject));
			assertSensitiveEquals(interaction.profile().email(), email);
			assertSensitiveEquals(interaction.profile().nickname(), name);
		}
		assertThat(this.requests).hasSize(2);
	}

	private void assertProfileRejected(String profile) {
		this.requests.clear();
		validToken();
		respond("/v2/user/me", 200, profile);
		assertThatThrownBy(() -> adapter(false).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(28)), Duration.ofSeconds(9)))
				.isInstanceOfSatisfying(ProviderFailure.class, failure -> {
					assertThat(failure.stage()).isEqualTo(FailureStage.PROFILE);
					assertThat(failure.kind()).isEqualTo(FailureKind.UNSAFE_PROTOCOL);
				});
		assertThat(this.requests).hasSize(2);
	}

	private static String profileWithNickname(String encodedNickname) {
		return profileWithAccountField("profile", "{\"nickname\":" + encodedNickname + "}");
	}

	private static String profileWithAccountField(String name, String value) {
		List<String> accountFields = validAccountFields();
		String prefix = "\"" + name + "\":";
		for (int index = 0; index < accountFields.size(); index++) {
			if (accountFields.get(index).startsWith(prefix)) {
				accountFields.set(index, prefix + value);
				return profileJson(validRootFields(), accountFields);
			}
		}
		throw new IllegalArgumentException("unknown account field");
	}

	private static String profileJson(List<String> rootFields,
			List<String> accountFields) {
		List<String> fields = new ArrayList<>(rootFields);
		fields.add("\"kakao_account\":" + jsonObject(accountFields));
		return jsonObject(fields);
	}

	private static String jsonObject(List<String> fields) {
		return "{" + String.join(",", fields) + "}";
	}

	private static List<String> validRootFields() {
		return new ArrayList<>(List.of("\"id\":42"));
	}

	private static List<String> validAccountFields() {
		return validAccountFields("\"Pin Pop\"");
	}

	private static List<String> validAccountFields(String name) {
		return new ArrayList<>(List.of("\"email_needs_agreement\":false",
				"\"is_email_valid\":true", "\"is_email_verified\":true",
				"\"email\":\"user@example.test\"", "\"profile_nickname_needs_agreement\":false",
				"\"profile\":{\"nickname\":" + name + "}"));
	}

	private static List<OptionalProfileField> optionalProfileFields() {
		return List.of(new OptionalProfileField(ProfileLevel.ROOT, "connected_at",
				"\"2026-08-31T00:00:00Z\""),
				new OptionalProfileField(ProfileLevel.ROOT, "synched_at",
						"\"2026-08-31T00:00:01Z\""),
				new OptionalProfileField(ProfileLevel.PROFILE, "is_default_nickname",
						"true"),
				new OptionalProfileField(ProfileLevel.ACCOUNT, "has_email", "true"));
	}

	private static void addOptionalField(List<String> rootFields,
			List<String> accountFields, OptionalProfileField field, String value) {
		String entry = "\"" + field.name() + "\":" + value;
		if (field.level() == ProfileLevel.PROFILE) {
			for (int index = 0; index < accountFields.size(); index++) {
				String current = accountFields.get(index);
				if (current.startsWith("\"profile\":")) {
					accountFields.set(index, current.substring(0, current.length() - 1)
							+ "," + entry + "}");
					return;
				}
			}
			throw new IllegalArgumentException("missing profile fixture");
		}
		(field.level() == ProfileLevel.ROOT ? rootFields : accountFields).add(entry);
	}

	private PolicyOutcome policyOutcome(String items) {
		return policyRootOutcome("{\"id\":42,\"service_terms\":" + items + "}");
	}

	private PolicyOutcome policyRootOutcome(String root) {
		this.requests.clear();
		validToken();
		validProfile();
		respond("/v2/user/service_terms", 200, root);
		try (var interaction = adapter(true).exchangeAndReadProfile("code",
				LoginProtocol.opaque32(bytes(26)), Duration.ofSeconds(9))) {
			return interaction.readCurrentPolicy(policyRequest()).outcome();
		}
	}

	private static String term(String tag, boolean required, boolean agreed,
			boolean revocable, String agreedBy) {
		return "{\"tag\":\"" + tag + "\",\"required\":" + required
				+ ",\"agreed\":" + agreed + ",\"revocable\":" + revocable
				+ ",\"agreed_at\":\"2026-08-20T00:00:00Z\",\"agreed_by\":\""
				+ agreedBy + "\"}";
	}

	private static String termWithoutProof(String tag, boolean required, boolean agreed,
			boolean revocable) {
		return "{\"tag\":\"" + tag + "\",\"required\":" + required
				+ ",\"agreed\":" + agreed + ",\"revocable\":" + revocable + "}";
	}

	private static String termWithoutAgreedBy(String tag) {
		return "{\"tag\":\"" + tag + "\",\"required\":true,\"agreed\":true,"
				+ "\"revocable\":false,\"agreed_at\":\"2026-08-20T00:00:00Z\"}";
	}

	private static String termWithInvalidAgreedAt(String tag) {
		return "{\"tag\":\"" + tag + "\",\"required\":true,\"agreed\":true,"
				+ "\"revocable\":false,\"agreed_at\":\"not-an-instant\","
				+ "\"agreed_by\":\"KAUTH\"}";
	}

	private static String termWithInvalidAgreedByType(String tag) {
		return "{\"tag\":\"" + tag + "\",\"required\":true,\"agreed\":true,"
				+ "\"revocable\":false,\"agreed_at\":\"2026-08-20T00:00:00Z\","
				+ "\"agreed_by\":42}";
	}

	private static String malformedPrivacyTerm() {
		return "{\"tag\":\"privacy_tag\",\"required\":\"true\","
				+ "\"agreed\":true,\"revocable\":false,"
				+ "\"agreed_at\":\"2026-08-20T00:00:00Z\",\"agreed_by\":\"KAUTH\"}";
	}

	private static PolicyRequest policyRequest() {
		return new PolicyRequest(new ProviderSubject("42"), "terms_tag",
				"privacy_tag", Duration.ofSeconds(3));
	}

	private JdkKakaoLoginAdapter adapter(boolean sync) {
		return adapter(sync, System::nanoTime);
	}

	private JdkKakaoLoginAdapter adapter(boolean sync, LongSupplier ticker) {
		return adapter(sync, ticker, HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(3))
				.followRedirects(HttpClient.Redirect.NEVER).build());
	}

	private JdkKakaoLoginAdapter adapter(boolean sync, LongSupplier ticker,
			HttpClient client) {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("test");
		environment.setProperty("PINPOP_KAKAO_LOGIN_REST_API_KEY", "rest-key");
		environment.setProperty("PINPOP_KAKAO_LOGIN_APP_ID", "42");
		environment.setProperty("PINPOP_KAKAO_LOGIN_CLIENT_SECRET", "client-secret");
		environment.setProperty("PINPOP_KAKAO_SYNC_TERMS_TAG", "terms_tag");
		environment.setProperty("PINPOP_KAKAO_SYNC_PRIVACY_TAG", "privacy_tag");
		environment.setProperty("pinpop.auth.login.test-authorize-endpoint",
				base() + "/oauth/authorize");
		environment.setProperty("pinpop.auth.login.test-token-endpoint",
				base() + "/oauth/token");
		environment.setProperty("pinpop.auth.login.test-profile-endpoint",
				base() + "/v2/user/me");
		environment.setProperty("pinpop.auth.login.test-terms-endpoint",
				base() + "/v2/user/service_terms");
		AuthRuntimeSettings runtime = new AuthRuntimeSettings(true, true, true, sync,
				false, false, "http://127.0.0.1:18080", "terms-v1", "privacy-v1", "42");
		AuthLoginSettings settings = AuthLoginSettings.from(environment, runtime);
		ProviderSettings providerSettings = new ProviderSettings(settings.restApiKey(),
				settings.clientSecret(), settings.redirectUri(), settings.policyDescriptor(),
				settings.authorizeEndpoint(), settings.tokenEndpoint(),
				settings.profileEndpoint(), settings.termsEndpoint());
		return new JdkKakaoLoginAdapter(client, providerSettings, ticker);
	}

	private static HttpClient scriptedClient(List<HttpRequest> captured,
			String... responseBodies) {
		HttpClient client = mock(HttpClient.class);
		AtomicLong responseIndex = new AtomicLong();
		when(client.sendAsync(any(HttpRequest.class),
				org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
				.thenAnswer(invocation -> {
					HttpRequest request = invocation.getArgument(0);
					captured.add(request);
					int index = Math.toIntExact(responseIndex.getAndIncrement());
					@SuppressWarnings("unchecked")
					HttpResponse<byte[]> response = mock(HttpResponse.class);
					when(response.statusCode()).thenReturn(200);
					when(response.body()).thenReturn(responseBodies[index]
							.getBytes(StandardCharsets.UTF_8));
					return CompletableFuture.completedFuture(response);
				});
		return client;
	}

	private static void assertSensitiveEquals(Object actual, Object expected) {
		assertThat(java.util.Objects.equals(actual, expected)).isTrue();
	}

	private static void assertSensitiveContains(String actual, String expected) {
		assertThat(actual != null && expected != null && actual.contains(expected)).isTrue();
	}

	private static void assertSensitiveExcludes(String actual, String... forbidden) {
		boolean excluded = actual != null;
		for (String value : forbidden) {
			excluded &= value == null || !actual.contains(value);
		}
		assertThat(excluded).isTrue();
	}

	private static AssertionError captureAssertion(Runnable assertion) {
		try {
			assertion.run();
		}
		catch (AssertionError failure) {
			return failure;
		}
		throw new AssertionError("expected assertion failure");
	}

	private static boolean allBytesAreZero(byte[] bytes) {
		for (byte value : bytes) {
			if (value != 0) {
				return false;
			}
		}
		return true;
	}

	private void respond(String path, int status, String body) {
		respond(path, new StubResponse(status, "application/json", null, body));
	}

	private void respond(String path, StubResponse response) {
		this.responses.put(path, response);
	}

	private void handle(HttpExchange exchange) throws IOException {
		byte[] body = exchange.getRequestBody().readAllBytes();
		synchronized (this.requests) {
			this.requests.add(new RecordedRequest(exchange.getRequestMethod(),
					exchange.getRequestURI().toString(), exchange.getRequestHeaders()
							.getFirst("Content-Type"),
					exchange.getRequestHeaders().getFirst("Accept-Encoding"),
					exchange.getRequestHeaders().getFirst("Authorization"),
					new String(body, StandardCharsets.UTF_8)));
		}
		StubResponse response = this.responses.get(exchange.getRequestURI().getPath());
		if (response == null) {
			response = new StubResponse(404, "application/json", null, "{}");
		}
		if (response.contentType() != null) {
			exchange.getResponseHeaders().set("Content-Type", response.contentType());
		}
		if (response.contentEncoding() != null) {
			exchange.getResponseHeaders().set("Content-Encoding", response.contentEncoding());
		}
		byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(response.status(), bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private String base() {
		return "http://127.0.0.1:" + this.server.getAddress().getPort();
	}

	private static byte[] bytes(int seed) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) seed);
		return bytes;
	}

	private enum ProfileLevel { ROOT, ACCOUNT, PROFILE }

	private record OptionalProfileField(ProfileLevel level, String name, String typicalValue) {
	}

	private record StubResponse(int status, String contentType, String contentEncoding,
			String body) {
		@Override
		public String toString() {
			return "StubResponse[status=" + this.status + ", body=<redacted>]";
		}
	}

	private record RecordedRequest(String method, String pathAndQuery, String contentType,
			String acceptEncoding, String authorization, String body) {
		@Override
		public String toString() {
			return "RecordedRequest[method=" + this.method + ", sensitive=<redacted>]";
		}
	}
}
