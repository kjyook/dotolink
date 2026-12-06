package com.pinpop.extractionjob.infrastructure.persistence;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.domain.ExtractionPurposeDigests;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** V11 generation-fenced grant and direct-APNs device authority. */
public final class JdbcNativeExtractionAccessService implements NativeExtractionAccessUseCase {

	private static final long MAX_SAFE = 9_007_199_254_740_991L;
	private static final int DAILY_GRANT_LIMIT = 20;
	private static final String GRANT_REQUEST = "pinpop.native-share-grant.mutation.v1";
	private static final String GRANT_SECRET = "pinpop.native-share-grant.secret.v1";
	private static final String DEVICE_REQUEST = "pinpop.native-notification-device.mutation.v1";
	private static final String DEVICE_TOKEN = "pinpop.native-notification-device.token-digest.v1";

	private final JdbcClient jdbc;
	private final TransactionTemplate transactions;
	private final ExtractionDataCipher cipher;
	private final ExtractionDigestKeys digestKeys;
	private final CheckNativeDeliverySessionUseCase sessions;
	private final SecureRandom random;
	private final String allowedBundleId;
	private final String allowedEnvironment;
	private final NativeExtractionAccessObservation.ReliefSignal relief;

	public JdbcNativeExtractionAccessService(JdbcClient jdbc, TransactionTemplate transactions,
			ExtractionDataCipher cipher, ExtractionDigestKeys digestKeys,
			CheckNativeDeliverySessionUseCase sessions, SecureRandom random,
			String allowedBundleId, String allowedEnvironment) {
		this(jdbc, transactions, cipher, digestKeys, sessions, random, allowedBundleId, allowedEnvironment,
				new NativeExtractionAccessObservation.ReliefSignal());
	}

	public JdbcNativeExtractionAccessService(JdbcClient jdbc, TransactionTemplate transactions,
			ExtractionDataCipher cipher, ExtractionDigestKeys digestKeys,
			CheckNativeDeliverySessionUseCase sessions, SecureRandom random,
			String allowedBundleId, String allowedEnvironment,
			NativeExtractionAccessObservation.ReliefSignal relief) {
		this.relief = Objects.requireNonNull(relief, "relief");
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.cipher = Objects.requireNonNull(cipher, "cipher");
		this.digestKeys = Objects.requireNonNull(digestKeys, "digestKeys");
		this.sessions = Objects.requireNonNull(sessions, "sessions");
		this.random = Objects.requireNonNull(random, "random");
		this.allowedBundleId = Objects.requireNonNull(allowedBundleId, "allowedBundleId");
		this.allowedEnvironment = Objects.requireNonNull(allowedEnvironment, "allowedEnvironment");
	}

	@Override
	public GrantResult issueGrant(IssueGrantCommand command) {
		if (!validIssue(command)) return rejected(Reason.REQUEST_INVALID);
		try {
			return this.transactions.execute(status -> issueGrantTransaction(command));
		}
		catch (RuntimeException exception) {
			return rejected(Reason.FEATURE_UNAVAILABLE);
		}
	}

