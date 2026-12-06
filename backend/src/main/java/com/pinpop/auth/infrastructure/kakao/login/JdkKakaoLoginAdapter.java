package com.pinpop.auth.infrastructure.kakao.login;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.FailureStage;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyDescriptor;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderSubject;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Exact one-shot Kakao token/profile and optional service-terms adapter. */
public final class JdkKakaoLoginAdapter implements OAuthLoginProviderPort {

	private static final Duration CALL_TIMEOUT = Duration.ofSeconds(3);

	private static final int TOKEN_CAP = 16 * 1024;

	private static final Set<String> TOKEN_INFO_REQUIRED_FIELDS = Set.of("id", "app_id", "expires_in");

	private static final Set<String> TOKEN_INFO_ALLOWED_FIELDS =
			Set.of("id", "app_id", "expires_in", "appId", "expiresInMillis");

	private static final int PROFILE_CAP = 32 * 1024;

	private static final int TERMS_CAP = 16 * 1024;

	private static final String PROFILE_BODY =
			"property_keys=%5B%22id%22%2C%22kakao_account.email%22%2C%22kakao_account.profile%22%5D";

	private static final Set<String> PROFILE_REQUIRED_FIELDS =
			Set.of("id", "kakao_account");

	private static final Set<String> PROFILE_ALLOWED_FIELDS =
			Set.of("id", "kakao_account", "connected_at", "synched_at");

	private static final Set<String> PROFILE_ACCOUNT_REQUIRED_FIELDS = Set.of(
			"email_needs_agreement", "is_email_valid", "is_email_verified", "email",
			"profile_nickname_needs_agreement", "profile");

	private static final Set<String> PROFILE_ACCOUNT_ALLOWED_FIELDS = Set.of(
			"email_needs_agreement", "is_email_valid", "is_email_verified", "email",
			"profile_nickname_needs_agreement", "profile", "has_email");

	private static final Set<String> PROFILE_NICKNAME_REQUIRED_FIELDS = Set.of("nickname");

	private static final Set<String> PROFILE_NICKNAME_ALLOWED_FIELDS =
			Set.of("nickname", "is_default_nickname");

