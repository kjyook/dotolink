package com.pinpop.auth.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.login.OAuthProvider;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.model.AuthSessionClosedReason;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.PolicyEvidence;
import com.pinpop.auth.domain.model.SubjectLookup;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Fully-qualified {@link JdbcClient} implementation of the PP-126 one-row primitives. */
public final class JdbcAuthPersistenceAdapter
		implements AuthPersistencePort, AuthHandoffPersistencePort, AuthSessionPersistencePort,
		AuthMaintenancePort, AuthUnlinkPersistencePort {

	private static final int ATTEMPT_LOCK_FIRST = 0x50494E50;

	private static final int ATTEMPT_LOCK_SECOND = 0x41555448;

	private final JdbcClient jdbc;

	public JdbcAuthPersistenceAdapter(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Instant databaseNow() {
		return this.jdbc.sql("select statement_timestamp()")
				.query((rows, rowNumber) -> instant(rows, 1))
				.single();
	}

	@Override
	public void acquireSubjectLock(SubjectLookup subjectLookup) {
		SubjectLookup.AdvisoryLockKey key = subjectLookup.advisoryLockKey();
		this.jdbc.sql("select pg_advisory_xact_lock(:first, :second)")
				.param("first", key.first())
				.param("second", key.second())
				.query((rows, rowNumber) -> Boolean.TRUE)
				.single();
	}

	@Override
	public boolean tryAcquireSubjectLock(SubjectLookup subjectLookup) {
		SubjectLookup.AdvisoryLockKey key = subjectLookup.advisoryLockKey();
		return this.jdbc.sql("select pg_try_advisory_xact_lock(:first, :second)")
				.param("first", key.first())
				.param("second", key.second())
				.query(Boolean.class)
				.single();
	}

    @Override public Optional<OAuthProvider> findAccountProvider(UUID userId) {
        return this.jdbc.sql("select provider from pinpop.auth_oauth_identities where user_id = :id")
                .param("id", userId).query((rows, n) -> OAuthProvider.fromWire(rows.getString("provider"))).optional();
    }

	@Override
	public IdentityLookup findIdentity(SubjectLookup subjectLookup, boolean forUpdate) {
		String profileJoin = forUpdate ? """
				left join lateral (
				  select locked_profile.*
				  from pinpop.auth_user_profiles locked_profile
				  where locked_profile.user_id = u.id
				  for update
				) p on true
				""" : "left join pinpop.auth_user_profiles p on p.user_id = u.id\n";
		String lock = forUpdate ? " for update of i, u" : "";
		return this.jdbc.sql("""
				select i.id as identity_id, i.user_id, i.provider, u.status,
				       p.id as profile_id, p.updated_at as profile_updated_at,
				       i.subject_key_id, i.subject_nonce, i.subject_ciphertext,
				       p.email_key_id, p.email_nonce, p.email_ciphertext,
				       p.name_key_id, p.name_nonce, p.name_ciphertext
				from pinpop.auth_oauth_identities i
				join pinpop.auth_users u on u.id = i.user_id
				""" + profileJoin + """
				where i.provider = :provider
				  and i.subject_lookup_key_id = :key_id
				  and i.subject_lookup_hmac = :hmac
				""" + lock)
				.param("provider", subjectLookup.provider().wireValue())
				.param("key_id", subjectLookup.keyId())
				.param("hmac", subjectLookup.hmac())
				.query((rows, rowNumber) -> identity(rows))
				.optional()
				.orElseGet(IdentityLookup::missing);
	}

	@Override
	public boolean hasActiveWithdrawal(SubjectLookup subjectLookup) {
		return this.jdbc.sql("""
				select exists (
				  select 1 from pinpop.auth_withdrawal_tombstones
				  where subject_lookup_key_id = :key_id
				    and subject_lookup_hmac = :hmac
				    and status in ('PENDING', 'PROCESSING')
				)
				""")
				.param("key_id", subjectLookup.keyId())
				.param("hmac", subjectLookup.hmac())
				.query(Boolean.class)
				.single();
	}

	@Override
	public long maxActiveFenceOrder(SubjectLookup subjectLookup, Instant databaseNow) {
		return this.jdbc.sql("""
				select coalesce(max(fence_order), 0)
				from pinpop.auth_unlink_events
				where subject_lookup_key_id = :key_id
				  and subject_lookup_hmac = :hmac
				  and fence_expires_at > :db_now
				""")
				.param("key_id", subjectLookup.keyId())
				.param("hmac", subjectLookup.hmac())
				.param("db_now", timestamp(databaseNow))
				.query(Long.class)
				.single();
	}

	@Override
	public Optional<PolicyEvidence> findPolicyAcceptance(UUID userId, String termsVersion,
			String privacyVersion, boolean forUpdate) {
		String lock = forUpdate ? " for update" : "";
		return this.jdbc.sql("""
				select terms_version, privacy_version, acceptance_source,
				       kakao_terms_tag, kakao_privacy_tag,
				       kakao_terms_agreed_at, kakao_privacy_agreed_at
				from pinpop.auth_policy_acceptances
				where user_id = :user_id and terms_version = :terms_version
				  and privacy_version = :privacy_version
				""" + lock)
				.param("user_id", userId)
				.param("terms_version", termsVersion)
				.param("privacy_version", privacyVersion)
				.query((rows, rowNumber) -> new PolicyEvidence(
						rows.getString("terms_version"), rows.getString("privacy_version"),
						com.pinpop.auth.domain.model.PolicyAcceptanceSource.valueOf(
								rows.getString("acceptance_source")),
						rows.getString("kakao_terms_tag"), rows.getString("kakao_privacy_tag"),
						instant(rows, "kakao_terms_agreed_at"),
						instant(rows, "kakao_privacy_agreed_at")))
				.optional();
	}

	@Override
	public boolean isKakaoPolicyMappingHistoricallyCompatible(PolicyDescriptor currentPolicy) {
		if (currentPolicy == null || !currentPolicy.present()) {
			throw new IllegalArgumentException("current Kakao policy mapping is required");
		}
		return this.jdbc.sql("""
				select not exists (
				  select 1 from pinpop.auth_policy_acceptances
				  where acceptance_source = 'KAKAO_SYNC'
				    and (
				      (kakao_terms_tag = :terms_tag and terms_version <> :terms_version)
				      or kakao_privacy_tag = :terms_tag
				      or (terms_version = :terms_version and kakao_terms_tag <> :terms_tag)
				      or (kakao_privacy_tag = :privacy_tag
				          and privacy_version <> :privacy_version)
				      or kakao_terms_tag = :privacy_tag
				      or (privacy_version = :privacy_version
				          and kakao_privacy_tag <> :privacy_tag)
				    )
				)
				""")
				.param("terms_version", currentPolicy.termsVersion())
				.param("privacy_version", currentPolicy.privacyVersion())
				.param("terms_tag", currentPolicy.termsTag())
				.param("privacy_tag", currentPolicy.privacyTag())
				.query(Boolean.class)
				.single();
	}

	@Override
	public boolean replaceIdentityCiphertext(UUID identityId, EncryptedValue expected,
			EncryptedValue replacement) {
		return replaceIdentity(identityId, expected, replacement);
	}

	@Override
	public boolean replaceProfile(UUID profileId, EncryptedProfile expected,
			Instant expectedUpdatedAt, EncryptedProfile replacement,
			Instant replacementUpdatedAt) {
		return replaceProfileRow(profileId, expected, expectedUpdatedAt, replacement,
				replacementUpdatedAt);
	}

	@Override
	public byte[] ensureAndReadSubjectLookupSentinel(byte[] expectedSentinel) {
		if (expectedSentinel == null || expectedSentinel.length != 32) {
			throw new IllegalArgumentException("subject sentinel must be 32 bytes");
		}
		this.jdbc.sql("""
				insert into pinpop.auth_crypto_metadata (
				  singleton_id, schema_version, subject_lookup_key_id,
				  verification_sentinel_hmac, created_at
				)
				select 1, 1, 'subject-lookup-v1', :sentinel, statement_timestamp()
				where not exists (select 1 from pinpop.auth_crypto_metadata)
				  and not exists (
				    select 1 from pinpop.auth_oauth_identities where subject_lookup_hmac is not null
				    union all
				    select 1 from pinpop.auth_native_tickets where subject_lookup_hmac is not null
				    union all
				    select 1 from pinpop.auth_signup_continuations where subject_lookup_hmac is not null
				    union all
				    select 1 from pinpop.auth_withdrawal_tombstones where subject_lookup_hmac is not null
				    union all
				    select 1 from pinpop.auth_unlink_events where subject_lookup_hmac is not null
				  )
				on conflict (singleton_id) do nothing
				""")
				.param("sentinel", expectedSentinel)
				.update();
		return this.jdbc.sql("""
				select verification_sentinel_hmac
				from pinpop.auth_crypto_metadata
				where singleton_id = 1 and schema_version = 1
				  and subject_lookup_key_id = 'subject-lookup-v1'
				""")
				.query(byte[].class)
				.optional()
				.map(value -> Arrays.copyOf(value, value.length))
				.orElseThrow(() -> new IllegalStateException(
						"subject lookup sentinel is absent while persisted references exist"));
	}

	@Override
	public AttemptReservation reserveLoginAttempt(NewLoginAttempt attempt,
			int globalOutstandingLimit, int webRollingLimit) {
		if (globalOutstandingLimit <= 0 || webRollingLimit <= 0) {
			throw new IllegalArgumentException("attempt limits must be positive");
		}
		this.jdbc.sql("select pg_advisory_xact_lock(:first, :second)")
				.param("first", ATTEMPT_LOCK_FIRST)
				.param("second", ATTEMPT_LOCK_SECOND)
				.query((rows, rowNumber) -> Boolean.TRUE)
				.single();
		Instant now = databaseNow();
		this.jdbc.sql("""
				update pinpop.auth_login_attempts
				set status = 'TERMINAL', pkce_ciphertext = null, pkce_key_id = null,
				    pkce_nonce = null, apple_nonce_digest = null, browser_binding_hmac = null,
				    browser_binding_key_id = null, native_ticket_challenge = null,
				    resolved_at = :now
				where status in ('PENDING', 'PROCESSING') and expires_at <= :now
				""")
				.param("now", timestamp(now))
				.update();
		long outstanding = this.jdbc.sql("""
				select count(*) from pinpop.auth_login_attempts
				where status in ('PENDING', 'PROCESSING')
				""")
				.query(Long.class)
				.single();
		if (outstanding >= globalOutstandingLimit) {
			return AttemptReservation.GLOBAL_LIMIT;
		}
		if (attempt.channel() == AuthChannel.WEB) {
			long recent = this.jdbc.sql("""
					select count(*) from pinpop.auth_login_attempts
					where csrf_rate_key_id = :key_id and csrf_rate_key_hmac = :hmac
					  and created_at > :boundary
					""")
					.param("key_id", attempt.csrfRateKey().keyId())
					.param("hmac", attempt.csrfRateKey().digest())
					.param("boundary", timestamp(now.minusSeconds(600)))
					.query(Long.class)
					.single();
			if (recent >= webRollingLimit) {
				return AttemptReservation.WEB_ROLLING_LIMIT;
			}
		}
		insertAttempt(attempt, now);
		return AttemptReservation.CREATED;
	}

	@Override
	public Optional<PendingLoginAttempt> findPendingLoginAttempt(byte[] stateDigest) {
		return this.jdbc.sql("""
				select channel, expires_at, provider, native_ticket_challenge
				from pinpop.auth_login_attempts
				where state_digest = :state_digest and status = 'PENDING'
				  and statement_timestamp() < expires_at
				""")
				.param("state_digest", requireStateDigest(stateDigest))
				.query((rows, rowNumber) -> new PendingLoginAttempt(
						channel(rows.getString("channel")),
						instant(rows, "expires_at"), OAuthProvider.fromWire(rows.getString("provider")), rows.getBytes("native_ticket_challenge")))
				.optional();
	}

	@Override
	public Optional<LoginAttempt> claimWebLoginAttempt(byte[] stateDigest,
			List<KeyedDigest> browserBindingCandidates) {
		String bindingPredicate = keyedDigestPredicate(
				"a", "browser_binding_key_id", "browser_binding_hmac",
				browserBindingCandidates == null ? 0 : browserBindingCandidates.size());
		Map<String, Object> values = keyedDigestParams(browserBindingCandidates);
		values.put("state_digest", requireStateDigest(stateDigest));
		return claimLoginAttempt("web", bindingPredicate, values);
	}

	@Override
	public Optional<LoginAttempt> claimNativeLoginAttempt(byte[] stateDigest) {
		return claimLoginAttempt("native", "true",
				Map.of("state_digest", requireStateDigest(stateDigest)));
	}

    @Override
    public Optional<LoginAttempt> claimKakaoNativeProofAttempt(byte[] stateDigest, byte[] challenge) {
        return claimLoginAttempt("native", "a.native_ticket_challenge = :challenge",
                Map.of("state_digest", requireStateDigest(stateDigest), "provider", "kakao", "challenge", challenge));
    }

    @Override
    public Optional<LoginAttempt> claimAppleLoginAttempt(byte[] stateDigest, byte[] challenge) {
        return claimLoginAttempt("native", "a.native_ticket_challenge = :challenge",
                Map.of("state_digest", requireStateDigest(stateDigest), "provider", "apple", "challenge", challenge));
    }

    @Override
    public Optional<AppleIdentity> findAppleIdentity(UUID userId, boolean forUpdate) {
        return this.jdbc.sql("""
                select id, user_id, provider, subject_lookup_key_id, subject_lookup_hmac,
                  subject_key_id, subject_nonce, subject_ciphertext,
                  apple_refresh_key_id, apple_refresh_nonce, apple_refresh_ciphertext,
                  apple_grant_generation, apple_grant_last_check_at
                from pinpop.auth_oauth_identities where user_id=:user_id and provider='apple'
                """ + (forUpdate ? " for update" : ""))
                .param("user_id", userId).query((rows, n) -> new AppleIdentity(
                    rows.getObject("id", UUID.class), rows.getObject("user_id", UUID.class), nullableLookup(rows),
                    nullableEncrypted(rows, "subject"), nullableEncrypted(rows, "apple_refresh"),
                    rows.getObject("apple_grant_generation", UUID.class), instant(rows, "apple_grant_last_check_at"))).optional();
    }

    @Override
    public boolean claimAppleGrantCheck(UUID identityId, UUID generation, Instant now) {
        return this.jdbc.sql("""
                update pinpop.auth_oauth_identities set apple_grant_last_check_at=:now
                where id=:id and provider='apple' and apple_grant_generation=:generation
                  and apple_grant_last_check_at <= :now - interval '24 hours'
                """).param("id", identityId).param("generation", generation).param("now", timestamp(now)).update() == 1;
    }

    @Override
    public boolean completeAppleGrantCheck(UUID identityId, UUID generation, EncryptedValue replacement,
            UUID replacementGeneration, boolean invalid) {
        if (!invalid && (replacement == null || replacementGeneration == null)) {
            throw new IllegalArgumentException("replacement Apple grant is incomplete");
        }
        Map<String, Object> values = new HashMap<>();
        values.put("id", identityId); values.put("generation", generation);
        values.put("kid", invalid ? null : replacement.keyId());
        values.put("nonce", invalid ? null : replacement.nonce());
        values.put("ciphertext", invalid ? null : replacement.ciphertext());
        values.put("next_generation", invalid ? null : replacementGeneration);
        values.put("invalid", invalid);
        return this.jdbc.sql("""
                update pinpop.auth_oauth_identities
                set apple_refresh_key_id=:kid, apple_refresh_nonce=:nonce, apple_refresh_ciphertext=:ciphertext,
                    apple_grant_generation=:next_generation,
                    apple_grant_last_check_at=case when :invalid then null else apple_grant_last_check_at end
                where id=:id and provider='apple' and apple_grant_generation=:generation
                """).params(values).update() == 1;
    }

    @Override
    public void replaceAppleIdentityToken(UUID identityId, EncryptedValue token, UUID generation, Instant checkedAt) {
        int rows = this.jdbc.sql("""
                update pinpop.auth_oauth_identities
                set apple_refresh_ciphertext = :ciphertext, apple_refresh_key_id = :kid, apple_refresh_nonce = :nonce,
                    apple_grant_generation = :generation, apple_grant_last_check_at = :checked
                where id = :id and provider = 'apple'
                """).param("id", identityId).param("ciphertext", token.ciphertext()).param("kid", token.keyId())
                .param("nonce", token.nonce()).param("generation", generation).param("checked", timestamp(checkedAt)).update();
        if (rows != 1) throw new IllegalStateException("Apple identity token update lost its row lock");
    }

    @Override
    public void replaceAppleIdentityTokenFromSignup(UUID identityId, EncryptedValue token, UUID generation, Instant authenticatedAt) {
        var current = this.jdbc.sql("select apple_grant_last_check_at from pinpop.auth_oauth_identities where id=:id and provider='apple' and apple_refresh_key_id is not null for update")
                .param("id", identityId).query((rows, n) -> instant(rows, "apple_grant_last_check_at")).optional()
                .orElseThrow(() -> new IllegalStateException("Apple identity requires fresh authentication"));
        if (current.isBefore(authenticatedAt)) replaceAppleIdentityToken(identityId, token, generation, authenticatedAt);
    }

    @Override
    public void storeAppleContinuationToken(UUID continuationId, EncryptedValue token) {
        int rows = this.jdbc.sql("""
                update pinpop.auth_signup_continuations
                set apple_refresh_ciphertext = :ciphertext, apple_refresh_key_id = :kid, apple_refresh_nonce = :nonce
                where id = :id and provider = 'apple' and status = 'PENDING'
                """).param("id", continuationId).param("ciphertext", token.ciphertext()).param("kid", token.keyId())
                .param("nonce", token.nonce()).update();
        if (rows != 1) throw new IllegalStateException("Apple signup token update lost its row lock");
    }

    @Override
    public EncryptedValue lockAppleContinuationToken(UUID continuationId) {
        return this.jdbc.sql("""
                select apple_refresh_ciphertext, apple_refresh_key_id, apple_refresh_nonce
                from pinpop.auth_signup_continuations where id = :id and provider = 'apple' and status = 'PENDING' for update
                """).param("id", continuationId).query((rows, n) -> nullableEncrypted(rows, "apple_refresh")).optional().orElse(null);
    }

	private Optional<LoginAttempt> claimLoginAttempt(String channel, String bindingPredicate,
			Map<String, Object> parameters) {
		Map<String, Object> values = new HashMap<>(parameters);
		values.put("channel", channel);
        values.putIfAbsent("provider", "kakao");
		return this.jdbc.sql("""
				update pinpop.auth_login_attempts as a
				set status = 'PROCESSING'
				where state_digest = :state_digest and status = 'PENDING'
				  and channel = :channel and provider = :provider and statement_timestamp() < expires_at
				  and %s
				returning id, security_order, channel, return_target, provider, apple_nonce_digest, apple_client_id,
				  pkce_key_id, pkce_nonce, pkce_ciphertext, native_ticket_challenge,
				  policy_terms_version, policy_privacy_version,
				  kakao_terms_tag, kakao_privacy_tag, expires_at
				""".formatted(bindingPredicate))
				.params(values)
				.query((rows, rowNumber) -> attempt(rows))
				.optional();
	}

	@Override
	public Optional<LoginAttempt> lockProcessingLoginAttempt(UUID attemptId) {
		if (attemptId == null) {
			throw new IllegalArgumentException("attempt id is required");
		}
		return this.jdbc.sql("""
				select id, security_order, channel, return_target, provider, apple_nonce_digest, apple_client_id,
				  pkce_key_id, pkce_nonce, pkce_ciphertext, native_ticket_challenge,
				  policy_terms_version, policy_privacy_version,
				  kakao_terms_tag, kakao_privacy_tag, expires_at
				from pinpop.auth_login_attempts
				where id = :id and status = 'PROCESSING'
				for update
				""")
				.param("id", attemptId)
				.query((rows, rowNumber) -> attempt(rows))
				.optional();
	}

	@Override
	public boolean resolveLoginAttempt(UUID attemptId, boolean consumed, Instant databaseNow) {
		if (attemptId == null || databaseNow == null) {
			throw new IllegalArgumentException("attempt resolution id and clock are required");
		}
		return this.jdbc.sql("""
				update pinpop.auth_login_attempts
				set status = :status, pkce_ciphertext = null, pkce_key_id = null,
				    pkce_nonce = null, apple_nonce_digest = null, browser_binding_hmac = null,
				    browser_binding_key_id = null, native_ticket_challenge = null,
				    resolved_at = :db_now
				where id = :id and status = 'PROCESSING'
				""")
				.param("status", consumed ? "CONSUMED" : "TERMINAL")
				.param("db_now", timestamp(databaseNow))
				.param("id", attemptId)
				.update() == 1;
	}

	@Override
	public void insertUser(NewUser user) {
		this.jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', :created_at, :created_at)
				""")
				.param("id", user.id())
				.param("created_at", timestamp(user.createdAt()))
				.update();
	}

	@Override
	public void insertIdentity(NewIdentity identity) {
		this.jdbc.sql("""
				insert into pinpop.auth_oauth_identities (
				  id, user_id, provider, subject_lookup_hmac, subject_lookup_key_id,
				  subject_ciphertext, subject_key_id, subject_nonce, created_at
				) values (
				  :id, :user_id, :provider, :lookup_hmac, :lookup_key_id,
				  :ciphertext, :key_id, :nonce, :created_at
				)
				""")
				.param("provider", identity.subjectLookup().provider().wireValue())
				.param("id", identity.id())
				.param("user_id", identity.userId())
				.param("lookup_hmac", identity.subjectLookup().hmac())
				.param("lookup_key_id", identity.subjectLookup().keyId())
				.param("ciphertext", identity.encryptedSubject().ciphertext())
				.param("key_id", identity.encryptedSubject().keyId())
				.param("nonce", identity.encryptedSubject().nonce())
				.param("created_at", timestamp(identity.createdAt()))
				.update();
	}

	@Override
	public void insertProfile(NewProfile profile) {
		this.jdbc.sql("""
				insert into pinpop.auth_user_profiles (
				  id, user_id, email_ciphertext, email_key_id, email_nonce,
				  name_ciphertext, name_key_id, name_nonce, source, updated_at
				) values (
				  :id, :user_id, :email_ciphertext, :email_key_id, :email_nonce,
				  :name_ciphertext, :name_key_id, :name_nonce, :source, :updated_at
				)
				""")
				.params(profileParams(profile))
				.update();
	}

	@Override
	public void insertPolicyAcceptance(UUID id, UUID userId, PolicyEvidence evidence,
			Instant acceptedAt) {
		if (id == null || userId == null || evidence == null || acceptedAt == null) {
			throw new IllegalArgumentException("policy acceptance is incomplete");
		}
		Map<String, Object> values = new HashMap<>();
		values.put("id", id);
		values.put("user_id", userId);
		values.put("terms_version", evidence.termsVersion());
		values.put("privacy_version", evidence.privacyVersion());
		values.put("source", evidence.source().name());
		values.put("terms_tag", evidence.termsTag());
		values.put("privacy_tag", evidence.privacyTag());
		values.put("terms_agreed_at", timestamp(evidence.termsAgreedAt()));
		values.put("privacy_agreed_at", timestamp(evidence.privacyAgreedAt()));
		values.put("accepted_at", timestamp(acceptedAt));
		this.jdbc.sql("""
				insert into pinpop.auth_policy_acceptances (
				  id, user_id, terms_version, privacy_version, acceptance_source,
				  kakao_terms_tag, kakao_privacy_tag,
				  kakao_terms_agreed_at, kakao_privacy_agreed_at, accepted_at
				) values (
				  :id, :user_id, :terms_version, :privacy_version, :source,
				  :terms_tag, :privacy_tag, :terms_agreed_at, :privacy_agreed_at,
				  :accepted_at
				)
				on conflict (user_id, terms_version, privacy_version) do nothing
				""")
				.params(values)
				.update();
	}

	@Override
	public void insertSession(NewSession session) {
		Map<String, Object> values = new HashMap<>();
		values.put("id", session.id());
		values.put("user_id", session.userId());
		values.put("family_id", session.familyId());
		values.put("client_kind", session.channel().databaseClientKind());
		values.put("status", session.status().name());
		values.put("csrf_hmac", session.csrfBinding() == null ? null
				: session.csrfBinding().digest());
		values.put("csrf_key_id", session.csrfBinding() == null ? null
				: session.csrfBinding().keyId());
		values.put("created_at", timestamp(session.createdAt()));
		values.put("confirmed_at", timestamp(session.confirmedAt()));
		values.put("idle_expires_at", timestamp(session.idleExpiresAt()));
		values.put("absolute_expires_at", timestamp(session.absoluteExpiresAt()));
		this.jdbc.sql("""
				insert into pinpop.auth_sessions (
				  id, user_id, family_id, client_kind, status, csrf_hmac, csrf_key_id,
				  created_at, confirmed_at, last_refreshed_at,
				  idle_expires_at, absolute_expires_at
				) values (
				  :id, :user_id, :family_id, :client_kind, :status, :csrf_hmac, :csrf_key_id,
				  :created_at, :confirmed_at, :created_at,
				  :idle_expires_at, :absolute_expires_at
				)
				""")
				.params(values)
				.update();
	}

	@Override
	public void insertNativeTicket(NewNativeTicket ticket) {
		int inserted = this.jdbc.sql("""
				insert into pinpop.auth_native_tickets (
				  id, attempt_id, provider, status, credential_hmac, credential_key_id,
				  verifier_challenge, subject_lookup_hmac, subject_lookup_key_id,
				  subject_ciphertext, subject_key_id, subject_nonce,
				  email_ciphertext, email_key_id, email_nonce,
				  name_ciphertext, name_key_id, name_nonce, created_at, expires_at
				)
				select :id, a.id, a.provider, 'PENDING', :credential_hmac, :credential_key_id,
				  a.native_ticket_challenge, :lookup_hmac, :lookup_key_id,
				  :subject_ciphertext, :subject_key_id, :subject_nonce,
				  :email_ciphertext, :email_key_id, :email_nonce,
				  :name_ciphertext, :name_key_id, :name_nonce,
				  :created_at, :created_at + interval '30 seconds'
				from pinpop.auth_login_attempts a
				where a.id = :attempt_id
				  and a.status = 'PROCESSING' and a.provider = :provider
				  and a.expires_at > :created_at
				  and a.channel = 'native'
				  and a.native_ticket_challenge = :verifier
				""")
				.params(ticketParams(ticket))
				.update();
		if (inserted != 1) {
			throw new IllegalStateException(
					"Native ticket origin does not match the claimed Native attempt");
		}
	}

	@Override
	public void insertSignupContinuation(NewSignupContinuation continuation) {
		Map<String, Object> values = ticketMaterialParams(
				continuation.credential(), continuation.verifierChallenge(),
				continuation.subjectLookup(), continuation.subject(), continuation.profile());
		values.put("id", continuation.id());
		values.put("attempt_id", continuation.attemptId());
		values.put("security_order", continuation.securityOrder());
		values.put("channel", continuation.channel().wireValue());
		values.put("return_target", continuation.returnTarget());
		values.put("created_at", timestamp(continuation.createdAt()));
		int inserted = this.jdbc.sql("""
				insert into pinpop.auth_signup_continuations (
				  id, attempt_id, security_order, provider, channel, return_target, status,
				  credential_hmac, credential_key_id, verifier_challenge,
				  subject_lookup_hmac, subject_lookup_key_id,
				  subject_ciphertext, subject_key_id, subject_nonce,
				  email_ciphertext, email_key_id, email_nonce,
				  name_ciphertext, name_key_id, name_nonce, created_at, expires_at
				)
				select :id, a.id, a.security_order, a.provider, a.channel, a.return_target, 'PENDING',
				  :credential_hmac, :credential_key_id,
				  case when a.channel = 'native' then a.native_ticket_challenge else null end,
				  :lookup_hmac, :lookup_key_id,
				  :subject_ciphertext, :subject_key_id, :subject_nonce,
				  :email_ciphertext, :email_key_id, :email_nonce,
				  :name_ciphertext, :name_key_id, :name_nonce,
				  :created_at, :created_at + interval '10 minutes'
				from pinpop.auth_login_attempts a
				where a.id = :attempt_id
				  and a.status = 'PROCESSING' and a.provider = :provider
				  and a.expires_at > :created_at
				  and a.security_order = :security_order
				  and a.channel = :channel
				  and a.return_target = :return_target
				  and (
				    (a.channel = 'web' and cast(:verifier as bytea) is null)
				    or (a.channel = 'native'
				      and a.native_ticket_challenge is not null
				      and a.native_ticket_challenge = :verifier)
				  )
				""")
				.params(values)
				.update();
		if (inserted != 1) {
			throw new IllegalStateException(
					"Signup continuation origin does not match the claimed login attempt");
		}
	}

	@Override
	public Optional<NativeTicket> findNativeTicket(List<KeyedDigest> credentialCandidates) {
		return this.jdbc.sql(nativeTicketSelect("""
				where %s
				""".formatted(credentialPredicate("t", credentialCandidates.size()))))
				.params(credentialParams(credentialCandidates))
				.query((rows, rowNumber) -> nativeTicket(rows))
				.optional();
	}

	@Override
	public Optional<NativeTicket> lockNativeTicket(UUID ticketId) {
		return this.jdbc.sql(nativeTicketSelect("""
				where t.id = :id
				for update of t
				"""))
				.param("id", ticketId)
				.query((rows, rowNumber) -> nativeTicket(rows))
				.optional();
	}

	@Override
	public boolean consumeNativeTicket(UUID ticketId, Instant databaseNow,
			EncryptedValue sealedResponse) {
		return this.jdbc.sql("""
				update pinpop.auth_native_tickets
				set status = 'CONSUMED', subject_lookup_hmac = null,
				    subject_lookup_key_id = null, subject_ciphertext = null,
				    subject_key_id = null, subject_nonce = null,
				    email_ciphertext = null, email_key_id = null, email_nonce = null,
				    name_ciphertext = null, name_key_id = null, name_nonce = null,
				    sealed_response = :response_ciphertext,
				    sealed_response_key_id = :response_key_id,
				    sealed_response_nonce = :response_nonce,
				    sealed_response_until = :db_now + interval '30 seconds'
				where id = :id and status = 'PENDING' and :db_now < expires_at
				""")
				.param("response_ciphertext", sealedResponse.ciphertext())
				.param("response_key_id", sealedResponse.keyId())
				.param("response_nonce", sealedResponse.nonce())
				.param("db_now", timestamp(databaseNow))
				.param("id", ticketId)
				.update() == 1;
	}

	@Override
	public boolean expireNativeTicket(UUID ticketId) {
		return this.jdbc.sql("""
				update pinpop.auth_native_tickets
				set status = 'EXPIRED', credential_hmac = null, credential_key_id = null,
				    verifier_challenge = null, subject_lookup_hmac = null,
				    subject_lookup_key_id = null, subject_ciphertext = null,
				    subject_key_id = null, subject_nonce = null,
				    email_ciphertext = null, email_key_id = null, email_nonce = null,
				    name_ciphertext = null, name_key_id = null, name_nonce = null,
				    sealed_response = null, sealed_response_key_id = null,
				    sealed_response_nonce = null, sealed_response_until = null
				where id = :id and status = 'PENDING'
				""")
				.param("id", ticketId)
				.update() == 1;
	}

	@Override
	public boolean cleanConsumedNativeTicket(UUID ticketId, Instant databaseNow) {
		return this.jdbc.sql("""
				update pinpop.auth_native_tickets
				set credential_hmac = null, credential_key_id = null,
				    verifier_challenge = null, sealed_response = null,
				    sealed_response_key_id = null, sealed_response_nonce = null,
				    sealed_response_until = null
				where id = :id and status = 'CONSUMED'
				  and sealed_response_until <= :db_now
				""")
				.param("id", ticketId)
				.param("db_now", timestamp(databaseNow))
				.update() == 1;
	}

	@Override
	public Optional<SignupContinuation> findSignupContinuation(
			List<KeyedDigest> credentialCandidates) {
		return this.jdbc.sql(signupContinuationSelect("""
				where %s
				""".formatted(credentialPredicate("c", credentialCandidates.size()))))
				.params(credentialParams(credentialCandidates))
				.query((rows, rowNumber) -> signupContinuation(rows))
				.optional();
	}

	@Override
	public Optional<SignupContinuation> lockSignupContinuation(UUID continuationId) {
		return this.jdbc.sql(signupContinuationSelect("""
				where c.id = :id
				for update of c
				"""))
				.param("id", continuationId)
				.query((rows, rowNumber) -> signupContinuation(rows))
				.optional();
	}

	@Override
	public boolean consumeSignupContinuation(UUID continuationId, Instant databaseNow,
			EncryptedValue sealedResponse) {
		return this.jdbc.sql("""
				update pinpop.auth_signup_continuations
				set apple_refresh_ciphertext = null, apple_refresh_key_id = null, apple_refresh_nonce = null,
                    status = 'CONSUMED', subject_lookup_hmac = null,
				    subject_lookup_key_id = null, subject_ciphertext = null,
				    subject_key_id = null, subject_nonce = null,
				    email_ciphertext = null, email_key_id = null, email_nonce = null,
				    name_ciphertext = null, name_key_id = null, name_nonce = null,
				    sealed_response = :response_ciphertext,
				    sealed_response_key_id = :response_key_id,
				    sealed_response_nonce = :response_nonce,
				    sealed_response_until = :db_now + interval '30 seconds',
				    resolved_at = :db_now
				where id = :id and status = 'PENDING' and :db_now < expires_at
				""")
				.param("response_ciphertext", sealedResponse.ciphertext())
				.param("response_key_id", sealedResponse.keyId())
				.param("response_nonce", sealedResponse.nonce())
				.param("db_now", timestamp(databaseNow))
				.param("id", continuationId)
				.update() == 1;
	}

	@Override
	public boolean closeSignupContinuation(UUID continuationId,
			SignupContinuationStatus terminalStatus, Instant databaseNow) {
		if (terminalStatus == null || !terminalStatus.isTerminalSink()) {
			throw new IllegalArgumentException("continuation close requires a terminal sink");
		}
		return this.jdbc.sql("""
				update pinpop.auth_signup_continuations
				set apple_refresh_ciphertext = null, apple_refresh_key_id = null, apple_refresh_nonce = null,
                    status = :status, credential_hmac = null, credential_key_id = null,
				    verifier_challenge = null, subject_lookup_hmac = null,
				    subject_lookup_key_id = null, subject_ciphertext = null,
				    subject_key_id = null, subject_nonce = null,
				    email_ciphertext = null, email_key_id = null, email_nonce = null,
				    name_ciphertext = null, name_key_id = null, name_nonce = null,
				    sealed_response = null, sealed_response_key_id = null,
				    sealed_response_nonce = null, sealed_response_until = null,
				    resolved_at = :db_now
				where id = :id and status = 'PENDING'
				""")
				.param("status", terminalStatus.name())
				.param("db_now", timestamp(databaseNow))
				.param("id", continuationId)
				.update() == 1;
	}

	@Override
	public boolean cleanConsumedSignupContinuation(UUID continuationId,
			Instant databaseNow) {
		return this.jdbc.sql("""
				update pinpop.auth_signup_continuations
				set apple_refresh_ciphertext = null, apple_refresh_key_id = null, apple_refresh_nonce = null,
                    credential_hmac = null, credential_key_id = null,
				    verifier_challenge = null, sealed_response = null,
				    sealed_response_key_id = null, sealed_response_nonce = null,
				    sealed_response_until = null
				where id = :id and status = 'CONSUMED'
				  and sealed_response_until <= :db_now
				""")
				.param("id", continuationId)
				.param("db_now", timestamp(databaseNow))
				.update() == 1;
	}

	@Override
	public void insertAccessCredential(NewAccessCredential credential) {
		this.jdbc.sql("""
				insert into pinpop.auth_access_credentials (
				  id, session_id, credential_hmac, credential_key_id,
				  status, issued_at, expires_at
				) values (
				  :id, :session_id, :credential_hmac, :credential_key_id,
				  'ACTIVE', :issued_at, :expires_at
				)
				""")
				.param("id", credential.id())
				.param("session_id", credential.sessionId())
				.param("credential_hmac", credential.credential().digest())
				.param("credential_key_id", credential.credential().keyId())
				.param("issued_at", timestamp(credential.issuedAt()))
				.param("expires_at", timestamp(credential.expiresAt()))
				.update();
	}

	@Override
	public void insertRefreshCredential(NewRefreshCredential credential) {
		this.jdbc.sql("""
				insert into pinpop.auth_refresh_credentials (
				  id, session_id, credential_hmac, credential_key_id,
				  status, issued_at, expires_at
				) values (
				  :id, :session_id, :credential_hmac, :credential_key_id,
				  'ACTIVE', :issued_at, :expires_at
				)
				""")
				.param("id", credential.id())
				.param("session_id", credential.sessionId())
				.param("credential_hmac", credential.credential().digest())
				.param("credential_key_id", credential.credential().keyId())
				.param("issued_at", timestamp(credential.issuedAt()))
				.param("expires_at", timestamp(credential.expiresAt()))
				.update();
	}

	@Override
	public Optional<AccessCredential> findAccessCredential(List<KeyedDigest> candidates) {
		return this.jdbc.sql("""
				select a.id, a.session_id, a.status as credential_status, a.expires_at,
				       a.credential_key_id, a.credential_hmac,
				       s.user_id, s.client_kind, s.status as session_status,
				       s.csrf_key_id, s.csrf_hmac,
				       s.idle_expires_at, s.absolute_expires_at, u.status as account_status,
				       exists (
				         select 1 from pinpop.auth_oauth_identities i
				         join pinpop.auth_withdrawal_tombstones t
				           on t.provider = i.provider
				          and t.subject_lookup_key_id = i.subject_lookup_key_id
				          and t.subject_lookup_hmac = i.subject_lookup_hmac
				         where i.user_id = s.user_id
				           and t.status in ('PENDING', 'PROCESSING')
				       ) as withdrawal_pending
				from pinpop.auth_access_credentials a
				join pinpop.auth_sessions s on s.id = a.session_id
				join pinpop.auth_users u on u.id = s.user_id
				where %s
				""".formatted(credentialPredicate("a", candidates.size())))
				.params(credentialParams(candidates))
				.query((rows, rowNumber) -> accessCredential(rows))
				.optional();
	}

	@Override
	public Optional<RefreshCredential> findRefreshCredential(List<KeyedDigest> candidates) {
		return this.jdbc.sql(refreshCredentialSelect("""
				where %s
				""".formatted(credentialPredicate("r", candidates.size()))))
				.params(credentialParams(candidates))
				.query((rows, rowNumber) -> refreshCredential(rows))
				.optional();
	}

	@Override
	public Optional<RefreshCredential> lockRefreshCredential(UUID credentialId) {
		if (credentialId == null) {
			throw new IllegalArgumentException("refresh credential id is required");
		}
		Optional<UUID> sessionId = this.jdbc.sql("""
				select s.id
				from pinpop.auth_sessions s
				join pinpop.auth_refresh_credentials r on r.session_id = s.id
				where r.id = :id
				for update of s
				""")
				.param("id", credentialId)
				.query(UUID.class)
				.optional();
		if (sessionId.isEmpty()) {
			return Optional.empty();
		}
		return this.jdbc.sql(refreshCredentialSelect("""
				where r.id = :id and r.session_id = :session_id
				for update of r
				"""))
				.param("id", credentialId)
				.param("session_id", sessionId.orElseThrow())
				.query((rows, rowNumber) -> refreshCredential(rows))
				.optional();
	}

	@Override
	public boolean rotateSessionCsrfBinding(UUID sessionId, UUID refreshCredentialId,
			KeyedDigest replacement, Instant databaseNow) {
		if (sessionId == null || refreshCredentialId == null || replacement == null
				|| databaseNow == null) {
			throw new IllegalArgumentException("CSRF rebind input is incomplete");
		}
		return this.jdbc.sql("""
				update pinpop.auth_sessions s
				set csrf_key_id = :csrf_key_id, csrf_hmac = :csrf_hmac
				from pinpop.auth_refresh_credentials r, pinpop.auth_users u
				where s.id = :session_id and s.client_kind = 'WEB' and s.status = 'ACTIVE'
				  and s.idle_expires_at > :db_now and s.absolute_expires_at > :db_now
				  and u.id = s.user_id and u.status = 'ACTIVE'
				  and r.id = :refresh_id and r.session_id = s.id
				  and r.status = 'ACTIVE' and r.expires_at > :db_now
				""")
				.param("csrf_key_id", replacement.keyId())
				.param("csrf_hmac", replacement.digest())
				.param("session_id", sessionId)
				.param("refresh_id", refreshCredentialId)
				.param("db_now", timestamp(databaseNow))
				.update() == 1;
	}

	@Override
	public boolean consumeRefreshCredential(RefreshRotation rotation) {
		int consumed = this.jdbc.sql("""
				update pinpop.auth_refresh_credentials r
				set status = 'CONSUMED', consumed_at = :db_now,
				    idempotency_hmac = :idempotency_hmac,
				    idempotency_key_id = :idempotency_key_id,
				    sealed_response = :response_ciphertext,
				    sealed_response_key_id = :response_key_id,
				    sealed_response_nonce = :response_nonce,
				    sealed_response_until = :db_now + interval '30 seconds'
				from pinpop.auth_sessions s
				where r.id = :id and r.session_id = :session_id and r.status = 'ACTIVE'
				  and r.expires_at > :db_now and s.id = r.session_id
				  and (s.status = 'ACTIVE' or (
				    s.status = 'PENDING_CONFIRMATION'
				    and s.created_at + interval '10 minutes' > :db_now
				  ))
				  and s.idle_expires_at > :db_now and s.absolute_expires_at > :db_now
				""")
				.param("db_now", timestamp(rotation.databaseNow()))
				.param("idempotency_hmac", rotation.idempotencyDigest().digest())
				.param("idempotency_key_id", rotation.idempotencyDigest().keyId())
				.param("response_ciphertext", rotation.sealedResponse().ciphertext())
				.param("response_key_id", rotation.sealedResponse().keyId())
				.param("response_nonce", rotation.sealedResponse().nonce())
				.param("id", rotation.consumedCredentialId())
				.param("session_id", rotation.sessionId())
				.update();
		if (consumed == 0) {
			return false;
		}
		this.jdbc.sql("""
				update pinpop.auth_access_credentials
				set status = 'REVOKED', revoked_at = :db_now
				where session_id = :session_id and status = 'ACTIVE'
				""")
				.param("db_now", timestamp(rotation.databaseNow()))
				.param("session_id", rotation.sessionId())
				.update();
		insertAccessCredential(rotation.accessCredential());
		insertRefreshCredential(rotation.refreshCredential());
		int linked = this.jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set successor_id = :successor_id
				where id = :id and session_id = :session_id
				  and status = 'CONSUMED' and successor_id is null
				""")
				.param("successor_id", rotation.refreshCredential().id())
				.param("id", rotation.consumedCredentialId())
				.param("session_id", rotation.sessionId())
				.update();
		if (linked != 1) {
			throw new IllegalStateException("refresh rotation lost its successor invariant");
		}
		int sessionUpdated = this.jdbc.sql("""
				update pinpop.auth_sessions
				set last_refreshed_at = :db_now, idle_expires_at = :idle_expires_at,
				    status = case when status = 'PENDING_CONFIRMATION' then 'ACTIVE' else status end,
				    confirmed_at = case when status = 'PENDING_CONFIRMATION'
				      then :db_now else confirmed_at end
				where id = :session_id and (
				    status = 'ACTIVE' or (
				      status = 'PENDING_CONFIRMATION'
				      and created_at + interval '10 minutes' > :db_now
				    )
				  )
				  and absolute_expires_at > :db_now and :idle_expires_at <= absolute_expires_at
				""")
				.param("db_now", timestamp(rotation.databaseNow()))
				.param("idle_expires_at", timestamp(rotation.idleExpiresAt()))
				.param("session_id", rotation.sessionId())
				.update();
		if (sessionUpdated != 1) {
			throw new IllegalStateException("refresh rotation lost its session invariant");
		}
		return true;
	}

	@Override
	public boolean cleanConsumedRefreshCredential(UUID credentialId, Instant databaseNow) {
		return this.jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set sealed_response = null, sealed_response_key_id = null,
				    sealed_response_nonce = null, sealed_response_until = null
				where id = :id and status = 'CONSUMED'
				  and sealed_response_until <= :db_now
				""")
				.param("id", credentialId)
				.param("db_now", timestamp(databaseNow))
				.update() == 1;
	}

	@Override
	public boolean confirmNativeSession(UUID sessionId, Instant databaseNow) {
		return this.jdbc.sql("""
				update pinpop.auth_sessions
				set status = 'ACTIVE', confirmed_at = :db_now
				where id = :id and client_kind = 'NATIVE'
				  and status = 'PENDING_CONFIRMATION'
				  and created_at + interval '10 minutes' > :db_now
				""")
				.param("id", sessionId)
				.param("db_now", timestamp(databaseNow))
				.update() == 1;
	}

	@Override
	public boolean isNativeSessionActive(UUID sessionId) {
		return this.jdbc.sql("""
				select exists (
				  select 1 from pinpop.auth_sessions
				  where id = :id and client_kind = 'NATIVE' and status = 'ACTIVE'
				)
				""")
				.param("id", sessionId)
				.query(Boolean.class)
				.single();
	}

	@Override
	public CheckNativeDeliverySessionUseCase.Disposition nativeDeliverySessionDisposition(
			UUID ownerId, UUID sessionId, String termsVersion, String privacyVersion) {
		String disposition = this.jdbc.sql("""
				select case
				  when s.id is null then 'PERMANENTLY_INACTIVE'
				  when s.user_id <> :owner_id then 'PERMANENTLY_INACTIVE'
				  when s.client_kind <> 'NATIVE' then 'PERMANENTLY_INACTIVE'
				  when s.status not in ('ACTIVE', 'PENDING_CONFIRMATION')
				    or s.idle_expires_at <= statement_timestamp()
				    or s.absolute_expires_at <= statement_timestamp()
				    then 'PERMANENTLY_INACTIVE'
				  when s.status = 'PENDING_CONFIRMATION' then 'TEMPORARILY_UNAVAILABLE'
				  when u.status = 'ACTIVE' and exists (
				    select 1 from pinpop.auth_policy_acceptances accepted
				    where accepted.user_id = s.user_id
				      and accepted.terms_version = :terms_version
				      and accepted.privacy_version = :privacy_version
				  ) then 'ELIGIBLE'
				  else 'TEMPORARILY_UNAVAILABLE'
				end
				from (select :id::uuid as requested_id) requested
				left join pinpop.auth_sessions s on s.id = requested.requested_id
				left join pinpop.auth_users u on u.id = s.user_id
				""")
				.param("owner_id", ownerId)
				.param("terms_version", termsVersion)
				.param("privacy_version", privacyVersion)
				.param("id", sessionId)
				.query(String.class)
				.single();
		return CheckNativeDeliverySessionUseCase.Disposition.valueOf(disposition);
	}

	@Override
	public boolean revokeExpiredPendingNativeSession(UUID sessionId, Instant databaseNow) {
		return revokeSessions("""
				s.id = :selector and s.client_kind = 'NATIVE'
				and s.status = 'PENDING_CONFIRMATION'
				and s.created_at + interval '10 minutes' <= :db_now
				""", Map.of("selector", sessionId),
				AuthSessionClosedReason.NATIVE_CONFIRMATION_TIMEOUT, databaseNow) == 1;
	}

	@Override
	public boolean revokeSession(UUID sessionId, AuthSessionClosedReason reason,
			Instant databaseNow) {
		return revokeSessions("s.id = :selector", Map.of("selector", sessionId), reason,
				databaseNow) == 1;
	}

	@Override
	public int revokeUserSessions(UUID userId, AuthSessionClosedReason reason,
			Instant databaseNow) {
		return revokeSessions("s.user_id = :selector", Map.of("selector", userId), reason,
				databaseNow);
	}

	@Override
	public int terminalizeTemporaryState(SubjectLookup lookup, long fenceOrder,
			Instant databaseNow) {
		if (lookup == null || fenceOrder <= 0 || databaseNow == null) {
			throw new IllegalArgumentException("temporary-state fence is incomplete");
		}
		int attempts = this.jdbc.sql("""
				with linked as (
				  select t.attempt_id
				  from pinpop.auth_native_tickets t
				  join pinpop.auth_login_attempts a on a.id = t.attempt_id
				  where t.status = 'PENDING' and t.subject_lookup_key_id = :key_id
				    and t.subject_lookup_hmac = :hmac and a.security_order <= :fence_order
				  union
				  select c.attempt_id
				  from pinpop.auth_signup_continuations c
				  where c.status = 'PENDING' and c.subject_lookup_key_id = :key_id
				    and c.subject_lookup_hmac = :hmac and c.security_order <= :fence_order
				)
				update pinpop.auth_login_attempts a
				set status = 'TERMINAL', pkce_ciphertext = null, pkce_key_id = null,
				    pkce_nonce = null, apple_nonce_digest = null, browser_binding_hmac = null,
				    browser_binding_key_id = null, native_ticket_challenge = null,
				    resolved_at = coalesce(resolved_at, :db_now)
				from linked where a.id = linked.attempt_id and a.status <> 'TERMINAL'
				""")
				.param("key_id", lookup.keyId())
				.param("hmac", lookup.hmac())
				.param("fence_order", fenceOrder)
				.param("db_now", timestamp(databaseNow))
				.update();
		int tickets = this.jdbc.sql("""
				update pinpop.auth_native_tickets t
				set status = 'EXPIRED', credential_hmac = null, credential_key_id = null,
				    verifier_challenge = null, subject_lookup_hmac = null,
				    subject_lookup_key_id = null, subject_ciphertext = null,
				    subject_key_id = null, subject_nonce = null,
				    email_ciphertext = null, email_key_id = null, email_nonce = null,
				    name_ciphertext = null, name_key_id = null, name_nonce = null,
				    sealed_response = null, sealed_response_key_id = null,
				    sealed_response_nonce = null, sealed_response_until = null
				from pinpop.auth_login_attempts a
				where t.attempt_id = a.id and t.status = 'PENDING'
				  and t.subject_lookup_key_id = :key_id and t.subject_lookup_hmac = :hmac
				  and a.security_order <= :fence_order
				""")
				.param("key_id", lookup.keyId())
				.param("hmac", lookup.hmac())
				.param("fence_order", fenceOrder)
				.update();
		int continuations = this.jdbc.sql("""
				update pinpop.auth_signup_continuations
				set apple_refresh_ciphertext = null, apple_refresh_key_id = null, apple_refresh_nonce = null,
                    status = 'TERMINAL', credential_hmac = null, credential_key_id = null,
				    verifier_challenge = null, subject_lookup_hmac = null,
				    subject_lookup_key_id = null, subject_ciphertext = null,
				    subject_key_id = null, subject_nonce = null,
				    email_ciphertext = null, email_key_id = null, email_nonce = null,
				    name_ciphertext = null, name_key_id = null, name_nonce = null,
				    sealed_response = null, sealed_response_key_id = null,
				    sealed_response_nonce = null, sealed_response_until = null,
				    resolved_at = :db_now
				where status = 'PENDING' and subject_lookup_key_id = :key_id
				  and subject_lookup_hmac = :hmac and security_order <= :fence_order
				""")
				.param("key_id", lookup.keyId())
				.param("hmac", lookup.hmac())
				.param("fence_order", fenceOrder)
				.param("db_now", timestamp(databaseNow))
				.update();
		return attempts + tickets + continuations;
	}

	@Override
	public Optional<PiiIdentityHolder> lockNextIdentityForRekey(String activePiiKeyId) {
		return this.jdbc.sql("""
				select id, provider, subject_key_id, subject_nonce, subject_ciphertext
				from pinpop.auth_oauth_identities
				where subject_key_id <> :active_key_id
				order by id for update skip locked limit 1
				""")
				.param("active_key_id", activePiiKeyId)
				.query((rows, rowNumber) -> new PiiIdentityHolder(
						rows.getObject("id", UUID.class), encrypted(rows, "subject"), OAuthProvider.fromWire(rows.getString("provider"))))
				.optional();
	}

	@Override
	public Optional<PiiProfileHolder> lockNextProfileForRekey(String activePiiKeyId) {
		return this.jdbc.sql("""
				select id, lower(source) as provider, email_key_id, email_nonce, email_ciphertext,
				       name_key_id, name_nonce, name_ciphertext, updated_at
				from pinpop.auth_user_profiles
				where email_key_id <> :active_key_id or name_key_id <> :active_key_id
				order by id for update skip locked limit 1
				""")
				.param("active_key_id", activePiiKeyId)
				.query((rows, rowNumber) -> new PiiProfileHolder(
						rows.getObject("id", UUID.class),
						new EncryptedProfile(nullableEncrypted(rows, "email"), nullableEncrypted(rows, "name"),
                        OAuthProvider.fromWire(rows.getString("provider"))),
						instant(rows, "updated_at")))
				.optional();
	}

	@Override
	public boolean replaceIdentityCiphertext(PiiIdentityHolder expected, EncryptedValue replacement) {
		return replaceIdentity(expected.id(), expected.subject(), replacement);
	}

	@Override
	public boolean replaceProfileCiphertext(PiiProfileHolder expected,
			EncryptedProfile replacement) {
		return replaceProfileRow(expected.id(), expected.profile(), expected.businessUpdatedAt(),
				replacement, expected.businessUpdatedAt());
	}

    @Override
    public Optional<AppleTokenHolder> lockNextAppleTokenForRekey(String activeKeyId) {
        for (String table : List.of("auth_oauth_identities", "auth_signup_continuations", "auth_withdrawal_tombstones")) {
            var holder = this.jdbc.sql("select id, apple_refresh_key_id, apple_refresh_nonce, apple_refresh_ciphertext from pinpop."
                    + table + " where apple_refresh_key_id <> :kid order by id for update skip locked limit 1")
                    .param("kid", activeKeyId).query((rows, n) -> new AppleTokenHolder(table, rows.getObject("id", UUID.class), encrypted(rows, "apple_refresh"))).optional();
            if (holder.isPresent()) return holder;
        }
        return Optional.empty();
    }

    @Override
    public boolean replaceAppleToken(AppleTokenHolder expected, EncryptedValue replacement) {
        return this.jdbc.sql("update pinpop." + expected.table()
                + " set apple_refresh_key_id = :kid, apple_refresh_nonce = :nonce, apple_refresh_ciphertext = :ciphertext"
                + " where id = :id and provider = 'apple' and apple_refresh_key_id = :old_kid"
                + " and apple_refresh_nonce = :old_nonce and apple_refresh_ciphertext = :old_ciphertext")
                .param("id", expected.id()).param("kid", replacement.keyId()).param("nonce", replacement.nonce())
                .param("ciphertext", replacement.ciphertext()).param("old_kid", expected.token().keyId())
                .param("old_nonce", expected.token().nonce()).param("old_ciphertext", expected.token().ciphertext()).update() == 1;
    }

    @Override
    public long appleTokenKeyReferenceCount(String keyId) {
        return this.jdbc.sql("""
                select (select count(*) from pinpop.auth_oauth_identities where apple_refresh_key_id = :kid)
                    + (select count(*) from pinpop.auth_signup_continuations where apple_refresh_key_id = :kid)
                    + (select count(*) from pinpop.auth_withdrawal_tombstones where apple_refresh_key_id = :kid)
                """).param("kid", keyId).query(Long.class).single();
    }

	@Override
	public KeyReferenceCounts keyReferenceCounts(String credentialKeyId, String bindingKeyId,
			String loginAttemptKeyId, String piiKeyId, String retryKeyId) {
		return this.jdbc.sql("""
				select
				  (select count(*) from pinpop.auth_access_credentials where credential_key_id = :credential)
				  + (select count(*) from pinpop.auth_refresh_credentials where credential_key_id = :credential)
				  + (select count(*) from pinpop.auth_native_tickets where credential_key_id = :credential)
				  + (select count(*) from pinpop.auth_signup_continuations where credential_key_id = :credential)
				    as credential_count,
				  (select count(*) from pinpop.auth_login_attempts
				     where browser_binding_key_id = :binding or csrf_rate_key_id = :binding)
				  + (select count(*) from pinpop.auth_sessions where csrf_key_id = :binding)
				  + (select count(*) from pinpop.auth_refresh_credentials where idempotency_key_id = :binding)
				    as binding_count,
				  (select count(*) from pinpop.auth_login_attempts where pkce_key_id = :login_attempt)
				    as login_attempt_count,
				  (select count(*) from pinpop.auth_oauth_identities where subject_key_id = :pii)
				  + (select count(*) from pinpop.auth_user_profiles
				     where email_key_id = :pii or name_key_id = :pii)
				  + (select count(*) from pinpop.auth_native_tickets
				     where subject_key_id = :pii or email_key_id = :pii or name_key_id = :pii)
				  + (select count(*) from pinpop.auth_signup_continuations
				     where subject_key_id = :pii or email_key_id = :pii or name_key_id = :pii)
				  + (select count(*) from pinpop.auth_withdrawal_tombstones where subject_key_id = :pii)
				    as pii_count,
				  (select count(*) from pinpop.auth_refresh_credentials where sealed_response_key_id = :retry)
				  + (select count(*) from pinpop.auth_native_tickets where sealed_response_key_id = :retry)
				  + (select count(*) from pinpop.auth_signup_continuations where sealed_response_key_id = :retry)
				    as retry_count
				""")
				.param("credential", credentialKeyId)
				.param("binding", bindingKeyId)
				.param("login_attempt", loginAttemptKeyId)
				.param("pii", piiKeyId)
				.param("retry", retryKeyId)
				.query((rows, rowNumber) -> new KeyReferenceCounts(
						rows.getLong("credential_count"), rows.getLong("binding_count"),
						rows.getLong("login_attempt_count"), rows.getLong("pii_count"),
						rows.getLong("retry_count")))
				.single();
	}

	@Override
	public Optional<ExpiredSession> lockNextExpiredActiveSession() {
		return this.jdbc.sql("""
				with clock as (select statement_timestamp() as db_now)
				select s.id,
				  case when s.absolute_expires_at <= clock.db_now then 'ABSOLUTE_EXPIRED'
				       else 'IDLE_EXPIRED' end as reason,
				  clock.db_now
				from pinpop.auth_sessions s cross join clock
				where s.status = 'ACTIVE'
				  and (s.idle_expires_at <= clock.db_now or s.absolute_expires_at <= clock.db_now)
				order by least(s.idle_expires_at, s.absolute_expires_at), s.id
				for update of s skip locked limit 1
				""")
				.query((rows, rowNumber) -> new ExpiredSession(
						rows.getObject("id", UUID.class),
						AuthSessionClosedReason.valueOf(rows.getString("reason")),
						instant(rows, "db_now")))
				.optional();
	}

	@Override
	public Optional<ExpiredSession> lockNextUnconfirmedNativeSession() {
		return this.jdbc.sql("""
				with clock as (select statement_timestamp() as db_now)
				select s.id, 'NATIVE_CONFIRMATION_TIMEOUT' as reason, clock.db_now
				from pinpop.auth_sessions s cross join clock
				where s.client_kind = 'NATIVE' and s.status = 'PENDING_CONFIRMATION'
				  and s.created_at + interval '10 minutes' <= clock.db_now
				order by s.created_at, s.id
				for update of s skip locked limit 1
				""")
				.query((rows, rowNumber) -> new ExpiredSession(
						rows.getObject("id", UUID.class),
						AuthSessionClosedReason.NATIVE_CONFIRMATION_TIMEOUT,
						instant(rows, "db_now")))
				.optional();
	}

	@Override
	public boolean revokeExpiredSession(ExpiredSession session) {
		if (session == null || session.id() == null || session.reason() == null
				|| session.databaseNow() == null) {
			throw new IllegalArgumentException("expired session projection is incomplete");
		}
		int updated = this.jdbc.sql("""
				update pinpop.auth_sessions
				set status = 'REVOKED', revoked_at = :db_now, closed_reason = :reason
				where id = :id and (
				  (status = 'ACTIVE' and (
				    (:reason = 'ABSOLUTE_EXPIRED' and absolute_expires_at <= :db_now)
				    or (:reason = 'IDLE_EXPIRED' and idle_expires_at <= :db_now
				      and absolute_expires_at > :db_now)
				  ))
				  or (client_kind = 'NATIVE' and status = 'PENDING_CONFIRMATION'
				    and :reason = 'NATIVE_CONFIRMATION_TIMEOUT'
				    and created_at + interval '10 minutes' <= :db_now)
				)
				""")
				.param("db_now", timestamp(session.databaseNow()))
				.param("reason", session.reason().name())
				.param("id", session.id())
				.update();
		if (updated == 0) {
			return false;
		}
		this.jdbc.sql("""
				update pinpop.auth_access_credentials
				set status = 'REVOKED', revoked_at = :db_now
				where session_id = :id and status = 'ACTIVE'
				""")
				.param("db_now", timestamp(session.databaseNow()))
				.param("id", session.id())
				.update();
		this.jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set status = 'REVOKED', revoked_at = :db_now
				where session_id = :id and status = 'ACTIVE'
				""")
				.param("db_now", timestamp(session.databaseNow()))
				.param("id", session.id())
				.update();
		return true;
	}

	@Override
	public int eraseExpiredReversibleMaterial(Instant databaseNow, int limit) {
		if (limit < 1) {
			throw new IllegalArgumentException("cleanup limit must be positive");
		}
		int attempts = this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_login_attempts
				  where status in ('PENDING', 'PROCESSING') and expires_at <= :db_now
				  order by expires_at, id for update skip locked limit :limit
				)
				update pinpop.auth_login_attempts a
				set status = 'TERMINAL', pkce_ciphertext = null, pkce_key_id = null,
				    pkce_nonce = null, apple_nonce_digest = null, browser_binding_hmac = null,
				    browser_binding_key_id = null, native_ticket_challenge = null,
				    resolved_at = :db_now
				from due where a.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		int continuations = this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_signup_continuations
				  where (status = 'PENDING' and expires_at <= :db_now)
				     or (status = 'CONSUMED' and sealed_response_until <= :db_now)
				  order by expires_at, id for update skip locked limit :limit
				)
				update pinpop.auth_signup_continuations c
				set apple_refresh_ciphertext = null, apple_refresh_key_id = null, apple_refresh_nonce = null,
                    status = case when c.status = 'PENDING' then 'EXPIRED' else c.status end,
				    credential_hmac = null, credential_key_id = null, verifier_challenge = null,
				    subject_lookup_hmac = null, subject_lookup_key_id = null,
				    subject_ciphertext = null, subject_key_id = null, subject_nonce = null,
				    email_ciphertext = null, email_key_id = null, email_nonce = null,
				    name_ciphertext = null, name_key_id = null, name_nonce = null,
				    sealed_response = null, sealed_response_key_id = null,
				    sealed_response_nonce = null, sealed_response_until = null,
				    resolved_at = coalesce(resolved_at, :db_now)
				from due where c.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		int tickets = this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_native_tickets
				  where (status = 'PENDING' and expires_at <= :db_now)
				     or (status = 'CONSUMED' and sealed_response_until <= :db_now)
				  order by expires_at, id for update skip locked limit :limit
				)
				update pinpop.auth_native_tickets t
				set status = case when t.status = 'PENDING' then 'EXPIRED' else t.status end,
				    credential_hmac = null, credential_key_id = null, verifier_challenge = null,
				    subject_lookup_hmac = null, subject_lookup_key_id = null,
				    subject_ciphertext = null, subject_key_id = null, subject_nonce = null,
				    email_ciphertext = null, email_key_id = null, email_nonce = null,
				    name_ciphertext = null, name_key_id = null, name_nonce = null,
				    sealed_response = null, sealed_response_key_id = null,
				    sealed_response_nonce = null, sealed_response_until = null
				from due where t.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		int refreshCredentials = this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_refresh_credentials
				  where status = 'CONSUMED' and sealed_response_until <= :db_now
				  order by sealed_response_until, id
				  for update skip locked limit :limit
				)
				update pinpop.auth_refresh_credentials r
				set sealed_response = null, sealed_response_key_id = null,
				    sealed_response_nonce = null, sealed_response_until = null
				from due where r.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		int appleTombstones = this.jdbc.sql("""
                with due as (
                  select id from pinpop.auth_withdrawal_tombstones
                  where provider='apple' and status in ('PENDING', 'PROCESSING')
                    and withdrawal_started_at + interval '30 days' <= :db_now
                  order by withdrawal_started_at, id for update skip locked limit :limit
                )
                update pinpop.auth_withdrawal_tombstones t
                set status='TERMINAL', terminal_at=:db_now, last_failure_reason='PROVIDER_UNEXPECTED',
                    provider=null, subject_lookup_hmac=null, subject_lookup_key_id=null,
                    subject_ciphertext=null, subject_key_id=null, subject_nonce=null,
                    apple_refresh_ciphertext=null, apple_refresh_key_id=null, apple_refresh_nonce=null,
                    next_attempt_at=null, claim_token=null, claim_started_at=null, claim_lease_expires_at=null
                from due where t.id=due.id
                """).param("db_now", timestamp(databaseNow)).param("limit", limit).update();
        return attempts + continuations + tickets + refreshCredentials + appleTombstones;
	}

	@Override
	public int cleanExpiredUnlinkFences(Instant databaseNow, int limit) {
		if (limit < 1) {
			throw new IllegalArgumentException("cleanup limit must be positive");
		}
		return this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_unlink_events
				  where status = 'PROCESSED' and fence_expires_at <= :db_now
				  order by fence_expires_at, id for update skip locked limit :limit
				)
				update pinpop.auth_unlink_events e
				set subject_lookup_hmac = null, subject_lookup_key_id = null,
				    fence_order = null, fence_expires_at = null
				from due where e.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
	}

	@Override
	public int deleteReceiptMetadataDueBy(Instant deadline, int limit) {
		if (deadline == null || limit < 1) {
			throw new IllegalArgumentException("receipt cleanup deadline and limit are required");
		}
		return this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_unlink_events
				  where status = 'PROCESSED' and subject_lookup_hmac is null
				    and greatest(processed_at, received_at) + interval '30 days' <= :deadline
				  order by greatest(processed_at, received_at), id
				  for update skip locked limit :limit
				)
				delete from pinpop.auth_unlink_events e using due where e.id = due.id
				""")
				.param("deadline", timestamp(deadline))
				.param("limit", limit)
				.update();
	}

	@Override
	public int deleteTemporaryMetadata(Instant databaseNow, int limit) {
		if (databaseNow == null || limit < 1) {
			throw new IllegalArgumentException("metadata cleanup clock and limit are required");
		}
		int continuations = this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_signup_continuations
				  where status <> 'PENDING' and credential_hmac is null
				    and coalesce(resolved_at, expires_at) + interval '24 hours' <= :db_now
				  order by coalesce(resolved_at, expires_at), id
				  for update skip locked limit :limit
				)
				delete from pinpop.auth_signup_continuations c using due where c.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		int tickets = this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_native_tickets
				  where status in ('CONSUMED', 'EXPIRED') and credential_hmac is null
				    and expires_at + interval '24 hours' <= :db_now
				  order by expires_at, id for update skip locked limit :limit
				)
				delete from pinpop.auth_native_tickets t using due where t.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		int attempts = this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_login_attempts
				  where status in ('CONSUMED', 'TERMINAL')
				    and expires_at + interval '24 hours' <= :db_now
				  order by expires_at, id for update skip locked limit :limit
				)
				delete from pinpop.auth_login_attempts a using due where a.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		int tombstones = this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_withdrawal_tombstones
				  where (status = 'PROCESSED'
				      and processed_at + interval '24 hours' <= :db_now)
				     or (status = 'TERMINAL'
				      and terminal_at + interval '24 hours' <= :db_now)
				  order by coalesce(processed_at, terminal_at), id
				  for update skip locked limit :limit
				)
				delete from pinpop.auth_withdrawal_tombstones t using due where t.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		int accessCredentials = this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_access_credentials
				  where status = 'REVOKED' and revoked_at + interval '30 days' <= :db_now
				  order by revoked_at, id for update skip locked limit :limit
				)
				delete from pinpop.auth_access_credentials a using due where a.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		int refreshCredentials = this.jdbc.sql("""
				with due as (
				  select candidate.id from pinpop.auth_refresh_credentials candidate
				  where candidate.status = 'CONSUMED'
				    and candidate.consumed_at + interval '30 days' <= :db_now
				    and not exists (
				      select 1 from pinpop.auth_refresh_credentials predecessor
				      where predecessor.successor_id = candidate.id
				    )
				  order by candidate.consumed_at, candidate.id
				  for update skip locked limit :limit
				)
				delete from pinpop.auth_refresh_credentials r using due where r.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
		return attempts + tickets + continuations + tombstones
				+ accessCredentials + refreshCredentials;
	}

	@Override
	public int deleteTerminalSessions(Instant databaseNow, int limit) {
		if (databaseNow == null || limit < 1) {
			throw new IllegalArgumentException("session cleanup clock and limit are required");
		}
		return this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_sessions
				  where status = 'REVOKED'
				    and revoked_at + interval '30 days' <= :db_now
				  order by revoked_at, id for update skip locked limit :limit
				)
				delete from pinpop.auth_sessions s using due where s.id = due.id
				""")
				.param("db_now", timestamp(databaseNow))
				.param("limit", limit)
				.update();
	}

	@Override
	public Optional<WithdrawalIdentity> findWithdrawalIdentity(UUID userId) {
		return selectWithdrawalIdentity(userId, false);
	}

	@Override
	public Optional<WithdrawalIdentity> findWithdrawalIdentityForUpdate(UUID userId) {
		return selectWithdrawalIdentity(userId, true);
	}

	private Optional<WithdrawalIdentity> selectWithdrawalIdentity(
			UUID userId, boolean forUpdate) {
		if (userId == null) {
			throw new IllegalArgumentException("withdrawal user id is required");
		}
		String lock = forUpdate ? " for update of i, u" : "";
		return this.jdbc.sql("""
				select i.user_id, i.provider, u.status as account_status,
				       i.subject_lookup_key_id, i.subject_lookup_hmac,
				       i.subject_key_id, i.subject_nonce,
				       i.subject_ciphertext, i.apple_refresh_key_id, i.apple_refresh_nonce, i.apple_refresh_ciphertext
				from pinpop.auth_oauth_identities i
				join pinpop.auth_users u on u.id = i.user_id
				where i.user_id = :user_id
				""" + lock)
				.param("user_id", userId)
				.query((rows, rowNumber) -> new WithdrawalIdentity(
						rows.getObject("user_id", UUID.class),
						AuthAccountStatus.valueOf(rows.getString("account_status")),
						nullableLookup(rows), nullableEncrypted(rows, "subject"), nullableEncrypted(rows, "apple_refresh")))
				.optional();
	}

	@Override
	public long nextSecurityOrder() {
		return this.jdbc.sql("select nextval('pinpop.auth_security_order_seq')")
				.query(Long.class)
				.single();
	}

	@Override
	public boolean insertUnlinkFence(NewUnlinkFence fence) {
		Map<String, Object> values = new HashMap<>();
		values.put("id", fence.eventId());
		values.put("source", fence.source().databaseValue());
		values.put("status", fence.processed() ? "PROCESSED" : "PENDING");
		values.put("referrer", fence.processed() || fence.referrer() == null
				? null : fence.referrer().name());
		values.put("lookup_hmac", fence.subjectLookup().hmac());
		values.put("lookup_key_id", fence.subjectLookup().keyId());
		values.put("fence_order", fence.fenceOrder());
		values.put("received_at", timestamp(fence.receivedAt()));
		values.put("db_now", timestamp(fence.databaseNow()));
		return this.jdbc.sql("""
				insert into pinpop.auth_unlink_events (
				  id, source, status, referrer, subject_lookup_hmac, subject_lookup_key_id,
				  fence_order, fence_expires_at, received_at, created_at, processed_at
				) values (
				  :id, :source, :status, :referrer, :lookup_hmac, :lookup_key_id,
				  :fence_order, :db_now + interval '15 minutes', :received_at, :db_now,
				  case when :status = 'PROCESSED' then :db_now else null end
				)
				on conflict (id) do nothing
				""")
				.params(values)
				.update() == 1;
	}

	@Override
	public Optional<UnlinkReceipt> findReceiptForUpdate(UUID eventId) {
		return this.jdbc.sql("""
				select id, source, status, received_at, processed_at,
				       subject_lookup_key_id, subject_lookup_hmac,
				       fence_order, fence_expires_at
				from pinpop.auth_unlink_events where id = :id
				for update
				""")
				.param("id", eventId)
				.query((rows, rowNumber) -> unlinkReceipt(rows))
				.optional();
	}

	@Override
	public boolean markReceiptProcessing(UUID eventId) {
		return this.jdbc.sql("""
				update pinpop.auth_unlink_events
				set status = 'PROCESSING'
				where id = :id and source = 'webhook' and status = 'PENDING'
				""")
				.param("id", eventId)
				.update() == 1;
	}

	@Override
	public boolean completeReceipt(UUID eventId, Instant databaseNow) {
		return this.jdbc.sql("""
				update pinpop.auth_unlink_events
				set status = 'PROCESSED', referrer = null, processed_at = :db_now
				where id = :id and source = 'webhook' and status = 'PROCESSING'
				""")
				.param("db_now", timestamp(databaseNow))
				.param("id", eventId)
				.update() == 1;
	}

	@Override
	public boolean hasRetainedReceiptInvariant() {
		return this.jdbc.sql("""
				select exists (
				  select 1 from pinpop.auth_unlink_events
				  where source = 'webhook' and (
				    status in ('PENDING', 'PROCESSING')
				    or (status = 'PROCESSED' and (
				      processed_at is null or referrer is not null
				      or num_nonnulls(subject_lookup_hmac, subject_lookup_key_id,
				          fence_order, fence_expires_at) not in (0, 4)
				    ))
				  )
				)
				""")
				.query(Boolean.class)
				.single();
	}

	@Override
	public ReceiptTimeClass classifyReceiptTime(Instant receivedAt) {
		String classification = this.jdbc.sql("""
				select case
				  when :received_at > statement_timestamp() then 'FUTURE_RETRY'
				  when statement_timestamp() >= :received_at + interval '30 days' - interval '30 seconds'
				    then 'STALE'
				  else 'LIVE'
				end
				""")
				.param("received_at", timestamp(receivedAt))
				.query(String.class)
				.single();
		return ReceiptTimeClass.valueOf(classification);
	}

	@Override
	public Optional<WithdrawalCandidate> findDueWithdrawalCandidate() {
		return this.jdbc.sql("""
				select id, provider, subject_lookup_key_id, subject_lookup_hmac
				from pinpop.auth_withdrawal_tombstones
				where (status = 'PENDING' and next_attempt_at <= statement_timestamp())
				   or (status = 'PROCESSING' and claim_lease_expires_at <= statement_timestamp())
				order by coalesce(next_attempt_at, claim_lease_expires_at), id
				limit 1
				""")
				.query((rows, rowNumber) -> new WithdrawalCandidate(
						rows.getObject("id", UUID.class),
                        nullableLookup(rows)))
				.optional();
	}

	@Override
	public Optional<WithdrawalClaim> claimWithdrawal(WithdrawalCandidate candidate,
			UUID claimToken) {
		Instant now = databaseNow();
		return this.jdbc.sql("""
				with due as (
				  select id from pinpop.auth_withdrawal_tombstones
				  where id = :id and provider = :provider
				    and subject_lookup_key_id = :lookup_key_id
				    and subject_lookup_hmac = :lookup_hmac
				    and ((status = 'PENDING' and next_attempt_at <= :db_now)
				      or (status = 'PROCESSING' and claim_lease_expires_at <= :db_now))
				  for update skip locked
				)
				update pinpop.auth_withdrawal_tombstones t
				set status = 'PROCESSING', claim_token = :claim_token,
				    claim_started_at = :db_now,
				    claim_lease_expires_at = :db_now + interval '60 seconds',
				    next_attempt_at = null
				from due where t.id = due.id
				returning t.id, t.provider, t.subject_lookup_key_id, t.subject_lookup_hmac,
				  t.subject_key_id, t.subject_nonce, t.subject_ciphertext,
                    t.apple_refresh_key_id, t.apple_refresh_nonce, t.apple_refresh_ciphertext,
				  t.withdrawal_started_at, t.attempt_count
				""")
				.param("claim_token", claimToken)
				.param("db_now", timestamp(now))
				.param("id", candidate.id())
                .param("provider", candidate.subjectLookup().provider().wireValue())
				.param("lookup_key_id", candidate.subjectLookup().keyId())
				.param("lookup_hmac", candidate.subjectLookup().hmac())
				.query((rows, rowNumber) -> new WithdrawalClaim(
						rows.getObject("id", UUID.class),
                        nullableLookup(rows), nullableEncrypted(rows, "subject"),
						claimToken, instant(rows, "withdrawal_started_at"),
						rows.getInt("attempt_count"), now, nullableEncrypted(rows, "apple_refresh")))
				.optional();
	}

	@Override
	public boolean completeWithdrawal(WithdrawalClaim claim, WithdrawalOutcome outcome,
			FailureReason failureReason, Instant databaseNow) {
		if (claim == null || outcome == null
				|| databaseNow == null
				|| (outcome == WithdrawalOutcome.PROCESSED) != (failureReason == null)) {
			throw new IllegalArgumentException(
					"only non-completion outcomes require a closed failure reason");
		}
		Map<String, Object> values = new HashMap<>();
		values.put("id", claim.id());
		values.put("claim_token", claim.claimToken());
		values.put("db_now", timestamp(databaseNow));
		values.put("failure_reason", failureReason == null ? null : failureReason.name());
		values.put("outcome", outcome.name());
		return this.jdbc.sql("""
				update pinpop.auth_withdrawal_tombstones
				set status = case :outcome
				      when 'PROCESSED' then 'PROCESSED'
				      when 'TERMINAL' then 'TERMINAL'
				      else 'PENDING' end,
				    attempt_count = attempt_count + 1,
				    last_failure_reason = case when :outcome = 'PROCESSED'
				      then null else :failure_reason end,
				    next_attempt_at = case when :outcome = 'RETRY' then
				      withdrawal_started_at + case attempt_count + 1
				        when 1 then interval '1 day'
				        when 2 then interval '3 days'
				        when 3 then interval '7 days'
				        when 4 then interval '14 days'
				        else interval '30 days' end
				      else null end,
				    day_7_escalated_at = case
				      when :outcome = 'RETRY'
				        and attempt_count + 1 >= 4
				        and :db_now >= withdrawal_started_at + interval '7 days'
				      then coalesce(day_7_escalated_at, :db_now)
				      else day_7_escalated_at end,
				    processed_at = case when :outcome = 'PROCESSED' then :db_now else null end,
				    terminal_at = case when :outcome = 'TERMINAL' then :db_now else null end,
				    provider = case when :outcome in ('PROCESSED', 'TERMINAL') then null else provider end,
				    subject_lookup_hmac = case when :outcome in ('PROCESSED', 'TERMINAL')
				      then null else subject_lookup_hmac end,
				    subject_lookup_key_id = case when :outcome in ('PROCESSED', 'TERMINAL')
				      then null else subject_lookup_key_id end,
				    subject_ciphertext = case when :outcome in ('PROCESSED', 'TERMINAL')
				      then null else subject_ciphertext end,
				    subject_key_id = case when :outcome in ('PROCESSED', 'TERMINAL')
				      then null else subject_key_id end,
				    subject_nonce = case when :outcome in ('PROCESSED', 'TERMINAL')
				      then null else subject_nonce end,
				    apple_refresh_key_id = case when :outcome in ('PROCESSED', 'TERMINAL') then null else apple_refresh_key_id end,
                    apple_refresh_nonce = case when :outcome in ('PROCESSED', 'TERMINAL') then null else apple_refresh_nonce end,
                    apple_refresh_ciphertext = case when :outcome in ('PROCESSED', 'TERMINAL') then null else apple_refresh_ciphertext end,
                    claim_token = null, claim_started_at = null, claim_lease_expires_at = null
				where id = :id and status = 'PROCESSING' and claim_token = :claim_token
				  and (
				    :outcome = 'PROCESSED'
				    or (:outcome = 'RETRY'
				      and :db_now < withdrawal_started_at + interval '30 days')
				    or (:outcome = 'TERMINAL'
				      and :db_now >= withdrawal_started_at + interval '30 days')
				  )
				""")
				.params(values)
				.update() == 1;
	}

    @Override
    public boolean isTerminalWithdrawal(UUID id) {
        return this.jdbc.sql("""
                select exists(select 1 from pinpop.auth_withdrawal_tombstones where id=:id
                    and status='TERMINAL' and terminal_at is not null
                    and num_nonnulls(provider,subject_lookup_hmac,subject_lookup_key_id,
                        subject_ciphertext,subject_key_id,subject_nonce,apple_refresh_ciphertext,
                        apple_refresh_key_id,apple_refresh_nonce,claim_token,claim_started_at,claim_lease_expires_at)=0)
                """).param("id", id).query(Boolean.class).single();
    }

    @Override
    public void insertWithdrawalTombstone(NewWithdrawalTombstone tombstone) {
        Map<String, Object> values = new HashMap<>();
        values.put("id", tombstone.id());
        values.put("provider", tombstone.terminal() ? null : tombstone.subjectLookup().provider().wireValue());
        values.put("lookup_hmac", tombstone.terminal() ? null : tombstone.subjectLookup().hmac());
        values.put("lookup_key_id", tombstone.terminal() ? null : tombstone.subjectLookup().keyId());
        var subject = tombstone.encryptedSubject(); var token = tombstone.appleToken();
        values.put("ciphertext", subject == null ? null : subject.ciphertext());
        values.put("key_id", subject == null ? null : subject.keyId());
        values.put("nonce", subject == null ? null : subject.nonce());
        values.put("token_ciphertext", token == null ? null : token.ciphertext());
        values.put("token_key_id", token == null ? null : token.keyId());
        values.put("token_nonce", token == null ? null : token.nonce());
        values.put("started_at", timestamp(tombstone.withdrawalStartedAt()));
        values.put("terminal", tombstone.terminal());
        this.jdbc.sql("""
                insert into pinpop.auth_withdrawal_tombstones (
                  id, provider, subject_lookup_hmac, subject_lookup_key_id,
                  subject_ciphertext, subject_key_id, subject_nonce,
                  apple_refresh_ciphertext, apple_refresh_key_id, apple_refresh_nonce,
                  status, last_failure_reason, attempt_count, withdrawal_started_at, next_attempt_at, terminal_at
                ) values (
                  :id, :provider, :lookup_hmac, :lookup_key_id, :ciphertext, :key_id, :nonce,
                  :token_ciphertext, :token_key_id, :token_nonce,
                  case when :terminal then 'TERMINAL' else 'PENDING' end,
                  case when :terminal then 'PROVIDER_UNEXPECTED' else null end, 0, :started_at,
                  case when :terminal then null else :started_at end,
                  case when :terminal then :started_at else null end
                )
                """).params(values).update();
    }

	@Override
	public int hardDeleteAccountForSubject(SubjectLookup lookup) {
		return this.jdbc.sql("""
				delete from pinpop.auth_users u using pinpop.auth_oauth_identities i
				where i.user_id = u.id and i.provider = :provider
				  and i.subject_lookup_key_id = :key_id and i.subject_lookup_hmac = :hmac
				""")
                .param("provider", lookup.provider().wireValue())
				.param("key_id", lookup.keyId())
				.param("hmac", lookup.hmac())
				.update();
	}

	private void insertAttempt(NewLoginAttempt attempt, Instant now) {
		Map<String, Object> values = new HashMap<>();
		values.put("id", attempt.id());
        values.put("provider", attempt.provider().wireValue());
        values.put("apple_nonce_digest", attempt.appleNonceDigest());
        values.put("apple_client_id", attempt.appleClientId());
		values.put("state_digest", attempt.stateDigest());
		values.put("channel", attempt.channel().wireValue());
		values.put("return_target", attempt.returnTarget());
		values.put("pkce_ciphertext", (attempt.pkceVerifier() == null ? null : attempt.pkceVerifier().ciphertext()));
		values.put("pkce_key_id", (attempt.pkceVerifier() == null ? null : attempt.pkceVerifier().keyId()));
		values.put("pkce_nonce", (attempt.pkceVerifier() == null ? null : attempt.pkceVerifier().nonce()));
		values.put("browser_hmac", attempt.browserBinding() == null ? null
				: attempt.browserBinding().digest());
		values.put("browser_key_id", attempt.browserBinding() == null ? null
				: attempt.browserBinding().keyId());
		values.put("rate_hmac", attempt.csrfRateKey() == null ? null
				: attempt.csrfRateKey().digest());
		values.put("rate_key_id", attempt.csrfRateKey() == null ? null
				: attempt.csrfRateKey().keyId());
		values.put("native_challenge", attempt.nativeTicketChallenge());
		values.put("terms_version", attempt.policyDescriptor().termsVersion());
		values.put("privacy_version", attempt.policyDescriptor().privacyVersion());
		values.put("terms_tag", attempt.policyDescriptor().termsTag());
		values.put("privacy_tag", attempt.policyDescriptor().privacyTag());
		values.put("created_at", timestamp(now));
		this.jdbc.sql("""
				insert into pinpop.auth_login_attempts (
				  id, state_digest, channel, return_target, provider, apple_nonce_digest, apple_client_id, status,
				  pkce_ciphertext, pkce_key_id, pkce_nonce,
				  browser_binding_hmac, browser_binding_key_id,
				  csrf_rate_key_hmac, csrf_rate_key_id, native_ticket_challenge,
				  policy_terms_version, policy_privacy_version,
				  kakao_terms_tag, kakao_privacy_tag, created_at, expires_at
				) values (
				  :id, :state_digest, :channel, :return_target, :provider, :apple_nonce_digest, :apple_client_id, 'PENDING',
				  :pkce_ciphertext, :pkce_key_id, :pkce_nonce,
				  :browser_hmac, :browser_key_id, :rate_hmac, :rate_key_id, :native_challenge,
				  :terms_version, :privacy_version, :terms_tag, :privacy_tag,
				  :created_at, :created_at + interval '10 minutes'
				)
				""")
				.params(values)
				.update();
	}

	private static IdentityLookup identity(ResultSet rows) throws SQLException {
		AuthAccountStatus status = AuthAccountStatus.valueOf(rows.getString("status"));
		UUID profileId = rows.getObject("profile_id", UUID.class);
		if (profileId == null) {
			throw new IllegalStateException("persisted auth identity is missing its profile");
		}
		return new IdentityLookup(
				status == AuthAccountStatus.ACTIVE ? AuthIdentityState.ACTIVE
						: AuthIdentityState.SUSPENDED,
				rows.getObject("user_id", UUID.class),
				rows.getObject("identity_id", UUID.class), profileId, status,
				encrypted(rows, "subject"),
				new EncryptedProfile(nullableEncrypted(rows, "email"), nullableEncrypted(rows, "name"), OAuthProvider.fromWire(rows.getString("provider"))),
				instant(rows, "profile_updated_at"));
	}

	private static UnlinkReceipt unlinkReceipt(ResultSet rows) throws SQLException {
		byte[] lookupHmac = rows.getBytes("subject_lookup_hmac");
		SubjectLookup lookup = lookupHmac == null ? null : new SubjectLookup(
				rows.getString("subject_lookup_key_id"), lookupHmac);
		long fence = rows.getLong("fence_order");
		boolean fenceAbsent = rows.wasNull();
		return new UnlinkReceipt(
				rows.getObject("id", UUID.class),
				"withdrawal".equals(rows.getString("source")) ? Source.WITHDRAWAL : Source.WEBHOOK,
				ReceiptStatus.valueOf(rows.getString("status")),
				instant(rows, "received_at"),
				instant(rows, "processed_at"), lookup,
				fenceAbsent ? null : fence,
				instant(rows, "fence_expires_at"));
	}

	private static LoginAttempt attempt(ResultSet rows) throws SQLException {
		String channel = rows.getString("channel");
		return new LoginAttempt(
				rows.getObject("id", UUID.class), rows.getLong("security_order"),
				"web".equals(channel) ? AuthChannel.WEB : AuthChannel.NATIVE,
				rows.getString("return_target"), nullableEncrypted(rows, "pkce"),
				rows.getBytes("native_ticket_challenge"),
				new PolicyDescriptor(
						rows.getString("policy_terms_version"),
						rows.getString("policy_privacy_version"),
						rows.getString("kakao_terms_tag"),
						rows.getString("kakao_privacy_tag")),
				instant(rows, "expires_at"), OAuthProvider.fromWire(rows.getString("provider")),
                rows.getBytes("apple_nonce_digest"), rows.getString("apple_client_id"));
	}

	private static EncryptedValue encrypted(ResultSet rows, String prefix) throws SQLException {
		return new EncryptedValue(rows.getString(prefix + "_key_id"),
				rows.getBytes(prefix + "_nonce"), rows.getBytes(prefix + "_ciphertext"));
	}

	private static EncryptedValue nullableEncrypted(ResultSet rows, String prefix)
			throws SQLException {
		String keyId = rows.getString(prefix + "_key_id");
		if (keyId == null) {
			return null;
		}
		return new EncryptedValue(keyId, rows.getBytes(prefix + "_nonce"),
				rows.getBytes(prefix + "_ciphertext"));
	}

	private static EncryptedProfile nullableProfile(ResultSet rows) throws SQLException {
		EncryptedValue email = nullableEncrypted(rows, "email");
		EncryptedValue name = nullableEncrypted(rows, "name");
        OAuthProvider provider = OAuthProvider.fromWire(rows.getString("provider"));
        if (provider == OAuthProvider.APPLE && "PENDING".equals(rows.getString("status"))) {
            return new EncryptedProfile(email, name, provider);
        }
		if (email == null && name == null) {
			return null;
		}
		if (email == null || name == null) {
			throw new IllegalStateException("partial encrypted profile material is forbidden");
		}
		return new EncryptedProfile(email, name);
	}

	private static SubjectLookup nullableLookup(ResultSet rows) throws SQLException {
		byte[] hmac = rows.getBytes("subject_lookup_hmac");
		return hmac == null ? null
				: new SubjectLookup(rows.getString("subject_lookup_key_id"), hmac, OAuthProvider.fromWire(rows.getString("provider")));
	}

	private static KeyedDigest nullableDigest(ResultSet rows, String prefix) throws SQLException {
		byte[] digest = rows.getBytes(prefix + "_hmac");
		return digest == null ? null
				: new KeyedDigest(rows.getString(prefix + "_key_id"), digest);
	}

	private static Instant instant(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static Instant instant(ResultSet rows, int column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value == null ? null : value.atOffset(ZoneOffset.UTC);
	}

	private static String nativeTicketSelect(String tail) {
		return """
				select t.id, t.attempt_id, t.provider, a.security_order, a.channel as attempt_channel,
				       t.status,
				       t.credential_key_id, t.credential_hmac, t.verifier_challenge,
				       t.subject_lookup_key_id, t.subject_lookup_hmac,
				       t.subject_key_id, t.subject_nonce, t.subject_ciphertext,
				       t.email_key_id, t.email_nonce, t.email_ciphertext,
				       t.name_key_id, t.name_nonce, t.name_ciphertext,
				       t.sealed_response_key_id, t.sealed_response_nonce,
				       t.sealed_response as sealed_response_ciphertext,
				       t.sealed_response_until,
				       t.created_at, t.expires_at
				from pinpop.auth_native_tickets t
				join pinpop.auth_login_attempts a on a.id = t.attempt_id
				%s
				""".formatted(tail);
	}

	private static NativeTicket nativeTicket(ResultSet rows) throws SQLException {
		return new NativeTicket(
				rows.getObject("id", UUID.class), rows.getObject("attempt_id", UUID.class),
				rows.getLong("security_order"),
				"native".equals(rows.getString("attempt_channel"))
						? AuthChannel.NATIVE : AuthChannel.WEB,
				NativeTicketStatus.valueOf(rows.getString("status")),
				nullableDigest(rows, "credential"), rows.getBytes("verifier_challenge"),
				nullableLookup(rows), nullableEncrypted(rows, "subject"), nullableProfile(rows),
				nullableEncrypted(rows, "sealed_response"),
				instant(rows, "sealed_response_until"), instant(rows, "created_at"),
				instant(rows, "expires_at"), OAuthProvider.fromWire(rows.getString("provider")));
	}

	private static String signupContinuationSelect(String tail) {
		return """
				select c.id, c.attempt_id, c.provider, c.security_order, c.channel, c.return_target, c.status,
				       c.credential_key_id, c.credential_hmac, c.verifier_challenge,
				       c.subject_lookup_key_id, c.subject_lookup_hmac,
				       c.subject_key_id, c.subject_nonce, c.subject_ciphertext,
				       c.email_key_id, c.email_nonce, c.email_ciphertext,
				       c.name_key_id, c.name_nonce, c.name_ciphertext,
				       c.sealed_response_key_id, c.sealed_response_nonce,
				       c.sealed_response as sealed_response_ciphertext,
				       c.sealed_response_until,
				       c.created_at, c.expires_at, c.resolved_at
				from pinpop.auth_signup_continuations c
				%s
				""".formatted(tail);
	}

	private static SignupContinuation signupContinuation(ResultSet rows) throws SQLException {
		return new SignupContinuation(
				rows.getObject("id", UUID.class), rows.getObject("attempt_id", UUID.class),
				rows.getLong("security_order"), channel(rows.getString("channel")),
				rows.getString("return_target"),
				SignupContinuationStatus.valueOf(rows.getString("status")),
				nullableDigest(rows, "credential"), rows.getBytes("verifier_challenge"),
				nullableLookup(rows), nullableEncrypted(rows, "subject"), nullableProfile(rows),
				nullableEncrypted(rows, "sealed_response"),
				instant(rows, "sealed_response_until"), instant(rows, "created_at"),
				instant(rows, "expires_at"), instant(rows, "resolved_at"), OAuthProvider.fromWire(rows.getString("provider")));
	}

	private static String refreshCredentialSelect(String tail) {
		return """
				select r.id, r.session_id, r.status as credential_status,
				       r.credential_key_id, r.credential_hmac, r.issued_at, r.expires_at,
				       r.idempotency_key_id, r.idempotency_hmac, r.successor_id,
				       r.sealed_response_key_id, r.sealed_response_nonce,
				       r.sealed_response as sealed_response_ciphertext,
				       r.sealed_response_until,
				       s.user_id, s.client_kind, s.status as session_status,
				       s.created_at + interval '10 minutes' as confirmation_expires_at,
				       s.csrf_key_id, s.csrf_hmac,
				       s.idle_expires_at, s.absolute_expires_at, u.status as account_status,
				       exists (
				         select 1 from pinpop.auth_oauth_identities i
				         join pinpop.auth_withdrawal_tombstones t
				           on t.provider = i.provider
				          and t.subject_lookup_key_id = i.subject_lookup_key_id
				          and t.subject_lookup_hmac = i.subject_lookup_hmac
				         where i.user_id = s.user_id
				           and t.status in ('PENDING', 'PROCESSING')
				       ) as withdrawal_pending
				from pinpop.auth_refresh_credentials r
				join pinpop.auth_sessions s on s.id = r.session_id
				join pinpop.auth_users u on u.id = s.user_id
				%s
				""".formatted(tail);
	}

	private static AccessCredential accessCredential(ResultSet rows) throws SQLException {
		return new AccessCredential(
				rows.getObject("id", UUID.class), rows.getObject("session_id", UUID.class),
				rows.getObject("user_id", UUID.class),
				AuthAccountStatus.valueOf(rows.getString("account_status")),
				channel(rows.getString("client_kind")),
				com.pinpop.auth.domain.model.AuthSessionStatus.valueOf(
						rows.getString("session_status")),
				nullableDigest(rows, "csrf"),
				CredentialStatus.valueOf(rows.getString("credential_status")),
				nullableDigest(rows, "credential"),
				instant(rows, "expires_at"), instant(rows, "idle_expires_at"),
				instant(rows, "absolute_expires_at"), rows.getBoolean("withdrawal_pending"));
	}

	private static RefreshCredential refreshCredential(ResultSet rows) throws SQLException {
		return new RefreshCredential(
				rows.getObject("id", UUID.class), rows.getObject("session_id", UUID.class),
				rows.getObject("user_id", UUID.class),
				AuthAccountStatus.valueOf(rows.getString("account_status")),
				channel(rows.getString("client_kind")),
				com.pinpop.auth.domain.model.AuthSessionStatus.valueOf(
						rows.getString("session_status")),
				instant(rows, "confirmation_expires_at"),
				nullableDigest(rows, "csrf"),
				CredentialStatus.valueOf(rows.getString("credential_status")),
				nullableDigest(rows, "credential"), instant(rows, "issued_at"),
				instant(rows, "expires_at"), nullableDigest(rows, "idempotency"),
				rows.getObject("successor_id", UUID.class),
				nullableEncrypted(rows, "sealed_response"),
				instant(rows, "sealed_response_until"), instant(rows, "idle_expires_at"),
				instant(rows, "absolute_expires_at"), rows.getBoolean("withdrawal_pending"));
	}

	private static AuthChannel channel(String value) {
		return switch (value) {
			case "web", "WEB" -> AuthChannel.WEB;
			case "native", "NATIVE" -> AuthChannel.NATIVE;
			default -> throw new IllegalStateException("unknown persisted auth channel");
		};
	}

	private static String credentialPredicate(String alias, int size) {
		return keyedDigestPredicate(alias, "credential_key_id", "credential_hmac", size);
	}

	private static String keyedDigestPredicate(String alias, String keyColumn,
			String digestColumn, int size) {
		if (size < 1 || size > 3) {
			throw new IllegalArgumentException("keyed lookup requires one to three candidates");
		}
		StringBuilder predicate = new StringBuilder("(");
		for (int index = 0; index < size; index++) {
			if (index > 0) {
				predicate.append(" or ");
			}
			predicate.append('(').append(alias).append('.').append(keyColumn)
					.append(" = :candidate_key_").append(index)
					.append(" and ").append(alias)
					.append('.').append(digestColumn)
					.append(" = :candidate_digest_").append(index)
					.append(')');
		}
		return predicate.append(')').toString();
	}

	private static Map<String, Object> credentialParams(List<KeyedDigest> candidates) {
		return keyedDigestParams(candidates);
	}

	private static Map<String, Object> keyedDigestParams(List<KeyedDigest> candidates) {
		if (candidates == null || candidates.size() < 1 || candidates.size() > 3
				|| candidates.stream().anyMatch(java.util.Objects::isNull)) {
			throw new IllegalArgumentException("keyed lookup requires one to three candidates");
		}
		Map<String, Object> values = new HashMap<>();
		for (int index = 0; index < candidates.size(); index++) {
			values.put("candidate_key_" + index, candidates.get(index).keyId());
			values.put("candidate_digest_" + index, candidates.get(index).digest());
		}
		return values;
	}

	private static byte[] requireStateDigest(byte[] stateDigest) {
		if (stateDigest == null || stateDigest.length != 32) {
			throw new IllegalArgumentException("OAuth state digest must be 32 bytes");
		}
		return Arrays.copyOf(stateDigest, stateDigest.length);
	}

	private boolean replaceIdentity(UUID identityId, EncryptedValue expected,
			EncryptedValue replacement) {
		return this.jdbc.sql("""
				update pinpop.auth_oauth_identities
				set subject_key_id = :new_key_id, subject_nonce = :new_nonce,
				    subject_ciphertext = :new_ciphertext
				where id = :id and subject_key_id = :old_key_id
				  and subject_nonce = :old_nonce and subject_ciphertext = :old_ciphertext
				""")
				.param("new_key_id", replacement.keyId())
				.param("new_nonce", replacement.nonce())
				.param("new_ciphertext", replacement.ciphertext())
				.param("id", identityId)
				.param("old_key_id", expected.keyId())
				.param("old_nonce", expected.nonce())
				.param("old_ciphertext", expected.ciphertext())
				.update() == 1;
	}

	private boolean replaceProfileRow(UUID profileId, EncryptedProfile expected,
			Instant expectedUpdatedAt, EncryptedProfile replacement,
			Instant replacementUpdatedAt) {
		Map<String, Object> values = rekeyProfileParams(
				new PiiProfileHolder(profileId, expected, expectedUpdatedAt), replacement);
		values.put("replacement_updated_at", timestamp(replacementUpdatedAt));
		return this.jdbc.sql("""
				update pinpop.auth_user_profiles
				set email_key_id = :new_email_key_id, email_nonce = :new_email_nonce,
				    email_ciphertext = :new_email_ciphertext,
				    name_key_id = :new_name_key_id, name_nonce = :new_name_nonce,
				    name_ciphertext = :new_name_ciphertext,
				    updated_at = :replacement_updated_at
				where id = :id and updated_at = :updated_at
				  and email_key_id is not distinct from :old_email_key_id and email_nonce is not distinct from :old_email_nonce
				  and email_ciphertext is not distinct from :old_email_ciphertext
				  and name_key_id is not distinct from :old_name_key_id and name_nonce is not distinct from :old_name_nonce
				  and name_ciphertext is not distinct from :old_name_ciphertext
				""")
				.params(values)
				.update() == 1;
	}

	private int revokeSessions(String selector, Map<String, Object> selectorParams,
			AuthSessionClosedReason reason, Instant databaseNow) {
		if (reason == null || databaseNow == null) {
			throw new IllegalArgumentException("session revocation reason and clock are required");
		}
		Map<String, Object> values = new HashMap<>(selectorParams);
		values.put("reason", reason.name());
		values.put("db_now", timestamp(databaseNow));
		List<UUID> revoked = this.jdbc.sql("""
				update pinpop.auth_sessions s
				set status = 'REVOKED', revoked_at = :db_now, closed_reason = :reason
				where status <> 'REVOKED' and %s
				returning id
				""".formatted(selector))
				.params(values)
				.query(UUID.class)
				.list();
		if (revoked.isEmpty()) {
			return 0;
		}
		this.jdbc.sql("""
				update pinpop.auth_access_credentials
				set status = 'REVOKED', revoked_at = :db_now
				where session_id in (:session_ids) and status = 'ACTIVE'
				""")
				.param("db_now", timestamp(databaseNow))
				.param("session_ids", revoked)
				.update();
		this.jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set status = 'REVOKED', revoked_at = :db_now
				where session_id in (:session_ids) and status = 'ACTIVE'
				""")
				.param("db_now", timestamp(databaseNow))
				.param("session_ids", revoked)
				.update();
		return revoked.size();
	}

	private static Map<String, Object> profileParams(NewProfile profile) {
		Map<String, Object> values = new HashMap<>();
		values.put("id", profile.id());
		values.put("user_id", profile.userId());
        values.put("source", profile.profile().provider().name());
		values.put("email_ciphertext", (profile.profile().email() == null ? null : profile.profile().email().ciphertext()));
		values.put("email_key_id", (profile.profile().email() == null ? null : profile.profile().email().keyId()));
		values.put("email_nonce", (profile.profile().email() == null ? null : profile.profile().email().nonce()));
		values.put("name_ciphertext", (profile.profile().name() == null ? null : profile.profile().name().ciphertext()));
		values.put("name_key_id", (profile.profile().name() == null ? null : profile.profile().name().keyId()));
		values.put("name_nonce", (profile.profile().name() == null ? null : profile.profile().name().nonce()));
		values.put("updated_at", timestamp(profile.updatedAt()));
		return values;
	}

	private static Map<String, Object> ticketParams(NewNativeTicket ticket) {
		Map<String, Object> values = ticketMaterialParams(
				ticket.credential(), ticket.verifierChallenge(), ticket.subjectLookup(),
				ticket.subject(), ticket.profile());
		values.put("id", ticket.id());
		values.put("attempt_id", ticket.attemptId());
		values.put("created_at", timestamp(ticket.createdAt()));
		return values;
	}

	private static Map<String, Object> ticketMaterialParams(
			com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest credential,
			byte[] verifier, SubjectLookup lookup, EncryptedValue subject,
			EncryptedProfile profile) {
		Map<String, Object> values = new HashMap<>();
		values.put("credential_hmac", credential.digest());
		values.put("credential_key_id", credential.keyId());
		values.put("verifier", verifier);
		values.put("lookup_hmac", lookup.hmac());
        values.put("provider", lookup.provider().wireValue());
		values.put("lookup_key_id", lookup.keyId());
		values.put("subject_ciphertext", subject.ciphertext());
		values.put("subject_key_id", subject.keyId());
		values.put("subject_nonce", subject.nonce());
		values.put("email_ciphertext", (profile.email() == null ? null : profile.email().ciphertext()));
		values.put("email_key_id", (profile.email() == null ? null : profile.email().keyId()));
		values.put("email_nonce", (profile.email() == null ? null : profile.email().nonce()));
		values.put("name_ciphertext", (profile.name() == null ? null : profile.name().ciphertext()));
		values.put("name_key_id", (profile.name() == null ? null : profile.name().keyId()));
		values.put("name_nonce", (profile.name() == null ? null : profile.name().nonce()));
		return values;
	}

	private static Map<String, Object> rekeyProfileParams(PiiProfileHolder expected,
			EncryptedProfile replacement) {
		Map<String, Object> values = new HashMap<>();
		values.put("id", expected.id());
		values.put("updated_at", timestamp(expected.businessUpdatedAt()));
		values.put("new_email_key_id", (replacement.email() == null ? null : replacement.email().keyId()));
		values.put("new_email_nonce", (replacement.email() == null ? null : replacement.email().nonce()));
		values.put("new_email_ciphertext", (replacement.email() == null ? null : replacement.email().ciphertext()));
		values.put("new_name_key_id", (replacement.name() == null ? null : replacement.name().keyId()));
		values.put("new_name_nonce", (replacement.name() == null ? null : replacement.name().nonce()));
		values.put("new_name_ciphertext", (replacement.name() == null ? null : replacement.name().ciphertext()));
		values.put("old_email_key_id", (expected.profile().email() == null ? null : expected.profile().email().keyId()));
		values.put("old_email_nonce", (expected.profile().email() == null ? null : expected.profile().email().nonce()));
		values.put("old_email_ciphertext", (expected.profile().email() == null ? null : expected.profile().email().ciphertext()));
		values.put("old_name_key_id", (expected.profile().name() == null ? null : expected.profile().name().keyId()));
		values.put("old_name_nonce", (expected.profile().name() == null ? null : expected.profile().name().nonce()));
		values.put("old_name_ciphertext", (expected.profile().name() == null ? null : expected.profile().name().ciphertext()));
		return values;
	}
}