	private GrantResult issueGrantTransaction(IssueGrantCommand command) {
		Instant now = databaseNow();
		acquireGrantLock();
		String digestKeyId = this.digestKeys.activeKeyId();
		byte[] requestDigest = grantPutDigest(this.digestKeys.key(digestKeyId), command);
		Optional<GrantRow> replay = this.jdbc.sql(grantSelect("""
				where owner_id = :owner and installation_id = :installation
				  and client_request_id = :request for update
				"""))
				.param("owner", command.ownerId()).param("installation", command.installationId())
				.param("request", command.clientRequestId()).query(this::grantRow).optional();
		if (replay.isPresent()) {
			GrantRow row = replay.orElseThrow();
			if ("DELETE".equals(row.lastOperation())) {
				return rejected(Reason.GRANT_REISSUE_REQUIRED);
			}
			byte[] expected = grantPutDigest(this.digestKeys.key(row.requestKeyId()), command);
			if (!"PUT".equals(row.lastOperation())
					|| !ExtractionJobRequestDigests.constantTimeEquals(row.requestDigest(), expected)) {
				return rejected(Reason.IDEMPOTENCY_CONFLICT);
			}
			if (row.revokedAt() != null || !now.isBefore(row.expiresAt())
					|| row.replayEnvelope() == null
					|| row.replayExpiresAt() == null || !now.isBefore(row.replayExpiresAt())) {
				return rejected(Reason.GRANT_REISSUE_REQUIRED);
			}
			return decodeGrantReplay(row);
		}

		Optional<GrantRow> highWater = latestGrant(command.ownerId(), command.installationId(), true);
		long current = highWater.map(GrantRow::generation).orElse(0L);
		boolean relief = false;
		if (command.expectedGrantGeneration() != current || current >= MAX_SAFE) {
			// A client that lost its local grant asks again from 0. Only inactive
			// tombstones of the same installation generation may be cleared early.
			if (!reliefEligible(command, highWater.orElse(null), now)) {
				return rejected(Reason.GRANT_GENERATION_CONFLICT);
			}
			relief = true;
		}
		if (this.sessions.check(command.ownerId(), command.sessionId())
				!= CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE) {
			return rejected(Reason.FEATURE_UNAVAILABLE);
		}
		Instant sessionExpiry = activeSessionExpiry(command.ownerId(), command.sessionId(), now)
				.orElse(null);
		if (sessionExpiry == null) return rejected(Reason.FEATURE_UNAVAILABLE);
		DeviceSnapshot device = null;
		if (command.deviceRegistrationId() != null) {
			device = activeDevice(command.ownerId(), command.sessionId(),
					command.deviceRegistrationId(), now).orElse(null);
			if (device == null) return rejected(Reason.NOT_FOUND);
		}
		if (!consumeGrantQuota(command.ownerId(), now)) {
			return rejected(Reason.RATE_LIMITED);
		}
		if (relief) {
			this.jdbc.sql("""
					delete from pinpop.native_share_ingestion_grants
					where owner_id = :owner and installation_id = :installation
					""").param("owner", command.ownerId())
					.param("installation", command.installationId()).update();
			current = 0L;
		}
		this.jdbc.sql("""
				update pinpop.native_share_ingestion_grants
				set grant_verifier_key_id = null, grant_verifier = null, replay_key_id = null,
				    replay_nonce = null, replay_ciphertext = null, replay_expires_at = null,
				    revoked_at = coalesce(revoked_at, :now), updated_at = :now
				where owner_id = :owner and installation_id = :installation and revoked_at is null
				""").param("now", timestamp(now)).param("owner", command.ownerId())
				.param("installation", command.installationId()).update();

		long generation = current + 1;
		UUID rowId = UUID.randomUUID();
		String grant = "ppig1_" + randomBase64(32);
		String verifierKeyId = this.digestKeys.activeKeyId();
		byte[] verifier = ExtractionPurposeDigests.hmac(this.digestKeys.key(verifierKeyId),
				GRANT_SECRET, grant);
		Instant expiresAt = min(now.plus(7, ChronoUnit.DAYS), sessionExpiry);
		Instant replayUntil = now.plus(120, ChronoUnit.SECONDS);
		String replayText = grant + "|" + generation + "|" + expiresAt;
		ExtractionDataCipher.Envelope sealed = this.cipher.encrypt(
				replayText.getBytes(StandardCharsets.US_ASCII), ExtractionEnvelopeAad.grantReplay(
						command.ownerId(), rowId, command.installationId(),
						command.installationGeneration(), generation, command.clientRequestId()));
		this.jdbc.sql("""
				insert into pinpop.native_share_ingestion_grants (
				  id, owner_id, issuing_session_id, installation_id, installation_generation,
				  grant_generation, client_request_id, last_operation,
				  request_digest_key_id, request_digest, grant_verifier_key_id, grant_verifier,
				  bound_device_id, bound_device_generation, scope,
				  replay_key_id, replay_nonce, replay_ciphertext, replay_expires_at,
				  expires_at, revoked_at, created_at, updated_at
				) values (
				  :id, :owner, :session, :installation, :installation_generation,
				  :generation, :request, 'PUT', :request_key, :request_digest,
				  :verifier_key, :verifier, :device, :device_generation, 'CREATE_AND_RECEIPT',
				  :replay_key, :replay_nonce, :replay_ciphertext, :replay_expires,
				  :expires, null, :now, :now
				)
				""")
				.param("id", rowId).param("owner", command.ownerId())
				.param("session", command.sessionId()).param("installation", command.installationId())
				.param("installation_generation", command.installationGeneration())
				.param("generation", generation).param("request", command.clientRequestId())
				.param("request_key", digestKeyId).param("request_digest", requestDigest)
				.param("verifier_key", verifierKeyId).param("verifier", verifier)
				.param("device", device == null ? null : device.id())
				.param("device_generation", device == null ? null : device.generation())
				.param("replay_key", sealed.keyId()).param("replay_nonce", sealed.nonce())
				.param("replay_ciphertext", sealed.ciphertext())
				.param("replay_expires", timestamp(replayUntil))
				.param("expires", timestamp(expiresAt)).param("now", timestamp(now)).update();
		if (relief) this.relief.mark();
		return new GrantIssued(grant, generation, expiresAt);
	}

	/** Expected 0 over inactive tombstones only; any live credential or replay keeps the fence. */
	private boolean reliefEligible(IssueGrantCommand command, GrantRow latest, Instant now) {
		if (command.expectedGrantGeneration() != 0L || latest == null || latest.generation() < 1L
				|| !latest.installationGeneration().equals(command.installationGeneration())) {
			return false;
		}
		Boolean live = this.jdbc.sql("""
				select exists (
				  select 1 from pinpop.native_share_ingestion_grants
				  where owner_id = :owner and installation_id = :installation
				    and ((revoked_at is null and expires_at > :now)
				      or (replay_expires_at is not null and replay_expires_at > :now))
				)
				""").param("owner", command.ownerId()).param("installation", command.installationId())
				.param("now", timestamp(now)).query(Boolean.class).single();
		return !Boolean.TRUE.equals(live);
	}