	private final ObjectMapper mapper = JsonMapper.builder(JsonFactory.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();

	private final HttpClient client;

	private final ProviderSettings settings;

	private final LongSupplier nanoTime;

	public JdkKakaoLoginAdapter(HttpClient client, ProviderSettings settings) {
		this(client, settings, System::nanoTime);
	}

	JdkKakaoLoginAdapter(HttpClient client, ProviderSettings settings,
			LongSupplier nanoTime) {
		if (client == null || settings == null || nanoTime == null) {
			throw new IllegalArgumentException("Kakao login adapter dependencies are required");
		}
		this.client = client;
		this.settings = settings;
		this.nanoTime = nanoTime;
	}

	@Override
	public String authorizationUrl(AuthorizationRequest request) {
		return authorizationUrl(AuthChannel.WEB, request);
	}

	@Override
	public String authorizationUrl(AuthChannel channel, AuthorizationRequest request) {
		if (request == null || !LoginProtocol.canonicalOpaque32(request.state())
				|| !LoginProtocol.canonicalOpaque32(request.pkceChallenge())
				|| !this.settings.policyDescriptor().equals(request.policyDescriptor())) {
			throw new IllegalArgumentException("authorization request is not canonical");
		}
		StringBuilder query = new StringBuilder();
		append(query, "client_id", this.settings.restApiKey());
		append(query, "redirect_uri", this.settings.redirectUri(channel));
		append(query, "response_type", "code");
		append(query, "scope", "account_email,profile_nickname");
		if (request.policyDescriptor().present()) {
			append(query, "service_terms", request.policyDescriptor().termsTag() + ","
					+ request.policyDescriptor().privacyTag());
		}
		append(query, "state", request.state());
		append(query, "code_challenge", request.pkceChallenge());
		append(query, "code_challenge_method", "S256");
		String result = this.settings.authorizeEndpoint() + "?" + query;
		if (result.getBytes(StandardCharsets.UTF_8).length > 2_048) {
			throw new IllegalArgumentException("authorization URL exceeds cap");
		}
		return result;
	}

	@Override
	public ProviderInteraction exchangeAndReadProfile(String authorizationCode,
			String pkceVerifier, Duration budget) {
		return exchangeAndReadProfile(AuthChannel.WEB, authorizationCode, pkceVerifier, budget);
	}

	@Override
	public ProviderInteraction exchangeAndReadProfile(AuthChannel channel,
			String authorizationCode, String pkceVerifier, Duration budget) {
		if (!vchar(authorizationCode, 2_048) || !LoginProtocol.canonicalOpaque32(pkceVerifier)
				|| budget == null || budget.isZero() || budget.isNegative()) {
			throw new ProviderFailure(FailureStage.TOKEN, FailureKind.UNSAFE_PROTOCOL);
		}
		long startedAt = this.nanoTime.getAsLong();
		long deadline = deadline(startedAt, budget, Duration.ofSeconds(9));
		long profileDeadline = Math.min(deadline,
				deadline(startedAt, budget, Duration.ofSeconds(6)));
		String tokenBody = form("grant_type", "authorization_code", "client_id",
				this.settings.restApiKey(), "redirect_uri", this.settings.redirectUri(channel), "code",
				authorizationCode, "code_verifier", pkceVerifier, "client_secret",
				this.settings.clientSecret());
		HttpRequest tokenRequest = HttpRequest.newBuilder(this.settings.tokenEndpoint())
				.timeout(callBudget(profileDeadline, FailureStage.TOKEN))
				.header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
				.header("Accept", "application/json")
				.header("Accept-Encoding", "identity")
				.POST(HttpRequest.BodyPublishers.ofString(tokenBody, StandardCharsets.UTF_8))
				.build();
		HttpResponse<byte[]> tokenResponse = send(tokenRequest, TOKEN_CAP, profileDeadline,
				FailureStage.TOKEN);
		String accessToken;
		try {
			if (tokenResponse.statusCode() == 429 || tokenResponse.statusCode() >= 500) {
				throw new ProviderFailure(FailureStage.TOKEN, FailureKind.UNAVAILABLE);
			}
			if (tokenResponse.statusCode() != 200) {
				throw new ProviderFailure(FailureStage.TOKEN, FailureKind.UNSAFE_PROTOCOL);
			}
				accessToken = parseAccessToken(tokenResponse.body());
		}
		finally {
			Arrays.fill(tokenResponse.body(), (byte) 0);
		}
        return readProfile(accessToken, deadline, profileDeadline, null);
    }

    @Override
    public ProviderInteraction verifyNativeAccessToken(String accessToken, Duration budget) {
        if (!vchar(accessToken, 2048) || budget == null || budget.isNegative() || budget.isZero()
                || this.settings.expectedAppId == null || this.settings.tokenInfoEndpoint == null)
            throw new NativeCredentialInvalid();
        long startedAt = this.nanoTime.getAsLong();
        long deadline = deadline(startedAt, budget, Duration.ofSeconds(9));
        long profileDeadline = Math.min(deadline, deadline(startedAt, budget, Duration.ofSeconds(6)));
        HttpRequest request = HttpRequest.newBuilder(this.settings.tokenInfoEndpoint)
                .timeout(callBudget(profileDeadline, FailureStage.TOKEN))
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept", "application/json").header("Accept-Encoding", "identity").GET().build();
        HttpResponse<byte[]> response = send(request, TOKEN_CAP, profileDeadline, FailureStage.TOKEN);
        String subject;
        try {
            if (response.statusCode() == 429 || response.statusCode() >= 500)
                throw new ProviderFailure(FailureStage.TOKEN, FailureKind.UNAVAILABLE);
            if (response.statusCode() != 200) throw new NativeCredentialInvalid();
            JsonNode info = object(response.body(), FailureStage.TOKEN);
            JsonNode id = info.get("id"), app = info.get("app_id"), expiry = info.get("expires_in");
            Set<String> infoFields = fields(info);
            if (!infoFields.containsAll(TOKEN_INFO_REQUIRED_FIELDS)
                    || !TOKEN_INFO_ALLOWED_FIELDS.containsAll(infoFields)
                    || id == null || !id.isIntegralNumber() || !id.canConvertToLong() || id.asLong() <= 0
                    || app == null || !app.isIntegralNumber() || !app.canConvertToInt() || app.asInt() <= 0
                    || !this.settings.expectedAppId.equals(app.asText())
                    || expiry == null || !expiry.isIntegralNumber() || !expiry.canConvertToInt() || expiry.asInt() <= 0)
                throw new NativeCredentialInvalid();
            subject = new CanonicalKakaoSubject(id.asText()).value();
        } finally {
            Arrays.fill(response.body(), (byte) 0);
        }
        return readProfile(accessToken, deadline, profileDeadline, subject);
    }

    private ProviderInteraction readProfile(String accessToken, long deadline, long profileDeadline, String expectedSubject) {
		try {
			HttpRequest profileRequest = HttpRequest.newBuilder(this.settings.profileEndpoint())
					.timeout(callBudget(profileDeadline, FailureStage.PROFILE))
					.header("Authorization", "Bearer " + accessToken)
					.header("Content-Type",
							"application/x-www-form-urlencoded;charset=utf-8")
					.header("Accept", "application/json")
					.header("Accept-Encoding", "identity")
					.POST(HttpRequest.BodyPublishers.ofString(PROFILE_BODY,
							StandardCharsets.US_ASCII))
					.build();
			HttpResponse<byte[]> profileResponse = send(profileRequest, PROFILE_CAP,
					profileDeadline, FailureStage.PROFILE);
			ProviderProfile profile;
			try {
				if (profileResponse.statusCode() == 429
						|| profileResponse.statusCode() >= 500) {
					throw new ProviderFailure(FailureStage.PROFILE, FailureKind.UNAVAILABLE);
				}
				if (expectedSubject != null && profileResponse.statusCode() == 401) throw new NativeCredentialInvalid();
                if (profileResponse.statusCode() != 200) {
					throw new ProviderFailure(FailureStage.PROFILE, FailureKind.UNSAFE_PROTOCOL);
				}
				profile = parseProfile(profileResponse.body());
                if (expectedSubject != null && !expectedSubject.equals(profile.subject().value()))
                    throw new NativeCredentialInvalid();
			}
			finally {
				Arrays.fill(profileResponse.body(), (byte) 0);
			}
			callBudget(profileDeadline, FailureStage.PROFILE);
			return new Interaction(accessToken, profile, deadline, profileDeadline);
		}
		catch (RuntimeException failure) {
			accessToken = null;
			throw failure;
		}
	}

	private final class Interaction implements ProviderInteraction {
		private String accessToken;

		private final ProviderProfile profile;

		private final long deadline;

		private final long profileDeadline;

		private boolean policyRead;

		private Interaction(String accessToken, ProviderProfile profile, long deadline,
				long profileDeadline) {
			this.accessToken = accessToken;
			this.profile = profile;
			this.deadline = deadline;
			this.profileDeadline = profileDeadline;
		}

		@Override
		public ProviderProfile profile() {
			ensureOpen();
			return this.profile;
		}

		@Override
		public Duration advisoryBudget() {
			ensureOpen();
			return remaining(this.profileDeadline, FailureStage.PROFILE);
		}

		@Override
		public PolicyResult readCurrentPolicy(PolicyRequest request) {
			ensureOpen();
			if (this.policyRead) {
				throw new IllegalStateException("provider policy can be read at most once");
			}
			this.policyRead = true;
			long callDeadline = Math.min(this.deadline, deadline(request.budget()));
			try {
				String query = "result=app_service_terms&tags="
						+ LoginProtocol.rfc3986(request.termsTag() + ","
								+ request.privacyTag());
				URI endpoint = URI.create(settings.termsEndpoint() + "?" + query);
				HttpRequest termsRequest = HttpRequest.newBuilder(endpoint)
						.timeout(callBudget(callDeadline, FailureStage.POLICY))
						.header("Authorization", "Bearer " + this.accessToken)
						.header("Accept", "application/json")
						.header("Accept-Encoding", "identity")
						.GET().build();
				HttpResponse<byte[]> response = send(termsRequest, TERMS_CAP, callDeadline,
						FailureStage.POLICY);
				try {
					if (response.statusCode() == 429 || response.statusCode() >= 500) {
						return PolicyResult.noProof(PolicyOutcome.UNAVAILABLE);
					}
					if (response.statusCode() != 200) {
						return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
					}
					PolicyResult result = parsePolicy(response.body(), request);
					callBudget(callDeadline, FailureStage.POLICY);
					return result;
				}
				finally {
					Arrays.fill(response.body(), (byte) 0);
				}
			}
			catch (ProviderFailure failure) {
				return PolicyResult.noProof(failure.kind() == FailureKind.UNAVAILABLE
						? PolicyOutcome.UNAVAILABLE : PolicyOutcome.UNSAFE_PROTOCOL);
			}
			catch (RuntimeException failure) {
				return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
			}
		}

		@Override
		public void close() {
			this.accessToken = null;
		}

		private void ensureOpen() {
			if (this.accessToken == null) {
				throw new IllegalStateException("provider interaction is closed");
			}
		}
	}

	private HttpResponse<byte[]> send(HttpRequest request, int cap, long deadline,
			FailureStage stage) {
		Duration remaining;
		try {
			remaining = callBudget(deadline, stage);
		}
		catch (ProviderFailure failure) {
			throw failure;
		}
		SubscriberSlot subscriber = new SubscriberSlot();
		var pending = this.client.sendAsync(request, info -> {
			BoundedLoginResponseSubscriber bounded = bodyHandler(info, cap);
			return subscriber.install(bounded);
		});
		try {
			return pending.get(remaining.toNanos(), TimeUnit.NANOSECONDS);
		}
		catch (InterruptedException failure) {
			abort(pending, subscriber);
			Thread.currentThread().interrupt();
			throw new ProviderFailure(stage, FailureKind.UNAVAILABLE);
		}
		catch (TimeoutException failure) {
			abort(pending, subscriber);
			throw new ProviderFailure(stage, FailureKind.UNAVAILABLE);
		}
		catch (CancellationException failure) {
			abort(pending, subscriber);
			throw new ProviderFailure(stage, FailureKind.UNAVAILABLE);
		}
		catch (ExecutionException failure) {
			abort(pending, subscriber);
			Throwable cause = failure.getCause();
			if (cause instanceof CompletionException completion && completion.getCause() != null) {
				cause = completion.getCause();
			}
			throw new ProviderFailure(stage, cause instanceof IOException
					|| cause instanceof BoundedLoginResponseSubscriber.UnavailableResponseException
					? FailureKind.UNAVAILABLE : FailureKind.UNSAFE_PROTOCOL);
		}
	}

	private BoundedLoginResponseSubscriber bodyHandler(HttpResponse.ResponseInfo info,
			int cap) {
		boolean unavailableStatus = info.statusCode() == 429 || info.statusCode() >= 500;
		if (!encodingAllowed(info.headers().allValues("Content-Encoding"))
				|| !unavailableStatus
						&& !jsonMediaType(info.headers().allValues("Content-Type"))) {
			return BoundedLoginResponseSubscriber.rejecting(false);
		}
		List<String> lengths = info.headers().allValues("Content-Length");
		if (lengths.size() > 1) {
			return BoundedLoginResponseSubscriber.rejecting(false);
		}
		if (!lengths.isEmpty()) {
			try {
				OptionalLong length = info.headers().firstValueAsLong("Content-Length");
				if (length.isEmpty() || length.getAsLong() < 0 || length.getAsLong() > cap) {
					return BoundedLoginResponseSubscriber.rejecting(false);
				}
			}
			catch (NumberFormatException failure) {
				return BoundedLoginResponseSubscriber.rejecting(false);
			}
		}
		return new BoundedLoginResponseSubscriber(cap);
	}

	static void abort(CompletableFuture<HttpResponse<byte[]>> pending,
			SubscriberSlot subscriber) {
		subscriber.abort();
		pending.whenComplete((response, failure) -> {
			if (response != null && response.body() != null) {
				Arrays.fill(response.body(), (byte) 0);
			}
		});
		pending.cancel(true);
	}

	static final class SubscriberSlot {
		private BoundedLoginResponseSubscriber subscriber;

		private boolean aborted;

		synchronized BoundedLoginResponseSubscriber install(
				BoundedLoginResponseSubscriber candidate) {
			if (this.aborted) {
				candidate.abortAndErase();
			}
			else {
				this.subscriber = candidate;
			}
			return candidate;
		}

		synchronized void abort() {
			this.aborted = true;
			if (this.subscriber != null) {
				this.subscriber.abortAndErase();
			}
		}
	}

	/** Bootstrap-owned projection that never renders its raw credential fields. */
	public static final class ProviderSettings {
		private final String restApiKey;

		private final String clientSecret;

		private final String redirectUri;

		private final String nativeRedirectUri;

		private final PolicyDescriptor policyDescriptor;

		private final URI authorizeEndpoint;

		private final URI tokenEndpoint;

		private final URI profileEndpoint;

		private final URI termsEndpoint;

        private final String expectedAppId;
        private final URI tokenInfoEndpoint;

		public ProviderSettings(String restApiKey, String clientSecret,
				String redirectUri, PolicyDescriptor policyDescriptor,
				URI authorizeEndpoint, URI tokenEndpoint, URI profileEndpoint,
				URI termsEndpoint) {
			this(restApiKey, clientSecret, redirectUri, redirectUri, policyDescriptor,
					authorizeEndpoint, tokenEndpoint, profileEndpoint, termsEndpoint);
		}

		public ProviderSettings(String restApiKey, String clientSecret,
				String redirectUri, String nativeRedirectUri, PolicyDescriptor policyDescriptor,
				URI authorizeEndpoint, URI tokenEndpoint, URI profileEndpoint,
				URI termsEndpoint) {
			this(restApiKey, clientSecret, redirectUri, nativeRedirectUri, policyDescriptor,
                    authorizeEndpoint, tokenEndpoint, profileEndpoint, termsEndpoint, null, null);
        }

        public ProviderSettings(String restApiKey, String clientSecret, String redirectUri, String nativeRedirectUri,
                PolicyDescriptor policyDescriptor, URI authorizeEndpoint, URI tokenEndpoint, URI profileEndpoint,
                URI termsEndpoint, String expectedAppId, URI tokenInfoEndpoint) {
            if ((expectedAppId == null) != (tokenInfoEndpoint == null)
                    || (expectedAppId != null && !expectedAppId.matches("[1-9][0-9]{0,18}")))
                throw new IllegalArgumentException("Kakao native proof settings are incomplete");
            this.expectedAppId = expectedAppId;
            this.tokenInfoEndpoint = tokenInfoEndpoint;
			if (restApiKey == null || restApiKey.isEmpty() || clientSecret == null
					|| clientSecret.isEmpty() || redirectUri == null || redirectUri.isEmpty()
					|| nativeRedirectUri == null || nativeRedirectUri.isEmpty()
					|| policyDescriptor == null || authorizeEndpoint == null
					|| tokenEndpoint == null || profileEndpoint == null
					|| termsEndpoint == null) {
				throw new IllegalArgumentException("Kakao adapter settings are incomplete");
			}
			this.restApiKey = restApiKey;
			this.clientSecret = clientSecret;
			this.redirectUri = redirectUri;
			this.nativeRedirectUri = nativeRedirectUri;
			this.policyDescriptor = policyDescriptor;
			this.authorizeEndpoint = authorizeEndpoint;
			this.tokenEndpoint = tokenEndpoint;
			this.profileEndpoint = profileEndpoint;
			this.termsEndpoint = termsEndpoint;
		}

		public String restApiKey() { return this.restApiKey; }

		public String clientSecret() { return this.clientSecret; }

		public String redirectUri() { return this.redirectUri; }

		public String redirectUri(AuthChannel channel) {
			if (channel == null) {
				throw new IllegalArgumentException("provider channel is required");
			}
			return switch (channel) {
				case WEB -> this.redirectUri;
				case NATIVE -> this.nativeRedirectUri;
			};
		}

		public PolicyDescriptor policyDescriptor() { return this.policyDescriptor; }

		public URI authorizeEndpoint() { return this.authorizeEndpoint; }

		public URI tokenEndpoint() { return this.tokenEndpoint; }

		public URI profileEndpoint() { return this.profileEndpoint; }

		public URI termsEndpoint() { return this.termsEndpoint; }

		@Override
		public String toString() {
			return "ProviderSettings[redacted]";
		}
	}

	private String parseAccessToken(byte[] bytes) {
		JsonNode root = object(bytes, FailureStage.TOKEN);
		Set<String> allowed = Set.of("token_type", "access_token", "expires_in",
				"refresh_token", "refresh_token_expires_in", "scope");
		if (!allowed.containsAll(fields(root)) || root.has("id_token")) {
			throw new ProviderFailure(FailureStage.TOKEN, FailureKind.UNSAFE_PROTOCOL);
		}
		JsonNode access = root.get("access_token");
		JsonNode type = root.get("token_type");
		if (access == null || !access.isTextual() || !vchar(access.asText(), 2_048)
				|| type == null || !type.isTextual()
				|| !"bearer".equalsIgnoreCase(type.asText())) {
			throw new ProviderFailure(FailureStage.TOKEN, FailureKind.UNSAFE_PROTOCOL);
		}
		return access.asText();
	}

	private ProviderProfile parseProfile(byte[] bytes) {
		JsonNode root = object(bytes, FailureStage.PROFILE);
		Set<String> rootFields = fields(root);
		if (!rootFields.containsAll(PROFILE_REQUIRED_FIELDS)
				|| !PROFILE_ALLOWED_FIELDS.containsAll(rootFields)) {
			throw new ProviderFailure(FailureStage.PROFILE, FailureKind.UNSAFE_PROTOCOL);
		}
		JsonNode id = root.get("id");
		if (id == null || !id.isIntegralNumber() || !id.canConvertToLong()) {
			throw new ProviderFailure(FailureStage.PROFILE, FailureKind.UNSAFE_PROTOCOL);
		}
		CanonicalKakaoSubject subject;
		try {
			subject = new CanonicalKakaoSubject(id.asText());
		}
		catch (IllegalArgumentException failure) {
			throw new ProviderFailure(FailureStage.PROFILE, FailureKind.UNSAFE_PROTOCOL);
		}
		JsonNode account = root.get("kakao_account");
		if (account == null || !account.isObject()) {
			throw new ProviderFailure(FailureStage.PROFILE, FailureKind.UNSAFE_PROTOCOL);
		}
		Set<String> accountFields = fields(account);
		if (!accountFields.containsAll(PROFILE_ACCOUNT_REQUIRED_FIELDS)
				|| !PROFILE_ACCOUNT_ALLOWED_FIELDS.containsAll(accountFields)
				|| !literal(account, "email_needs_agreement", false)
				|| !literal(account, "is_email_valid", true)
				|| !literal(account, "is_email_verified", true)
				|| !literal(account, "profile_nickname_needs_agreement", false)) {
			throw new ProviderFailure(FailureStage.PROFILE, FailureKind.UNSAFE_PROTOCOL);
		}
		JsonNode profile = account.get("profile");
		if (profile == null || !profile.isObject()
				|| !fields(profile).containsAll(PROFILE_NICKNAME_REQUIRED_FIELDS)
				|| !PROFILE_NICKNAME_ALLOWED_FIELDS.containsAll(fields(profile))) {
			throw new ProviderFailure(FailureStage.PROFILE, FailureKind.UNSAFE_PROTOCOL);
		}
		String email = text(account, "email", FailureStage.PROFILE);
		String nickname = text(profile, "nickname", FailureStage.PROFILE);
		if (!profileText(email, 254, Integer.MAX_VALUE)
				|| !profileText(nickname, 300, 100)) {
			throw new ProviderFailure(FailureStage.PROFILE, FailureKind.UNSAFE_PROTOCOL);
		}
		return new ProviderProfile(new ProviderSubject(subject.value()), email, nickname);
	}

	private PolicyResult parsePolicy(byte[] bytes, PolicyRequest request) {
		try {
			JsonNode root = object(bytes, FailureStage.POLICY);
			if (!(fields(root).equals(Set.of("id"))
					|| fields(root).equals(Set.of("id", "service_terms")))) {
				return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
			}
			JsonNode id = root.get("id");
			if (id == null || !id.isIntegralNumber() || !id.canConvertToLong()
					|| !new CanonicalKakaoSubject(id.asText()).value()
							.equals(request.subject().value())) {
				return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
			}
			JsonNode items = root.get("service_terms");
			if (items == null) {
				return PolicyResult.noProof(PolicyOutcome.NO_PROOF);
			}
			if (!items.isArray()) {
				return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
			}
			if (items.size() > 2) {
				return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
			}
			Instant terms = null;
			Instant privacy = null;
			boolean semanticNoProof = false;
			Set<String> seen = new HashSet<>();
			for (JsonNode item : items) {
				Set<String> requiredFields = Set.of("tag", "required", "agreed", "revocable");
				Set<String> allowedFields = Set.of("tag", "required", "agreed", "revocable",
						"agreed_at", "agreed_by");
				if (!item.isObject() || !fields(item).containsAll(requiredFields)
						|| !allowedFields.containsAll(fields(item))) {
					return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
				}
				String tag = text(item, "tag", FailureStage.POLICY);
				if (!(tag.equals(request.termsTag()) || tag.equals(request.privacyTag()))
						|| !seen.add(tag)) {
					return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
				}
				JsonNode required = item.get("required");
				JsonNode agreed = item.get("agreed");
				JsonNode revocable = item.get("revocable");
				if (required == null || !required.isBoolean()
						|| agreed == null || !agreed.isBoolean()
						|| revocable == null || !revocable.isBoolean()) {
					return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
				}
				Instant agreedAt = optionalInstant(item, "agreed_at");
				String agreedBy = optionalText(item, "agreed_by");
				if (agreedBy != null && !("KAUTH".equals(agreedBy)
						|| "KAPI".equals(agreedBy))) {
					return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
				}
				if (!required.asBoolean() || !agreed.asBoolean()) {
					semanticNoProof = true;
				}
				else {
					if (agreedAt == null || agreedBy == null) {
						semanticNoProof = true;
					}
					else if ("KAPI".equals(agreedBy)) {
						semanticNoProof = true;
					}
					else if (tag.equals(request.termsTag())) {
						terms = agreedAt;
					}
					else if (tag.equals(request.privacyTag())) {
						privacy = agreedAt;
					}
				}
			}
			return terms != null && privacy != null && !semanticNoProof
					? new PolicyResult(PolicyOutcome.EXACT_PROOF, terms, privacy)
					: PolicyResult.noProof(PolicyOutcome.NO_PROOF);
		}
		catch (RuntimeException failure) {
			return PolicyResult.noProof(PolicyOutcome.UNSAFE_PROTOCOL);
		}
	}

	private static String optionalText(JsonNode object, String field) {
		JsonNode value = object.get(field);
		if (value == null) {
			return null;
		}
		if (!value.isTextual()) {
			throw new IllegalArgumentException("invalid optional provider text");
		}
		return value.asText();
	}

	private static Instant optionalInstant(JsonNode object, String field) {
		String value = optionalText(object, field);
		return value == null ? null : Instant.parse(value);
	}

	private JsonNode object(byte[] bytes, FailureStage stage) {
		try (var parser = this.mapper.createParser(bytes)) {
			JsonNode root = this.mapper.readTree(parser);
			if (root == null || !root.isObject() || parser.nextToken() != null) {
				throw new ProviderFailure(stage, FailureKind.UNSAFE_PROTOCOL);
			}
			return root;
		}
		catch (ProviderFailure failure) {
			throw failure;
		}
		catch (RuntimeException failure) {
			throw new ProviderFailure(stage, FailureKind.UNSAFE_PROTOCOL);
		}
	}

	private static void append(StringBuilder query, String name, String value) {
		if (!query.isEmpty()) {
			query.append('&');
		}
		query.append(name).append('=').append(LoginProtocol.rfc3986(value));
	}

	private static String form(String... fields) {
		StringBuilder result = new StringBuilder();
		for (int index = 0; index < fields.length; index += 2) {
			append(result, fields[index], fields[index + 1]);
		}
		return result.toString();
	}

	private static long deadline(long startedAt, Duration budget, Duration maximum) {
		long nanos = Math.min(budget.toNanos(), maximum.toNanos());
		return Long.MAX_VALUE - startedAt < nanos ? Long.MAX_VALUE : startedAt + nanos;
	}

	private long deadline(Duration budget) {
		return deadline(this.nanoTime.getAsLong(), budget, Duration.ofSeconds(9));
	}

	private Duration callBudget(long deadline, FailureStage stage) {
		return Duration.ofNanos(Math.min(remaining(deadline, stage).toNanos(),
				CALL_TIMEOUT.toNanos()));
	}

	private Duration remaining(long deadline, FailureStage stage) {
		long remaining = deadline - this.nanoTime.getAsLong();
		if (remaining <= 0) {
			throw new ProviderFailure(stage, FailureKind.UNAVAILABLE);
		}
		return Duration.ofNanos(remaining);
	}

	private static boolean vchar(String value, int cap) {
		return value != null && !value.isEmpty()
				&& value.getBytes(StandardCharsets.UTF_8).length <= cap
				&& value.chars().allMatch(character -> character >= 0x21
						&& character <= 0x7e);
	}

	private static boolean profileText(String value, int byteCap, int scalarCap) {
		return value != null && !value.isBlank() && !edgeWhitespace(value)
				&& value.codePoints().noneMatch(character -> character >= 0xd800
						&& character <= 0xdfff)
				&& value.getBytes(StandardCharsets.UTF_8).length <= byteCap
				&& value.codePointCount(0, value.length()) <= scalarCap
				&& value.codePoints().noneMatch(character -> character == 0
						|| character <= 0x1f || character >= 0x7f && character <= 0x9f);
	}

	private static boolean edgeWhitespace(String value) {
		int first = value.codePointAt(0);
		int last = value.codePointBefore(value.length());
		return Character.isWhitespace(first) || Character.isSpaceChar(first)
				|| Character.isWhitespace(last) || Character.isSpaceChar(last);
	}

	private static boolean literal(JsonNode root, String name, boolean expected) {
		JsonNode value = root.get(name);
		return value != null && value.isBoolean() && value.asBoolean() == expected;
	}

	private static String text(JsonNode root, String name, FailureStage stage) {
		JsonNode value = root.get(name);
		if (value == null || !value.isTextual()) {
			throw new ProviderFailure(stage, FailureKind.UNSAFE_PROTOCOL);
		}
		return value.asText();
	}

	private static Set<String> fields(JsonNode root) {
		Set<String> fields = new HashSet<>();
		fields.addAll(root.propertyNames());
		return Set.copyOf(fields);
	}

	private static boolean encodingAllowed(List<String> values) {
		return values.isEmpty() || values.size() == 1 && !values.getFirst().contains(",")
				&& "identity".equalsIgnoreCase(values.getFirst().trim());
	}

	private static boolean jsonMediaType(List<String> values) {
		if (values.size() != 1) {
			return false;
		}
		String[] parts = values.getFirst().split(";", -1);
		if (!"application/json".equalsIgnoreCase(parts[0].trim()) || parts.length > 2) {
			return false;
		}
		if (parts.length == 1) {
			return true;
		}
		String parameter = parts[1].trim().toLowerCase(Locale.ROOT).replace(" ", "");
		return "charset=utf-8".equals(parameter) || "charset=\"utf-8\"".equals(parameter);
	}
}