	@Override
	public Reason revokeGrant(RevokeGrantCommand command) {
		if (!validRevoke(command)) return Reason.REQUEST_INVALID;
		try {
			return this.transactions.execute(status -> revokeGrantTransaction(command));
		}
		catch (RuntimeException exception) { return Reason.FEATURE_UNAVAILABLE; }
	}

	private Reason revokeGrantTransaction(RevokeGrantCommand command) {
		Instant now = databaseNow();
		if (this.sessions.check(command.ownerId(), command.sessionId())
				!= CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE) {
			return Reason.FEATURE_UNAVAILABLE;
		}
		acquireGrantLock();
		GrantRow row = latestGrant(command.ownerId(), command.installationId(), true).orElse(null);
		if (row == null || row.generation() != command.expectedGrantGeneration()
				|| !row.installationGeneration().equals(command.installationGeneration())) {
			return Reason.GRANT_GENERATION_CONFLICT;
		}
		byte[] expected = grantDeleteDigest(this.digestKeys.key(row.requestKeyId()), command);
		if ("DELETE".equals(row.lastOperation())) {
			return ExtractionJobRequestDigests.constantTimeEquals(row.requestDigest(), expected)
					? Reason.OK : Reason.GRANT_GENERATION_CONFLICT;
		}
		String keyId = this.digestKeys.activeKeyId();
		byte[] digest = grantDeleteDigest(this.digestKeys.key(keyId), command);
		this.jdbc.sql("""
				update pinpop.native_share_ingestion_grants
				set last_operation = 'DELETE', request_digest_key_id = :key_id,
				    request_digest = :digest, grant_verifier_key_id = null, grant_verifier = null,
				    replay_key_id = null, replay_nonce = null, replay_ciphertext = null,
				    replay_expires_at = null, revoked_at = coalesce(revoked_at, :now), updated_at = :now
				where id = :id
				""").param("key_id", keyId).param("digest", digest)
				.param("now", timestamp(now)).param("id", row.id()).update();
		return Reason.OK;
	}

	@Override
	public GrantAuthentication authenticateGrant(String credential) {
		if (credential == null || !credential.matches("ppig1_[A-Za-z0-9_-]{43}")) {
			return new GrantDenied(Reason.INGESTION_GRANT_INVALID);
		}
		try {
			Instant now = databaseNow();
			for (String keyId : this.digestKeys.keyIds().stream().sorted().toList()) {
				byte[] supplied = ExtractionPurposeDigests.hmac(
						this.digestKeys.key(keyId), GRANT_SECRET, credential);
				List<GrantAuthRow> matches = this.jdbc.sql("""
					select g.id, g.owner_id, g.issuing_session_id, g.grant_generation,
					       g.grant_verifier_key_id, g.grant_verifier,
					       g.bound_device_id, g.bound_device_generation
					from pinpop.native_share_ingestion_grants g
					join pinpop.auth_users u on u.id = g.owner_id and u.status = 'ACTIVE'
					join pinpop.auth_sessions s on s.id = g.issuing_session_id
					  and s.user_id = g.owner_id and s.client_kind = 'NATIVE' and s.status = 'ACTIVE'
					where g.grant_verifier_key_id = :key_id and g.grant_verifier = :verifier
					  and g.revoked_at is null and g.expires_at > :now
					  and s.idle_expires_at > :now and s.absolute_expires_at > :now
					""").param("key_id", keyId).param("verifier", supplied)
						.param("now", timestamp(now)).query(this::grantAuthRow).list();
				if (matches.size() != 1) continue;
				GrantAuthRow row = matches.getFirst();
				if (!ExtractionJobRequestDigests.constantTimeEquals(row.verifier(), supplied)) {
					continue;
				}
				if (this.sessions.check(row.ownerId(), row.sessionId())
						!= CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE) {
					return new GrantDenied(Reason.INGESTION_GRANT_INVALID);
				}
				// Push eligibility is not ingestion authority. Preserve the grant's
				// original binding for caller replay; admission drops an inactive hint.
				return new GrantAuthenticated(row.ownerId(), row.sessionId(), row.id(), row.generation(),
						row.deviceId(), row.deviceGeneration());
			}
			return new GrantDenied(Reason.INGESTION_GRANT_INVALID);
		}
		catch (RuntimeException exception) {
			return new GrantDenied(Reason.INGESTION_GRANT_INVALID);
		}
	}

	@Override
	public DeviceResult putDevice(PutDeviceCommand command) {
		if (!validPutDevice(command)) return rejected(Reason.REQUEST_INVALID);
		try {
			return this.transactions.execute(status -> putDeviceTransaction(command));
		}
		catch (RuntimeException exception) { return rejected(Reason.FEATURE_UNAVAILABLE); }
	}

	private DeviceResult putDeviceTransaction(PutDeviceCommand command) {
        if(command.hybridCompletion()&&!ExtractionCompletionReadiness.ready(jdbc))return rejected(Reason.FEATURE_UNAVAILABLE);
		if (this.sessions.check(command.ownerId(), command.sessionId())
				!= CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE) {
			return rejected(Reason.FEATURE_UNAVAILABLE);
		}
		acquireDeviceLock();
		DeviceRow current = deviceByOwnerInstall(command.ownerId(), command.installationId(), true)
				.orElse(null);
		Instant now = deviceMutationNow();
		Instant sessionExpiry = activeSessionExpiry(command.ownerId(), command.sessionId(), now)
				.orElse(null);
		if (sessionExpiry == null) return rejected(Reason.FEATURE_UNAVAILABLE);
		if (current != null && current.superseded()) return rejected(Reason.DEVICE_GENERATION_CONFLICT);
		if (current != null && command.clientGeneration() == current.generation()) {
			byte[] supplied = devicePutDigest(this.digestKeys.key(current.requestKeyId()), command);
			if (!"PUT".equals(current.operation())
					|| !ExtractionJobRequestDigests.constantTimeEquals(current.requestVerifier(), supplied)) {
				return rejected(Reason.DEVICE_GENERATION_CONFLICT);
			}
			if (!current.sessionId().equals(command.sessionId())) {
				return rejected(Reason.DEVICE_GENERATION_CONFLICT);
			}
			if (!"ACTIVE".equals(current.status())) {
				// A verified replay of an inactive binding must not prompt an
				// automatic successor with the same invalid token.
				return rejected(Reason.DEVICE_BINDING_CONFLICT);
			}
			this.jdbc.sql("""
					update pinpop.native_notification_devices
					set last_seen_at = greatest(last_seen_at, :now), updated_at = greatest(updated_at, :now),
					    expires_at = :expires
					where id = :id
					""").param("now", timestamp(now))
					.param("expires", timestamp(min(now.plus(30, ChronoUnit.DAYS), sessionExpiry)))
					.param("id", current.id()).update();
			return new DeviceRegistered(current.id(), current.generation());
		}
		long highWater = current == null ? 0 : current.generation();
		if (command.clientGeneration() != highWater + 1 || highWater >= MAX_SAFE) {
			return rejected(Reason.DEVICE_GENERATION_CONFLICT);
		}
		String tokenKeyId = this.digestKeys.activeKeyId();
		byte[] tokenDigest = ExtractionPurposeDigests.hmac(this.digestKeys.key(tokenKeyId),
				DEVICE_TOKEN, command.environment(), command.bundleId(), command.token());
		DeviceRow binding = activeDeviceByToken(command).orElse(null);
		// Admission also locks device rows; its later delivery must precede our cancellation clock.
		now = deviceMutationNow();
		sessionExpiry = activeSessionExpiry(command.ownerId(), command.sessionId(), now).orElse(null);
		if (sessionExpiry == null) return rejected(Reason.FEATURE_UNAVAILABLE);
		if (binding != null && (current == null || !binding.id().equals(current.id()))) {
			var disposition = this.sessions.check(binding.ownerId(), binding.sessionId());
			if (disposition != CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE
					&& disposition != CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE) {
				return rejected(Reason.FEATURE_UNAVAILABLE);
			}
			if (binding.ownerId().equals(command.ownerId())) {
				if (current != null) return rejected(Reason.DEVICE_BINDING_CONFLICT);
				supersedeDeviceRow(binding, now);
			}
			else {
				if (disposition == CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE) {
					return rejected(Reason.DEVICE_BINDING_CONFLICT);
				}
				revokeDeviceRow(binding, now);
			}
		}
		UUID id = current == null ? UUID.randomUUID() : current.id();
		String requestKeyId = this.digestKeys.activeKeyId();
		byte[] requestVerifier = devicePutDigest(this.digestKeys.key(requestKeyId), command);
		ExtractionDataCipher.Envelope token = this.cipher.encrypt(
				command.token().getBytes(StandardCharsets.US_ASCII), ExtractionEnvelopeAad.deviceToken(
						command.ownerId(), id, command.installationId(), command.installationGeneration(),
						command.clientGeneration(), command.environment(), command.bundleId()));
		Instant expiresAt = min(now.plus(30, ChronoUnit.DAYS), sessionExpiry);
		if (current == null) {
			this.jdbc.sql("""
					insert into pinpop.native_notification_devices (
					 id, owner_id, session_id, installation_id, installation_generation,
					 client_generation, last_operation, last_request_key_id, last_request_verifier,
					 platform, token_digest_key_id, token_digest, token_key_id, token_nonce,
					 token_ciphertext, environment, bundle_id, permission, status,
					 last_seen_at, expires_at, revoked_at, created_at, updated_at
					) values (:id, :owner, :session, :installation, :installation_generation,
					 :generation, 'PUT', :request_key, :request_verifier, 'IOS', :digest_key,
					 :digest, :token_key, :token_nonce, :token_ciphertext, :environment,
					 :bundle, :permission, 'ACTIVE', :now, :expires, null, :now, :now)
					""").param("id", id).param("owner", command.ownerId())
					.param("session", command.sessionId()).param("installation", command.installationId())
					.param("installation_generation", command.installationGeneration())
					.param("generation", command.clientGeneration()).param("request_key", requestKeyId)
					.param("request_verifier", requestVerifier).param("digest_key", tokenKeyId)
					.param("digest", tokenDigest).param("token_key", token.keyId())
					.param("token_nonce", token.nonce()).param("token_ciphertext", token.ciphertext())
					.param("environment", command.environment()).param("bundle", command.bundleId())
					.param("permission", command.permission()).param("now", timestamp(now))
					.param("expires", timestamp(expiresAt)).update();
		}
		else {
			this.jdbc.sql("""
					update pinpop.native_notification_devices set session_id = :session,
					 installation_generation = :installation_generation, client_generation = :generation,
					 last_operation = 'PUT', last_request_key_id = :request_key,
					 last_request_verifier = :request_verifier, token_digest_key_id = :digest_key,
					 token_digest = :digest, token_key_id = :token_key, token_nonce = :token_nonce,
					 token_ciphertext = :token_ciphertext, environment = :environment,
					 bundle_id = :bundle, permission = :permission, status = 'ACTIVE',
					 last_seen_at = :now, expires_at = :expires, revoked_at = null, updated_at = :now
					where id = :id
					""").param("session", command.sessionId())
					.param("installation_generation", command.installationGeneration())
					.param("generation", command.clientGeneration()).param("request_key", requestKeyId)
					.param("request_verifier", requestVerifier).param("digest_key", tokenKeyId)
					.param("digest", tokenDigest).param("token_key", token.keyId())
					.param("token_nonce", token.nonce()).param("token_ciphertext", token.ciphertext())
					.param("environment", command.environment()).param("bundle", command.bundleId())
					.param("permission", command.permission()).param("now", timestamp(now))
					.param("expires", timestamp(expiresAt)).param("id", id).update();
		}
		if(ExtractionCompletionReadiness.installed(jdbc))jdbc.sql("update pinpop.native_notification_devices set hybrid_completion=:hybrid where id=:id")
            .param("hybrid",command.hybridCompletion()).param("id",id).update();
        return new DeviceRegistered(id, command.clientGeneration());
	}

	@Override
	public Reason deleteDevice(DeleteDeviceCommand command) {
		if (!validDeleteDevice(command)) return Reason.REQUEST_INVALID;
		try {
			return this.transactions.execute(status -> deleteDeviceTransaction(command));
		}
		catch (RuntimeException exception) { return Reason.FEATURE_UNAVAILABLE; }
	}

	private Reason deleteDeviceTransaction(DeleteDeviceCommand command) {
		if (this.sessions.check(command.ownerId(), command.sessionId())
				!= CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE) {
			return Reason.FEATURE_UNAVAILABLE;
		}
		acquireDeviceLock();
		DeviceRow current = deviceByOwnerInstall(command.ownerId(), command.installationId(), true)
				.orElse(null);
		Instant now = deviceMutationNow();
		if (current != null && current.superseded()) return Reason.DEVICE_GENERATION_CONFLICT;
		if (current != null && command.clientGeneration() == current.generation()) {
			byte[] supplied = deviceDeleteDigest(this.digestKeys.key(current.requestKeyId()), command);
			return "DELETE".equals(current.operation())
					&& ExtractionJobRequestDigests.constantTimeEquals(current.requestVerifier(), supplied)
					? Reason.OK : Reason.DEVICE_GENERATION_CONFLICT;
		}
		long highWater = current == null ? 0 : current.generation();
		if (command.clientGeneration() != highWater + 1 || highWater >= MAX_SAFE
				|| current != null && !current.installationGeneration().equals(command.installationGeneration())) {
			return Reason.DEVICE_GENERATION_CONFLICT;
		}
		String keyId = this.digestKeys.activeKeyId();
		byte[] verifier = deviceDeleteDigest(this.digestKeys.key(keyId), command);
		if (current == null) {
			UUID id = UUID.randomUUID();
			this.jdbc.sql("""
					insert into pinpop.native_notification_devices (
					 id, owner_id, session_id, installation_id, installation_generation,
					 client_generation, last_operation, last_request_key_id, last_request_verifier,
					 platform, permission, status, last_seen_at, expires_at, revoked_at,
					 created_at, updated_at
					) values (:id, :owner, :session, :installation, :installation_generation,
					 :generation, 'DELETE', :key_id, :verifier, 'IOS', 'DENIED', 'REVOKED',
					 :now, :expires, :now, :now, :now)
					""").param("id", id).param("owner", command.ownerId())
					.param("session", command.sessionId()).param("installation", command.installationId())
					.param("installation_generation", command.installationGeneration())
					.param("generation", command.clientGeneration()).param("key_id", keyId)
					.param("verifier", verifier).param("now", timestamp(now))
					.param("expires", timestamp(now.plus(30, ChronoUnit.DAYS))).update();
		}
		else {
			this.jdbc.sql("""
					update pinpop.native_notification_devices set session_id = :session,
					 client_generation = :generation, last_operation = 'DELETE',
					 last_request_key_id = :key_id, last_request_verifier = :verifier,
					 token_digest_key_id = null, token_digest = null, token_key_id = null,
					 token_nonce = null, token_ciphertext = null, environment = null, bundle_id = null,
					 permission = 'DENIED', status = 'REVOKED', last_seen_at = :now,
					 revoked_at = coalesce(revoked_at, :now), updated_at = :now
					where id = :id
					""").param("session", command.sessionId()).param("generation", command.clientGeneration())
					.param("key_id", keyId).param("verifier", verifier)
					.param("now", timestamp(now)).param("id", current.id()).update();
			cancelPendingDeliveries(current.id(), current.generation(), now);
		}
		return Reason.OK;
	}

	private void supersedeDeviceRow(DeviceRow row, Instant now) {
		int updated = this.jdbc.sql("""
				update pinpop.native_notification_devices set token_digest_key_id = null,
				 token_digest = null, token_key_id = null, token_nonce = null,
				 token_ciphertext = null, environment = null, bundle_id = null,
				 permission = 'DENIED', status = 'REVOKED',
				 revoked_at = coalesce(revoked_at, :now), updated_at = :now
				where id = :id and owner_id = :owner and client_generation = :generation
				 and status = 'ACTIVE' and last_operation = 'PUT'
				""").param("now", timestamp(now)).param("id", row.id())
				.param("owner", row.ownerId()).param("generation", row.generation()).update();
		if (updated != 1) throw new IllegalStateException("device replacement lost its binding");
		cancelPendingDeliveries(row.id(), row.generation(), now);
	}

	private void revokeDeviceRow(DeviceRow row, Instant now) {
		this.jdbc.sql("""
				update pinpop.native_notification_devices set token_digest_key_id = null,
				 token_digest = null, token_key_id = null, token_nonce = null,
				 token_ciphertext = null, environment = null, bundle_id = null,
				 permission = 'DENIED', status = 'PERMANENTLY_INACTIVE',
				 revoked_at = coalesce(revoked_at, :now), updated_at = :now
				where id = :id and client_generation = :generation
				""").param("now", timestamp(now)).param("id", row.id())
				.param("generation", row.generation()).update();
		cancelPendingDeliveries(row.id(), row.generation(), now);
	}

	private void cancelPendingDeliveries(UUID deviceId, long generation, Instant now) {
		this.jdbc.sql("""
				update pinpop.extraction_job_push_deliveries
				set status = 'CANCELLED', cancelled_at = :now, updated_at = :now
				where device_id = :device and device_generation = :generation
				  and status in ('PENDING', 'RETRYABLE')
				""").param("now", timestamp(now)).param("device", deviceId).param("generation", generation).update();
	}

	private Optional<DeviceRow> deviceByOwnerInstall(UUID owner, UUID installation, boolean lock) {
		return this.jdbc.sql(deviceSelect("where owner_id = :owner and installation_id = :installation"
				+ (lock ? " for update" : ""))).param("owner", owner)
				.param("installation", installation).query(this::deviceRow).optional();
	}

	private Optional<DeviceRow> activeDeviceByToken(PutDeviceCommand command) {
		for (String keyId : this.digestKeys.keyIds().stream().sorted().toList()) {
			byte[] digest = ExtractionPurposeDigests.hmac(this.digestKeys.key(keyId),
					DEVICE_TOKEN, command.environment(), command.bundleId(), command.token());
			Optional<DeviceRow> found = this.jdbc.sql(deviceSelect("""
					where token_digest_key_id = :key_id and token_digest = :digest
					  and status = 'ACTIVE' for update
					""")).param("key_id", keyId).param("digest", digest)
					.query(this::deviceRow).optional();
			if (found.isPresent()) return found;
		}
		return Optional.empty();
	}

	private Optional<DeviceSnapshot> activeDevice(UUID owner, UUID session, UUID id, Instant now) {
		return this.jdbc.sql("""
				select id, client_generation from pinpop.native_notification_devices
				where id = :id and owner_id = :owner and session_id = :session
				  and status = 'ACTIVE' and expires_at > :now
				""").param("id", id).param("owner", owner).param("session", session)
				.param("now", timestamp(now)).query((row, number) -> new DeviceSnapshot(
						row.getObject("id", UUID.class), row.getLong("client_generation"))).optional();
	}

	private boolean consumeGrantQuota(UUID ownerId, Instant now) {
		this.jdbc.sql("""
				insert into pinpop.extraction_job_quotas (
				 owner_id, utc_date, accepted_count, grant_issued_count, expires_at, updated_at
				) values (
				 :owner, (:now::timestamptz at time zone 'UTC')::date, 0, 0,
				 date_trunc('day', :now::timestamptz) + interval '49 hours', :now
				) on conflict (owner_id, utc_date) do nothing
				""").param("owner", ownerId).param("now", timestamp(now)).update();
		Integer current = this.jdbc.sql("""
				select grant_issued_count from pinpop.extraction_job_quotas
				where owner_id = :owner
				  and utc_date = (:now::timestamptz at time zone 'UTC')::date
				for update
				""").param("owner", ownerId).param("now", timestamp(now))
				.query(Integer.class).single();
		if (current >= DAILY_GRANT_LIMIT) return false;
		return this.jdbc.sql("""
				update pinpop.extraction_job_quotas
				set grant_issued_count = grant_issued_count + 1, updated_at = :now
				where owner_id = :owner
				  and utc_date = (:now::timestamptz at time zone 'UTC')::date
				""").param("owner", ownerId).param("now", timestamp(now)).update() == 1;
	}

	private Optional<Instant> activeSessionExpiry(UUID owner, UUID session, Instant now) {
		return this.jdbc.sql("""
				select s.absolute_expires_at
				from pinpop.auth_sessions s join pinpop.auth_users u on u.id = s.user_id
				where s.id = :session and s.user_id = :owner and s.client_kind = 'NATIVE'
				  and s.status = 'ACTIVE' and u.status = 'ACTIVE'
				  and s.idle_expires_at > :now and s.absolute_expires_at > :now
				""").param("session", session).param("owner", owner).param("now", timestamp(now))
				.query((row, number) -> instant(row, 1)).optional();
	}

	private Optional<GrantRow> latestGrant(UUID owner, UUID installation, boolean lock) {
		return this.jdbc.sql(grantSelect("""
				where owner_id = :owner and installation_id = :installation
				order by grant_generation desc limit 1
				""" + (lock ? " for update" : ""))).param("owner", owner)
				.param("installation", installation).query(this::grantRow).optional();
	}

	private GrantIssued decodeGrantReplay(GrantRow row) {
		byte[] plaintext = this.cipher.decrypt(row.replayEnvelope(), ExtractionEnvelopeAad.grantReplay(
				row.ownerId(), row.id(), row.installationId(), row.installationGeneration(),
				row.generation(), row.clientRequestId()));
		try {
			String[] values = new String(plaintext, StandardCharsets.US_ASCII).split("\\|", -1);
			if (values.length != 3) {
				throw new IllegalStateException("invalid grant replay envelope");
			}
			Instant expiresAt = Instant.parse(values[2]);
			if (!values[0].matches("ppig1_[A-Za-z0-9_-]{43}")
					|| Long.parseLong(values[1]) != row.generation()
					|| !expiresAt.equals(row.expiresAt())) {
				throw new IllegalStateException("invalid grant replay envelope");
			}
			return new GrantIssued(values[0], row.generation(), expiresAt);
		}
		finally { java.util.Arrays.fill(plaintext, (byte) 0); }
	}

	private void acquireDeviceLock() {
		NativeExtractionCoordinationLocks.device(this.jdbc);
	}

	private void acquireGrantLock() {
		NativeExtractionCoordinationLocks.grant(this.jdbc);
	}

	/** A waiting transaction must not timestamp a replacement before the binding it supersedes. */
	private Instant deviceMutationNow() {
		return this.jdbc.sql("select clock_timestamp()")
				.query((row, number) -> instant(row, 1)).single().truncatedTo(ChronoUnit.MICROS);
	}

	private Instant databaseNow() {
		return this.jdbc.sql("select transaction_timestamp()")
				.query((row, number) -> instant(row, 1)).single().truncatedTo(ChronoUnit.MICROS);
	}

	private byte[] grantPutDigest(byte[] key, IssueGrantCommand command) {
		return ExtractionPurposeDigests.hmac(key, GRANT_REQUEST, "PUT", command.ownerId().toString(),
				command.sessionId().toString(), command.installationId().toString(),
				command.clientRequestId().toString(),
				command.installationGeneration().toString(),
				Long.toString(command.expectedGrantGeneration()),
				command.deviceRegistrationId() == null ? null : command.deviceRegistrationId().toString());
	}

	private byte[] grantDeleteDigest(byte[] key, RevokeGrantCommand command) {
		return ExtractionPurposeDigests.hmac(key, GRANT_REQUEST, "DELETE", command.ownerId().toString(),
				command.sessionId().toString(), command.installationId().toString(), null,
				command.installationGeneration().toString(),
				Long.toString(command.expectedGrantGeneration()), null);
	}

	private byte[] devicePutDigest(byte[] key, PutDeviceCommand command) {
		return ExtractionPurposeDigests.hmac(key, command.hybridCompletion()?DEVICE_REQUEST+":hybrid-v1":DEVICE_REQUEST, "PUT", command.ownerId().toString(),
				command.sessionId().toString(), command.installationId().toString(),
				command.installationGeneration().toString(),
				Long.toString(command.clientGeneration()), command.platform(), command.token(),
				command.environment(), command.bundleId(), command.permission());
	}

	private byte[] deviceDeleteDigest(byte[] key, DeleteDeviceCommand command) {
		return ExtractionPurposeDigests.hmac(key, DEVICE_REQUEST, "DELETE", command.ownerId().toString(),
				command.sessionId().toString(), command.installationId().toString(),
				command.installationGeneration().toString(),
				Long.toString(command.clientGeneration()), null, null, null, null, null);
	}

	private static boolean validIssue(IssueGrantCommand value) {
		return value != null && v4(value.ownerId()) && v4(value.sessionId())
				&& v4(value.installationId()) && v4(value.clientRequestId())
				&& v4(value.installationGeneration()) && generation(value.expectedGrantGeneration())
				&& (value.deviceRegistrationId() == null || v4(value.deviceRegistrationId()));
	}

	private static boolean validRevoke(RevokeGrantCommand value) {
		return value != null && v4(value.ownerId()) && v4(value.sessionId())
				&& v4(value.installationId()) && v4(value.installationGeneration())
				&& value.expectedGrantGeneration() >= 1
				&& value.expectedGrantGeneration() <= MAX_SAFE;
	}

	private boolean validPutDevice(PutDeviceCommand value) {
		return value != null && v4(value.ownerId()) && v4(value.sessionId())
				&& v4(value.installationId()) && v4(value.installationGeneration())
				&& positiveGeneration(value.clientGeneration()) && "IOS".equals(value.platform())
				&& value.token() != null && value.token().matches("[0-9a-f]{2,512}")
				&& value.token().length() % 2 == 0
				&& value.environment() != null && value.environment().equals(this.allowedEnvironment)
				&& value.bundleId() != null && value.bundleId().equals(this.allowedBundleId)
				&& ("AUTHORIZED".equals(value.permission()) || "PROVISIONAL".equals(value.permission()));
	}

	private static boolean validDeleteDevice(DeleteDeviceCommand value) {
		return value != null && v4(value.ownerId()) && v4(value.sessionId())
				&& v4(value.installationId()) && v4(value.installationGeneration())
				&& positiveGeneration(value.clientGeneration());
	}

	private static boolean generation(long value) { return value >= 0 && value <= MAX_SAFE; }
	private static boolean positiveGeneration(long value) { return value >= 1 && value <= MAX_SAFE; }
	private static boolean v4(UUID value) { return value != null && value.version() == 4 && value.variant() == 2; }
	private static Instant min(Instant one, Instant two) { return one.isBefore(two) ? one : two; }
	private String randomBase64(int bytes) {
		byte[] value = new byte[bytes];
		this.random.nextBytes(value);
		try { return Base64.getUrlEncoder().withoutPadding().encodeToString(value); }
		finally { java.util.Arrays.fill(value, (byte) 0); }
	}
	private static OffsetDateTime timestamp(Instant value) { return value.atOffset(ZoneOffset.UTC); }
	private static Instant instant(ResultSet row, int column) throws SQLException { return row.getObject(column, OffsetDateTime.class).toInstant(); }
	private static Instant instant(ResultSet row, String column) throws SQLException { OffsetDateTime value = row.getObject(column, OffsetDateTime.class); return value == null ? null : value.toInstant(); }
	private static AccessRejected rejected(Reason reason) { return new AccessRejected(reason); }

	private static String grantSelect(String tail) {
		return """
				select id, owner_id, issuing_session_id, installation_id, installation_generation,
				 grant_generation, client_request_id, last_operation, request_digest_key_id,
				 request_digest, replay_key_id, replay_nonce, replay_ciphertext,
				 replay_expires_at, expires_at, revoked_at
				from pinpop.native_share_ingestion_grants
				""" + tail;
	}

	private GrantRow grantRow(ResultSet row, int number) throws SQLException {
		String keyId = row.getString("replay_key_id");
		return new GrantRow(row.getObject("id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getObject("issuing_session_id", UUID.class), row.getObject("installation_id", UUID.class),
				row.getObject("installation_generation", UUID.class), row.getLong("grant_generation"),
				row.getObject("client_request_id", UUID.class), row.getString("last_operation"),
				row.getString("request_digest_key_id"), row.getBytes("request_digest"),
				keyId == null ? null : new ExtractionDataCipher.Envelope(keyId,
						row.getBytes("replay_nonce"), row.getBytes("replay_ciphertext")),
				instant(row, "replay_expires_at"), instant(row, "expires_at"),
				instant(row, "revoked_at"));
	}

	private GrantAuthRow grantAuthRow(ResultSet row, int number) throws SQLException {
		return new GrantAuthRow(row.getObject("id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getObject("issuing_session_id", UUID.class), row.getLong("grant_generation"),
				row.getString("grant_verifier_key_id"), row.getBytes("grant_verifier"),
				row.getObject("bound_device_id", UUID.class),
				row.getObject("bound_device_generation", Long.class));
	}

	private static String deviceSelect(String tail) {
		return """
				select id, owner_id, session_id, installation_id, installation_generation,
				 client_generation, last_operation, last_request_key_id, last_request_verifier, status
				from pinpop.native_notification_devices
				""" + tail;
	}

	private DeviceRow deviceRow(ResultSet row, int number) throws SQLException {
		return new DeviceRow(row.getObject("id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getObject("session_id", UUID.class), row.getObject("installation_id", UUID.class),
				row.getObject("installation_generation", UUID.class), row.getLong("client_generation"),
				row.getString("last_operation"), row.getString("last_request_key_id"),
				row.getBytes("last_request_verifier"), row.getString("status"));
	}

	private record GrantRow(UUID id, UUID ownerId, UUID sessionId, UUID installationId,
			UUID installationGeneration, long generation, UUID clientRequestId,
			String lastOperation, String requestKeyId, byte[] requestDigest,
			ExtractionDataCipher.Envelope replayEnvelope, Instant replayExpiresAt,
			Instant expiresAt, Instant revokedAt) {}
	private record GrantAuthRow(UUID id, UUID ownerId, UUID sessionId, long generation,
			String keyId, byte[] verifier, UUID deviceId, Long deviceGeneration) {}
	private record DeviceRow(UUID id, UUID ownerId, UUID sessionId, UUID installationId,
			UUID installationGeneration, long generation, String operation, String requestKeyId,
			byte[] requestVerifier, String status) {
		boolean superseded() { return "REVOKED".equals(status) && "PUT".equals(operation); }
	}
	private record DeviceSnapshot(UUID id, long generation) {}
}
