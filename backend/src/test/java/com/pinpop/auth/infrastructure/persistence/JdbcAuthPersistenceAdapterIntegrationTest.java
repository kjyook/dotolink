package com.pinpop.auth.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.NativeTicketStatus;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.SignupContinuationStatus;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort.ExpiredSession;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.AttemptReservation;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.LoginAttempt;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewIdentity;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewLoginAttempt;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewNativeTicket;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewProfile;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewSession;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewSignupContinuation;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewUser;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.PolicyDescriptor;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.CredentialStatus;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.NewAccessCredential;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.NewRefreshCredential;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.RefreshRotation;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.FailureReason;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.NewUnlinkFence;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.NewWithdrawalTombstone;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.ReceiptStatus;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.ReceiptTimeClass;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.Referrer;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.Source;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalClaim;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalOutcome;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.model.AuthSessionClosedReason;
import com.pinpop.auth.domain.model.AuthSessionStatus;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.PolicyEvidence;
import com.pinpop.auth.domain.model.SubjectLookup;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class JdbcAuthPersistenceAdapterIntegrationTest {

	private static final List<String> TABLES = List.of(
			"auth_access_credentials", "auth_crypto_metadata", "auth_login_attempts",
			"auth_native_tickets", "auth_oauth_identities", "auth_policy_acceptances",
			"auth_refresh_credentials", "auth_sessions", "auth_signup_continuations",
			"auth_unlink_events", "auth_user_profiles", "auth_users",
			"auth_withdrawal_tombstones");

	private static PostgreSQLContainer postgres;

	private static JdbcClient jdbc;

	private static JdbcAuthPersistenceAdapter persistence;

	private static TransactionTemplate transactions;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
			.withDatabaseName("pinpop")
			.withUsername("pinpop_migrator")
			.withPassword(UUID.randomUUID().toString());
		postgres.start();

		DataSource dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql",
							"V1__initialize_pinpop_schema.sql")));
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql",
							"V2__create_auth_session_lifecycle.sql")));
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(
                    Path.of("..", "infra", "postgresql", "sql", "V22__add_native_apple_auth.sql")));
		}
		jdbc = JdbcClient.create(dataSource);
		persistence = new JdbcAuthPersistenceAdapter(jdbc);
		transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@BeforeEach
	void resetBusinessState() {
		jdbc.sql("truncate table " + TABLES.stream()
				.map(table -> "pinpop." + table)
				.collect(java.util.stream.Collectors.joining(", ")) + " cascade")
			.update();
		jdbc.sql("alter sequence pinpop.auth_security_order_seq restart with 1").update();
	}

	@Test
	void catalogHasTheExactTablesSequenceStatesIndexesAndPrivacyShape() {
		assertThat(jdbc.sql("""
				select tablename from pg_catalog.pg_tables
				where schemaname = 'pinpop' order by tablename
				""").query(String.class).list()).containsExactlyElementsOf(TABLES);
		assertThat(jdbc.sql("select to_regclass('pinpop.auth_security_order_seq')::text")
			.query(String.class).single()).isEqualTo("pinpop.auth_security_order_seq");
		assertThat(jdbc.sql("""
				select count(*) from information_schema.columns
				where table_schema = 'pinpop' and column_name in (
				  'provider_email_verified', 'provider_consent_observed_at', 'row_version',
				  'last_login_at', 'config_generation'
				)
				""").query(Long.class).single()).isZero();
		assertThat(jdbc.sql("""
				select indexname from pg_catalog.pg_indexes
				where schemaname = 'pinpop' and indexname in (
				  'auth_login_attempts_rate_window_index',
				  'auth_login_attempts_outstanding_index',
				  'auth_login_attempts_handoff_metadata_unique',
					  'auth_sessions_active_expiry_index',
					  'auth_access_credentials_one_active_index',
					  'auth_refresh_credentials_id_session_unique',
					  'auth_refresh_credentials_one_successor_index',
					  'auth_refresh_credentials_one_active_index',
				  'auth_withdrawal_tombstones_active_lookup_index',
				  'auth_withdrawal_tombstones_due_index',
				  'auth_unlink_events_active_fence_index',
				  'auth_unlink_events_receipt_retention_index'
				) order by indexname
					""").query(String.class).list()).hasSize(12);
		assertThat(jdbc.sql("""
				select count(*) from pg_catalog.pg_constraint c
				join pg_catalog.pg_namespace n on n.oid = c.connamespace
				where n.nspname = 'pinpop' and not c.convalidated
				""").query(Long.class).single()).isZero();
	}

	@Test
	void nativePendingAndProcessingAttemptsRequireANonNullThirtyTwoByteChallenge() {
		assertSqlConstraintViolation(
				() -> insertRawNativeAttempt("PENDING", null, 3),
				"23514", "auth_login_attempts_channel_material_check");
		assertSqlConstraintViolation(
				() -> insertRawNativeAttempt("PROCESSING", null, 4),
				"23514", "auth_login_attempts_channel_material_check");

		UUID attemptId = insertRawNativeAttempt("PENDING", bytes(32, 5), 5);
		assertThat(jdbc.sql("""
				update pinpop.auth_login_attempts set status = 'PROCESSING'
				where id = :id
				""").param("id", attemptId).update()).isEqualTo(1);
		assertThat(jdbc.sql("""
				select octet_length(native_ticket_challenge)
				from pinpop.auth_login_attempts where id = :id
				""").param("id", attemptId).query(Integer.class).single()).isEqualTo(32);
	}

	@Test
	void nativeSessionConfirmationStateIsEnforcedWithoutChangingWebOrRevokedShapes() {
		Instant now = inTransaction(persistence::databaseNow);
		Member member = inTransaction(() -> insertMember(now, 6));

		assertSqlConstraintViolation(
				() -> insertRawSession(member.userId(), "NATIVE", "ACTIVE", null, 7),
				"23514", "auth_sessions_confirmation_shape_check");
		assertSqlConstraintViolation(
				() -> insertRawSession(
						member.userId(), "NATIVE", "PENDING_CONFIRMATION", now, 8),
				"23514", "auth_sessions_confirmation_shape_check");

		List<UUID> validSessions = List.of(
				insertRawSession(member.userId(), "NATIVE", "PENDING_CONFIRMATION", null, 9),
				insertRawSession(member.userId(), "NATIVE", "ACTIVE", now, 10),
				insertRawSession(member.userId(), "NATIVE", "REVOKED", null, 11),
				insertRawSession(member.userId(), "NATIVE", "REVOKED", now, 12),
				insertRawSession(member.userId(), "WEB", "ACTIVE", now, 13),
				insertRawSession(member.userId(), "WEB", "REVOKED", now, 14));
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_sessions where id in (:ids)
				""").param("ids", validSessions).query(Long.class).single())
			.isEqualTo(6);
	}

	@Test
	void signupContinuationInsertionBindsOriginatingAttemptMetadataAndNativeVerifier() {
		UUID attemptId = UUID.randomUUID();
		byte[] state = bytes(32, 15);
		var attempt = inTransaction(() -> {
			assertThat(persistence.reserveLoginAttempt(
					nativeAttempt(attemptId, state), 10_000, 3))
				.isEqualTo(AttemptReservation.CREATED);
			return persistence.claimNativeLoginAttempt(state).orElseThrow();
		});
		Instant createdAt = inTransaction(persistence::databaseNow);
		SubjectLookup subject = lookup(16);

		assertThatThrownBy(() -> persistence.insertSignupContinuation(
				continuation(attempt, attempt.securityOrder() + 100, AuthChannel.NATIVE,
						"map", attempt.nativeTicketChallenge(), subject, createdAt, 18)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessage("Signup continuation origin does not match the claimed login attempt");
		assertThatThrownBy(() -> persistence.insertSignupContinuation(
				continuation(attempt, attempt.securityOrder(), AuthChannel.WEB,
						"map", null, subject, createdAt, 22)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessage("Signup continuation origin does not match the claimed login attempt");
		assertThatThrownBy(() -> persistence.insertSignupContinuation(
				continuation(attempt, attempt.securityOrder(), AuthChannel.NATIVE,
						"archive", attempt.nativeTicketChallenge(), subject, createdAt, 27)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessage("Signup continuation origin does not match the claimed login attempt");
		assertThatThrownBy(() -> persistence.insertSignupContinuation(
				continuation(attempt, attempt.securityOrder(), AuthChannel.NATIVE,
						"map", bytes(32, 30), subject, createdAt, 31)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessage("Signup continuation origin does not match the claimed login attempt");

		NewSignupContinuation valid = continuation(
				attempt, attempt.securityOrder(), AuthChannel.NATIVE,
				"map", attempt.nativeTicketChallenge(), subject, createdAt, 32);
		persistence.insertSignupContinuation(valid);
		Object[] stored = jdbc.sql("""
				select security_order, channel, return_target, verifier_challenge
				from pinpop.auth_signup_continuations where id = :id
				""").param("id", valid.id())
			.query((rows, rowNumber) -> new Object[] { rows.getLong(1), rows.getString(2),
					rows.getString(3), rows.getBytes(4) }).single();
		assertThat(stored).hasSize(4);
		assertThat(stored[0]).isEqualTo(attempt.securityOrder());
		assertThat(stored[1]).isEqualTo("native");
		assertThat(stored[2]).isEqualTo("map");
		assertThat((byte[]) stored[3]).containsExactly(attempt.nativeTicketChallenge());
		assertThat(inTransaction(() -> persistence.resolveLoginAttempt(
				attempt.id(), true, persistence.databaseNow()))).isTrue();

		byte[] webState = bytes(32, 120);
		KeyedDigest webBinding = digest("binding-active", 121);
		var webAttempt = inTransaction(() -> {
			assertThat(persistence.reserveLoginAttempt(
					webAttempt(webState, digest("binding-active", 122)), 10_000, 3))
				.isEqualTo(AttemptReservation.CREATED);
			return persistence.claimWebLoginAttempt(
					webState, List.of(webBinding)).orElseThrow();
		});
		NewSignupContinuation webContinuation = continuation(
				webAttempt, webAttempt.securityOrder(), AuthChannel.WEB,
				"map", null, subject, createdAt, 123);
		persistence.insertSignupContinuation(webContinuation);
		assertThat(jdbc.sql("""
				select channel || ',' || (verifier_challenge is null)::int
				from pinpop.auth_signup_continuations where id = :id
				""").param("id", webContinuation.id()).query(String.class).single())
			.isEqualTo("web,1");
		assertThat(inTransaction(() -> persistence.resolveLoginAttempt(
				webAttempt.id(), true, persistence.databaseNow()))).isTrue();
	}

	@Test
	void nativeTicketInsertionBindsClaimedNativeAttemptChannelAndVerifier() {
		Instant createdAt = inTransaction(persistence::databaseNow);
		SubjectLookup subject = lookup(35);

		UUID mismatchAttemptId = UUID.randomUUID();
		byte[] mismatchState = bytes(32, 36);
		var mismatchAttempt = inTransaction(() -> {
			assertThat(persistence.reserveLoginAttempt(
					nativeAttempt(mismatchAttemptId, mismatchState), 10_000, 3))
				.isEqualTo(AttemptReservation.CREATED);
			return persistence.claimNativeLoginAttempt(mismatchState).orElseThrow();
		});
		assertThatThrownBy(() -> inTransaction(() -> {
			persistence.insertNativeTicket(new NewNativeTicket(
					UUID.randomUUID(), mismatchAttempt.id(), digest("credential-active", 37),
					bytes(32, 99), subject, encrypted("pii-active", 38),
					profile("pii-active", 39), createdAt));
			return null;
		})).isInstanceOf(IllegalStateException.class)
			.hasMessage("Native ticket origin does not match the claimed Native attempt");

		byte[] webState = bytes(32, 40);
		KeyedDigest webBinding = digest("binding-active", 41);
		NewLoginAttempt newWebAttempt = webAttempt(
				webState, digest("binding-active", 42));
		var claimedWebAttempt = inTransaction(() -> {
			assertThat(persistence.reserveLoginAttempt(
					newWebAttempt, 10_000, 3)).isEqualTo(AttemptReservation.CREATED);
			return persistence.claimWebLoginAttempt(webState, List.of(webBinding)).orElseThrow();
		});
		assertThatThrownBy(() -> inTransaction(() -> {
			persistence.insertNativeTicket(new NewNativeTicket(
					UUID.randomUUID(), claimedWebAttempt.id(), digest("credential-active", 43),
					bytes(32, 44), subject, encrypted("pii-active", 45),
					profile("pii-active", 46), createdAt));
			return null;
		})).isInstanceOf(IllegalStateException.class)
			.hasMessage("Native ticket origin does not match the claimed Native attempt");

		UUID validAttemptId = UUID.randomUUID();
		UUID validTicketId = UUID.randomUUID();
		KeyedDigest validCredential = digest("credential-active", 47);
		byte[] validState = bytes(32, 48);
		var validAttempt = inTransaction(() -> {
			assertThat(persistence.reserveLoginAttempt(
					nativeAttempt(validAttemptId, validState), 10_000, 3))
				.isEqualTo(AttemptReservation.CREATED);
			return persistence.claimNativeLoginAttempt(validState).orElseThrow();
		});
		inTransaction(() -> {
			persistence.insertNativeTicket(new NewNativeTicket(
					validTicketId, validAttempt.id(), validCredential,
					validAttempt.nativeTicketChallenge(), subject,
					encrypted("pii-active", 49), profile("pii-active", 50), createdAt));
			assertThat(persistence.resolveLoginAttempt(
					validAttempt.id(), true, persistence.databaseNow())).isTrue();
			return null;
		});

		var ticket = persistence.findNativeTicket(List.of(validCredential)).orElseThrow();
		assertThat(ticket.attemptId()).isEqualTo(validAttempt.id());
		assertThat(ticket.attemptChannel()).isEqualTo(AuthChannel.NATIVE);
		assertThat(ticket.verifierChallenge())
			.isEqualTo(validAttempt.nativeTicketChallenge());
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_native_tickets
				where attempt_id in (:mismatch_attempt_id, :web_attempt_id)
				""")
				.param("mismatch_attempt_id", mismatchAttempt.id())
				.param("web_attempt_id", claimedWebAttempt.id())
				.query(Long.class).single()).isZero();
	}

	@Test
	void credentialProjectionExposesAndConditionallyRotatesTheSessionCsrfBinding() {
		SessionFamily family = inTransaction(() -> insertSessionFamily(35));
		SessionFamily otherFamily = inTransaction(() -> insertSessionFamily(45));
		KeyedDigest original = digest("binding-active", 36);
		KeyedDigest replacement = digest("binding-active", 55);
		Instant databaseNow = family.createdAt().plusSeconds(60);
		List<Instant> lifetimes = sessionLifetimes(family.sessionId());

		assertThat(persistence.findAccessCredential(List.of(family.access().credential())))
			.get().extracting(value -> value.csrfBinding()).isEqualTo(original);
		assertThat(persistence.findRefreshCredential(List.of(family.refresh().credential())))
			.get().extracting(value -> value.csrfBinding()).isEqualTo(original);
		assertThat(inTransaction(() -> persistence.rotateSessionCsrfBinding(
				family.sessionId(), family.refresh().id(), replacement, databaseNow))).isTrue();
		assertThat(sessionLifetimes(family.sessionId())).isEqualTo(lifetimes);
		assertThat(persistence.findAccessCredential(List.of(family.access().credential())))
			.get().extracting(value -> value.csrfBinding()).isEqualTo(replacement);
		assertThat(persistence.findRefreshCredential(List.of(family.refresh().credential())))
			.get().satisfies(value -> {
				assertThat(value.csrfBinding()).isEqualTo(replacement);
				assertThat(value.credentialStatus()).isEqualTo(CredentialStatus.ACTIVE);
			});

		assertThat(inTransaction(() -> persistence.rotateSessionCsrfBinding(
				family.sessionId(), otherFamily.refresh().id(),
				digest("binding-active", 56), databaseNow))).isFalse();
		assertThat(persistence.findAccessCredential(List.of(family.access().credential())))
			.get().extracting(value -> value.csrfBinding()).isEqualTo(replacement);
	}

	@Test
	void sentinelInitializesOnlyBeforeAnySubjectReferenceAndThenFailsClosed() {
		byte[] sentinel = bytes(32, 1);
		assertThat(inTransaction(() -> persistence
			.ensureAndReadSubjectLookupSentinel(sentinel))).containsExactly(sentinel);
		assertThat(inTransaction(() -> persistence
			.ensureAndReadSubjectLookupSentinel(bytes(32, 2)))).containsExactly(sentinel);

		resetBusinessState();
		Member member = inTransaction(() -> insertMember(persistence.databaseNow(), 10));
		assertThat(member.lookup()).isNotNull();
		assertThatThrownBy(() -> inTransaction(() ->
				persistence.ensureAndReadSubjectLookupSentinel(sentinel)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("sentinel is absent");
	}

	@Test
	void attemptReservationUsesOneSerializedClockAndCountsEveryWebStatus() {
		KeyedDigest rate = digest("binding-active", 9);
		byte[] firstState = bytes(32, 11);
		for (int index = 0; index < 3; index++) {
			int seed = 11 + index;
			assertThat(inTransaction(() -> persistence.reserveLoginAttempt(
					webAttempt(bytes(32, seed), rate), 10_000, 3)))
				.isEqualTo(AttemptReservation.CREATED);
		}

		assertThat(inTransaction(() -> persistence.claimNativeLoginAttempt(firstState))).isEmpty();
		assertThat(inTransaction(() -> persistence.claimWebLoginAttempt(
				firstState, List.of(digest("binding-active", 99))))).isEmpty();
		var claimed = inTransaction(() -> persistence.claimWebLoginAttempt(
				firstState, List.of(digest("binding-active", 12))));
		assertThat(claimed).isPresent();
		assertThat(inTransaction(() -> persistence.resolveLoginAttempt(
				claimed.orElseThrow().id(), true, persistence.databaseNow()))).isTrue();
		assertThat(inTransaction(() -> persistence.reserveLoginAttempt(
				webAttempt(bytes(32, 20), rate), 10_000, 3)))
			.isEqualTo(AttemptReservation.WEB_ROLLING_LIMIT);
		assertThat(inTransaction(() -> persistence.reserveLoginAttempt(
				nativeAttempt(bytes(32, 21)), 2, 3)))
			.isEqualTo(AttemptReservation.GLOBAL_LIMIT);
	}

	@Test
	void concurrentWebCallbackClaimsHaveExactlyOneBindingValidatedWinner() throws Exception {
		byte[] state = bytes(32, 22);
		assertThat(inTransaction(() -> persistence.reserveLoginAttempt(
				webAttempt(state, digest("binding-active", 23)), 10_000, 3)))
			.isEqualTo(AttemptReservation.CREATED);
		List<Boolean> results = race(
				() -> inTransaction(() -> persistence.claimWebLoginAttempt(
						state, List.of(digest("binding-active", 23))).isPresent()),
				() -> inTransaction(() -> persistence.claimWebLoginAttempt(
						state, List.of(digest("binding-active", 23))).isPresent()));

		assertThat(results).containsExactlyInAnyOrder(true, false);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_login_attempts
				where state_digest = :state and status = 'PROCESSING'
				""").param("state", state).query(Long.class).single()).isEqualTo(1);
	}

	@Test
	void identityPolicyAndPiiMaintenanceAreTotalConditionalAndTimestampSafe() {
		Instant now = inTransaction(persistence::databaseNow);
		Member member = inTransaction(() -> insertMember(now, 30));

		var active = persistence.findIdentity(member.lookup(), false);
		assertThat(active.state()).isEqualTo(AuthIdentityState.ACTIVE);
		assertThat(active.accountStatus()).isEqualTo(AuthAccountStatus.ACTIVE);
		assertThat(inTransaction(() -> persistence.findIdentity(member.lookup(), true)).state())
			.isEqualTo(AuthIdentityState.ACTIVE);
		assertThat(persistence.findPolicyAcceptance(member.userId(), "terms-v1", "privacy-v1",
				false)).contains(PolicyEvidence.direct("terms-v1", "privacy-v1"));
		assertThat(persistence.findIdentity(lookup(99), false).state())
			.isEqualTo(AuthIdentityState.MISSING);

		EncryptedProfile replacement = profile("pii-new", 40);
		assertThat(inTransaction(() -> persistence.replaceProfile(active.profileId(),
				active.encryptedProfile(), active.profileUpdatedAt(), replacement,
				active.profileUpdatedAt()))).isTrue();
		assertThat(persistence.findIdentity(member.lookup(), false).profileUpdatedAt())
			.isEqualTo(active.profileUpdatedAt());
		assertThat(inTransaction(() -> persistence.replaceProfile(active.profileId(),
				active.encryptedProfile(), active.profileUpdatedAt(), profile("pii-new", 41),
				active.profileUpdatedAt()))).isFalse();

		jdbc.sql("update pinpop.auth_users set status = 'SUSPENDED' where id = :id")
			.param("id", member.userId()).update();
		assertThat(persistence.findIdentity(member.lookup(), false).state())
			.isEqualTo(AuthIdentityState.SUSPENDED);
	}

	@Test
	void identityLookupFailsClosedWhenTheRequiredProfileRowIsMissing() {
		Member member = inTransaction(() -> insertMember(persistence.databaseNow(), 31));
		jdbc.sql("delete from pinpop.auth_user_profiles where user_id = :user_id")
			.param("user_id", member.userId())
			.update();

		assertThatThrownBy(() -> persistence.findIdentity(member.lookup(), false))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("missing its profile");
		assertThatThrownBy(() -> inTransaction(
				() -> persistence.findIdentity(member.lookup(), true)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("missing its profile");
	}

	@Test
	void policyGrammarAndHistoricalTagMappingFailClosed() {
		Instant now = persistence.databaseNow();
		PolicyDescriptor current = new PolicyDescriptor(
				"terms-v1", "privacy-v1", "terms_tag_v1", "privacy_tag_v1");
		assertThat(persistence.isKakaoPolicyMappingHistoricallyCompatible(current)).isTrue();

		UUID firstUser = UUID.randomUUID();
		inTransaction(() -> {
			persistence.insertUser(new NewUser(firstUser, now));
			persistence.insertPolicyAcceptance(UUID.randomUUID(), firstUser,
					new PolicyEvidence("terms-v1", "privacy-v1",
							com.pinpop.auth.domain.model.PolicyAcceptanceSource.KAKAO_SYNC,
							"terms_tag_v1", "privacy_tag_v1", now, now), now);
			return null;
		});
		assertThat(persistence.isKakaoPolicyMappingHistoricallyCompatible(current)).isTrue();
		assertThat(persistence.isKakaoPolicyMappingHistoricallyCompatible(new PolicyDescriptor(
				"terms-v2", "privacy-v2", "terms_tag_v1", "privacy_tag_v2"))).isFalse();
		assertThat(persistence.isKakaoPolicyMappingHistoricallyCompatible(new PolicyDescriptor(
				"terms-v1", "privacy-v1", "changed_terms_tag", "privacy_tag_v1"))).isFalse();
		assertThat(persistence.isKakaoPolicyMappingHistoricallyCompatible(new PolicyDescriptor(
				"terms-v2", "privacy-v2", "privacy_tag_v1", "fresh_privacy_tag"))).isFalse();
		assertThatThrownBy(() -> persistence.isKakaoPolicyMappingHistoricallyCompatible(
				PolicyDescriptor.absent())).isInstanceOf(IllegalArgumentException.class);

		UUID rawUser = UUID.randomUUID();
		jdbc.sql("insert into pinpop.auth_users (id, status, created_at, updated_at) "
				+ "values (:id, 'ACTIVE', :now, :now)")
			.param("id", rawUser).param("now", java.sql.Timestamp.from(now)).update();
		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.auth_policy_acceptances (
				  id, user_id, terms_version, privacy_version, acceptance_source,
				  kakao_terms_tag, kakao_privacy_tag,
				  kakao_terms_agreed_at, kakao_privacy_agreed_at, accepted_at
				) values (
				  :id, :user_id, 'terms-v2', 'privacy-v2', 'KAKAO_SYNC',
				  'invalid.tag', 'privacy_tag_v2', :now, :now, :now
				)
				""").param("id", UUID.randomUUID()).param("user_id", rawUser)
				.param("now", java.sql.Timestamp.from(now)).update())
			.isInstanceOf(RuntimeException.class);
	}

	@Test
	void keyRetirementCountsEveryLongAndShortLivedHolderAndDrainsToZero() {
		Instant now = inTransaction(persistence::databaseNow);
		Member member = inTransaction(() -> insertMember(now, 32));
		inTransaction(() -> {
			persistence.insertWithdrawalTombstone(new NewWithdrawalTombstone(
					UUID.randomUUID(), member.lookup(), encrypted("pii-active", 35), now));
			return null;
		});

		UUID ticketAttemptId = UUID.randomUUID();
		UUID ticketId = UUID.randomUUID();
		inTransaction(() -> {
			persistence.reserveLoginAttempt(
					nativeAttempt(ticketAttemptId, bytes(32, 36)), 10_000, 3);
			var ticketAttempt = persistence
				.claimNativeLoginAttempt(bytes(32, 36)).orElseThrow();
			persistence.insertNativeTicket(new NewNativeTicket(
					ticketId, ticketAttemptId, digest("credential-active", 37),
					ticketAttempt.nativeTicketChallenge(),
					lookup(39), encrypted("pii-active", 40), profile("pii-active", 41), now));
			return null;
		});

		UUID continuationAttemptId = UUID.randomUUID();
		inTransaction(() -> {
			persistence.reserveLoginAttempt(
					nativeAttempt(continuationAttemptId, bytes(32, 43)), 10_000, 3);
			var attempt = persistence.claimNativeLoginAttempt(bytes(32, 43)).orElseThrow();
			persistence.insertSignupContinuation(new NewSignupContinuation(
					UUID.randomUUID(), continuationAttemptId, attempt.securityOrder(),
					AuthChannel.NATIVE, "map", digest("credential-active", 44),
					attempt.nativeTicketChallenge(),
					lookup(46), encrypted("pii-active", 47), profile("pii-active", 48), now));
			persistence.resolveLoginAttempt(attempt.id(), true, now);
			return null;
		});
		inTransaction(() -> insertSessionFamily(49));
		inTransaction(() -> persistence.reserveLoginAttempt(
				webAttempt(bytes(32, 53), digest("binding-active", 54)), 10_000, 3));

		var referenced = persistence.keyReferenceCounts(
				"credential-active", "binding-active", "attempt-active",
				"pii-active", "retry-active");
		assertThat(referenced.credential()).isEqualTo(4);
		assertThat(referenced.binding()).isEqualTo(2);
		assertThat(referenced.loginAttempt()).isEqualTo(2);
		assertThat(referenced.pii()).isEqualTo(7);
		assertThat(referenced.retryEnvelope()).isZero();

		assertThat(inTransaction(() -> {
			persistence.acquireSubjectLock(lookup(39));
			persistence.lockNativeTicket(ticketId).orElseThrow();
			return persistence.consumeNativeTicket(
					ticketId, now, encrypted("retry-active", 55));
		})).isTrue();
		assertThat(persistence.keyReferenceCounts(
				"credential-active", "binding-active", "attempt-active",
				"pii-active", "retry-active").retryEnvelope()).isEqualTo(1);

		resetBusinessState();
		assertThat(persistence.keyReferenceCounts(
				"credential-active", "binding-active", "attempt-active",
				"pii-active", "retry-active").allZero()).isTrue();
	}

	@Test
	void temporaryDisplayKeyAloneProtectsRetirementUntilActualTerminalCleanup() {
		UUID ticket = UUID.randomUUID();
		UUID continuation = UUID.randomUUID();
		inTransaction(() -> {
			UUID ticketAttempt = UUID.randomUUID();
			persistence.reserveLoginAttempt(nativeAttempt(ticketAttempt, bytes(32, 60)), 10_000, 3);
			var claimedTicket = persistence.claimNativeLoginAttempt(bytes(32, 60)).orElseThrow();
			Instant now = persistence.databaseNow();
			EncryptedProfile mixed = new EncryptedProfile(encrypted("pii-active", 61), encrypted("pii-retiring", 62));
			persistence.insertNativeTicket(new NewNativeTicket(ticket, ticketAttempt,
					digest("credential-active", 63), claimedTicket.nativeTicketChallenge(), lookup(64),
					encrypted("pii-active", 65), mixed, now));
			persistence.resolveLoginAttempt(ticketAttempt, true, now);
			UUID signupAttempt = UUID.randomUUID();
			persistence.reserveLoginAttempt(nativeAttempt(signupAttempt, bytes(32, 66)), 10_000, 3);
			var claimedSignup = persistence.claimNativeLoginAttempt(bytes(32, 66)).orElseThrow();
			persistence.insertSignupContinuation(new NewSignupContinuation(continuation, signupAttempt,
					claimedSignup.securityOrder(), AuthChannel.NATIVE, "map", digest("credential-active", 67),
					claimedSignup.nativeTicketChallenge(), lookup(68), encrypted("pii-active", 69), mixed, now));
			persistence.resolveLoginAttempt(signupAttempt, true, now);
			return null;
		});
		assertThat(persistence.keyReferenceCounts("absent", "absent", "absent", "pii-retiring", "absent").pii()).isEqualTo(2);
		assertThat(inTransaction(() -> persistence.expireNativeTicket(ticket))).isTrue();
		assertThat(persistence.keyReferenceCounts("absent", "absent", "absent", "pii-retiring", "absent").pii()).isEqualTo(1);
		assertThat(inTransaction(() -> persistence.closeSignupContinuation(continuation,
				SignupContinuationStatus.TERMINAL, persistence.databaseNow()))).isTrue();
		assertThat(persistence.keyReferenceCounts("absent", "absent", "absent", "pii-retiring", "absent").pii()).isZero();
	}

	@Test
	void piiRekeyRollsBackToDbKeyProgressAndConcurrentReplicasSkipLockedRows()
			throws Exception {
		Member first = inTransaction(() -> insertMember(persistence.databaseNow(), 56));
		Member second = inTransaction(() -> insertMember(persistence.databaseNow(), 59));
		jdbc.sql("""
				update pinpop.auth_oauth_identities set subject_key_id = 'pii-old'
				where id in (:ids)
				""").param("ids", List.of(first.identityId(), second.identityId())).update();

		AtomicReference<UUID> rolledBackId = new AtomicReference<>();
		assertThatThrownBy(() -> inTransaction(() -> {
			var holder = persistence.lockNextIdentityForRekey("pii-active").orElseThrow();
			rolledBackId.set(holder.id());
			assertThat(persistence.replaceIdentityCiphertext(
					holder, encrypted("pii-active", 62))).isTrue();
			throw new IllegalStateException("force rollback");
		})).isInstanceOf(IllegalStateException.class).hasMessage("force rollback");
		assertThat(jdbc.sql("""
				select subject_key_id from pinpop.auth_oauth_identities where id = :id
				""").param("id", rolledBackId.get()).query(String.class).single())
			.isEqualTo("pii-old");

		List<UUID> updated = race(
				() -> inTransaction(() -> rekeyOneIdentity(63)),
				() -> inTransaction(() -> rekeyOneIdentity(64)));
		assertThat(updated).containsExactlyInAnyOrder(first.identityId(), second.identityId());
		assertThat(inTransaction(() -> persistence.lockNextIdentityForRekey("pii-active")))
			.isEmpty();
	}

	@Test
	void nativeTicketFirstConsumeKeepsOnlyThirtySecondReplayMaterial() {
		KeyedDigest ticketCredential = digest("credential-active", 50);
		SubjectLookup subjectLookup = lookup(51);
		UUID attemptId = UUID.randomUUID();
		UUID ticketId = UUID.randomUUID();
		Instant dbNow = inTransaction(() -> {
			assertThat(persistence.reserveLoginAttempt(nativeAttempt(attemptId, bytes(32, 52)),
					10_000, 3)).isEqualTo(AttemptReservation.CREATED);
			var attempt = persistence.claimNativeLoginAttempt(bytes(32, 52)).orElseThrow();
			Instant now = persistence.databaseNow();
			persistence.insertNativeTicket(new NewNativeTicket(
					ticketId, attemptId, ticketCredential, attempt.nativeTicketChallenge(), subjectLookup,
					encrypted("pii-active", 54), profile("pii-active", 55), now));
			return now;
		});

		var pending = persistence.findNativeTicket(List.of(ticketCredential)).orElseThrow();
		assertThat(pending.status()).isEqualTo(NativeTicketStatus.PENDING);
		assertThat(pending.subjectLookup()).isEqualTo(subjectLookup);
		EncryptedValue response = encrypted("retry-active", 60);
		assertThat(inTransaction(() -> {
			persistence.acquireSubjectLock(subjectLookup);
			var locked = persistence.lockNativeTicket(ticketId).orElseThrow();
			assertThat(locked.status()).isEqualTo(NativeTicketStatus.PENDING);
			return persistence.consumeNativeTicket(ticketId, dbNow, response);
		})).isTrue();
		assertThat(inTransaction(() -> persistence.consumeNativeTicket(ticketId, dbNow, response)))
			.isFalse();

		var consumed = persistence.findNativeTicket(List.of(ticketCredential)).orElseThrow();
		assertThat(consumed.status()).isEqualTo(NativeTicketStatus.CONSUMED);
		assertThat(consumed.subjectLookup()).isNull();
		assertThat(consumed.encryptedProfile()).isNull();
		assertThat(consumed.credential()).isEqualTo(ticketCredential);
		assertThat(consumed.sealedResponse()).isEqualTo(response);
		assertThat(inTransaction(() -> persistence.cleanConsumedNativeTicket(
				ticketId, consumed.sealedResponseUntil()))).isTrue();
		assertThat(persistence.findNativeTicket(List.of(ticketCredential))).isEmpty();
	}

	@Test
	void signupContinuationSupportsSubjectFirstConsumeAndTerminalErasure() {
		KeyedDigest credential = digest("credential-active", 70);
		SubjectLookup subjectLookup = lookup(71);
		UUID attemptId = UUID.randomUUID();
		UUID continuationId = UUID.randomUUID();
		Instant dbNow = inTransaction(() -> {
			assertThat(persistence.reserveLoginAttempt(nativeAttempt(attemptId, bytes(32, 72)),
					10_000, 3)).isEqualTo(AttemptReservation.CREATED);
			var attempt = persistence.claimNativeLoginAttempt(bytes(32, 72)).orElseThrow();
			Instant now = persistence.databaseNow();
			persistence.insertSignupContinuation(new NewSignupContinuation(
					continuationId, attemptId, attempt.securityOrder(), AuthChannel.NATIVE, "map",
					credential, attempt.nativeTicketChallenge(), subjectLookup,
					encrypted("pii-active", 74),
					profile("pii-active", 75), now));
			persistence.resolveLoginAttempt(attempt.id(), true, now);
			return now;
		});

		var pending = persistence.findSignupContinuation(List.of(credential)).orElseThrow();
		assertThat(pending.status()).isEqualTo(SignupContinuationStatus.PENDING);
		assertThat(inTransaction(() -> {
			persistence.acquireSubjectLock(subjectLookup);
			persistence.lockSignupContinuation(continuationId).orElseThrow();
			return persistence.consumeSignupContinuation(
					continuationId, dbNow, encrypted("retry-active", 76));
		})).isTrue();
		var consumed = persistence.findSignupContinuation(List.of(credential)).orElseThrow();
		assertThat(consumed.subjectLookup()).isNull();
		assertThat(consumed.sealedResponseUntil()).isEqualTo(dbNow.plusSeconds(30));
		assertThat(inTransaction(() -> persistence.cleanConsumedSignupContinuation(
				continuationId, consumed.sealedResponseUntil()))).isTrue();

		resetBusinessState();
		UUID closeAttemptId = UUID.randomUUID();
		UUID closeId = UUID.randomUUID();
		KeyedDigest closeCredential = digest("credential-active", 77);
		inTransaction(() -> {
			persistence.reserveLoginAttempt(nativeAttempt(closeAttemptId, bytes(32, 78)), 10_000, 3);
			var attempt = persistence.claimNativeLoginAttempt(bytes(32, 78)).orElseThrow();
			persistence.insertSignupContinuation(new NewSignupContinuation(
					closeId, closeAttemptId, attempt.securityOrder(), AuthChannel.NATIVE, "map",
					closeCredential, attempt.nativeTicketChallenge(), lookup(80),
					encrypted("pii-active", 81),
					profile("pii-active", 82), persistence.databaseNow()));
			persistence.resolveLoginAttempt(attempt.id(), true, persistence.databaseNow());
			return null;
		});
		assertThat(inTransaction(() -> persistence.closeSignupContinuation(closeId,
				SignupContinuationStatus.TERMINAL, persistence.databaseNow()))).isTrue();
		assertThat(persistence.findSignupContinuation(List.of(closeCredential))).isEmpty();
	}

	@Test
	void unlinkFenceTerminalizesLinkedAttemptsTicketsAndContinuationsTogether() {
		SubjectLookup subject = lookup(83);
		KeyedDigest ticketCredential = digest("credential-active", 84);
		KeyedDigest continuationCredential = digest("credential-active", 85);
		UUID ticketAttemptId = UUID.randomUUID();
		UUID continuationAttemptId = UUID.randomUUID();
		long fenceOrder = inTransaction(() -> {
			persistence.reserveLoginAttempt(
					nativeAttempt(ticketAttemptId, bytes(32, 86)), 10_000, 3);
			var ticketAttempt = persistence.claimNativeLoginAttempt(bytes(32, 86)).orElseThrow();
			persistence.insertNativeTicket(new NewNativeTicket(
					UUID.randomUUID(), ticketAttemptId, ticketCredential,
					ticketAttempt.nativeTicketChallenge(), subject,
					encrypted("pii-active", 88), profile("pii-active", 89),
					persistence.databaseNow()));
			persistence.resolveLoginAttempt(ticketAttempt.id(), true, persistence.databaseNow());

			persistence.reserveLoginAttempt(
					nativeAttempt(continuationAttemptId, bytes(32, 90)), 10_000, 3);
			var continuationAttempt = persistence
				.claimNativeLoginAttempt(bytes(32, 90)).orElseThrow();
			persistence.insertSignupContinuation(new NewSignupContinuation(
					UUID.randomUUID(), continuationAttemptId, continuationAttempt.securityOrder(),
					AuthChannel.NATIVE, "map", continuationCredential,
					continuationAttempt.nativeTicketChallenge(), subject,
					encrypted("pii-active", 92), profile("pii-active", 93),
					persistence.databaseNow()));
			persistence.resolveLoginAttempt(
					continuationAttempt.id(), true, persistence.databaseNow());
			return Math.max(ticketAttempt.securityOrder(), continuationAttempt.securityOrder());
		});

		assertThat(inTransaction(() -> {
			persistence.acquireSubjectLock(subject);
			return persistence.terminalizeTemporaryState(
					subject, fenceOrder, persistence.databaseNow());
		})).isEqualTo(4);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_login_attempts
				where id in (:ids) and status = 'TERMINAL'
				""").param("ids", List.of(ticketAttemptId, continuationAttemptId))
			.query(Long.class).single()).isEqualTo(2);
		assertThat(persistence.findNativeTicket(List.of(ticketCredential))).isEmpty();
		assertThat(persistence.findSignupContinuation(List.of(continuationCredential))).isEmpty();
		assertThat(inTransaction(() -> persistence.terminalizeTemporaryState(
				subject, fenceOrder, persistence.databaseNow()))).isZero();
	}

	@Test
	void refreshRotationRejectsCrossSessionOrSelfSuccessorsBeforeAnySql() {
		SessionFamily family = inTransaction(() -> insertSessionFamily(90));
		SessionFamily otherFamily = inTransaction(() -> insertSessionFamily(100));
		Instant rotationNow = family.createdAt().plusSeconds(60);

		assertThatThrownBy(() -> new RefreshRotation(
				family.refresh().id(), family.sessionId(), rotationNow,
				rotationNow.plusSeconds(7 * 24 * 60 * 60), digest("binding-active", 105),
				new NewAccessCredential(
						UUID.randomUUID(), otherFamily.sessionId(),
						digest("credential-active", 106), rotationNow,
						rotationNow.plusSeconds(900)),
				new NewRefreshCredential(
						UUID.randomUUID(), family.sessionId(),
						digest("credential-active", 107), rotationNow,
						family.absoluteExpiresAt()),
				encrypted("retry-active", 108)))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("same session");
		assertThatThrownBy(() -> new RefreshRotation(
				family.refresh().id(), family.sessionId(), rotationNow,
				rotationNow.plusSeconds(7 * 24 * 60 * 60), digest("binding-active", 109),
				new NewAccessCredential(
						UUID.randomUUID(), family.sessionId(),
						digest("credential-active", 110), rotationNow,
						rotationNow.plusSeconds(900)),
				new NewRefreshCredential(
						family.refresh().id(), family.sessionId(),
						digest("credential-active", 111), rotationNow,
						family.absoluteExpiresAt()),
				encrypted("retry-active", 112)))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("differ from its predecessor");
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_refresh_credentials
				where session_id in (:session_ids) and status = 'ACTIVE'
				""").param("session_ids", List.of(family.sessionId(), otherFamily.sessionId()))
			.query(Long.class).single()).isEqualTo(2);
	}

	@Test
	void refreshSuccessorDatabaseConstraintsRejectSelfAndCrossSessionLinks() {
		SessionFamily predecessorFamily = inTransaction(() -> insertSessionFamily(120));
		SessionFamily otherFamily = inTransaction(() -> insertSessionFamily(130));
		Instant consumedAt = predecessorFamily.createdAt().plusSeconds(60);

		assertSqlConstraintViolation(() -> jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set status = 'CONSUMED', consumed_at = :consumed_at, successor_id = id
				where id = :id
				""")
				.param("consumed_at", consumedAt.atOffset(ZoneOffset.UTC))
				.param("id", predecessorFamily.refresh().id())
				.update(), "23514", "auth_refresh_credentials_successor_not_self_check");
		assertSqlConstraintViolation(() -> jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set status = 'CONSUMED', consumed_at = :consumed_at,
				    successor_id = :successor_id
				where id = :id
				""")
				.param("consumed_at", consumedAt.atOffset(ZoneOffset.UTC))
				.param("successor_id", otherFamily.refresh().id())
				.param("id", predecessorFamily.refresh().id())
				.update(), "23503", "auth_refresh_credentials_successor_session_fk");
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_refresh_credentials
				where session_id in (:session_ids) and status = 'ACTIVE'
				""").param("session_ids",
					List.of(predecessorFamily.sessionId(), otherFamily.sessionId()))
			.query(Long.class).single()).isEqualTo(2);
	}

	@Test
	void refreshRotationIsOneWinnerLinksSuccessorAndPreservesFirstCloseReason() {
		SessionFamily family = inTransaction(() -> insertSessionFamily(140));
		assertThat(persistence.findAccessCredential(List.of(family.access().credential())))
			.isPresent();
		assertThat(persistence.findRefreshCredential(List.of(family.refresh().credential())))
			.get().extracting(value -> value.credentialStatus())
			.isEqualTo(CredentialStatus.ACTIVE);

		Instant rotationNow = family.createdAt().plusSeconds(60);
		NewAccessCredential successorAccess = new NewAccessCredential(
					UUID.randomUUID(), family.sessionId(), digest("credential-active", 143),
				rotationNow, rotationNow.plusSeconds(900));
		NewRefreshCredential successorRefresh = new NewRefreshCredential(
					UUID.randomUUID(), family.sessionId(), digest("credential-active", 144),
				rotationNow, family.absoluteExpiresAt());
		RefreshRotation rotation = new RefreshRotation(
				family.refresh().id(), family.sessionId(), rotationNow,
					rotationNow.plusSeconds(7 * 24 * 60 * 60), digest("binding-active", 145),
					successorAccess, successorRefresh, encrypted("retry-active", 146));

		assertThat(inTransaction(() -> persistence.consumeRefreshCredential(rotation))).isTrue();
		assertThat(inTransaction(() -> persistence.consumeRefreshCredential(rotation))).isFalse();
		var oldRefresh = persistence.findRefreshCredential(
				List.of(family.refresh().credential())).orElseThrow();
		assertThat(oldRefresh.credentialStatus()).isEqualTo(CredentialStatus.CONSUMED);
		assertThat(oldRefresh.successorId()).isEqualTo(successorRefresh.id());
		assertThat(persistence.findAccessCredential(List.of(family.access().credential())))
			.get().extracting(value -> value.credentialStatus())
			.isEqualTo(CredentialStatus.REVOKED);
		assertThat(persistence.findAccessCredential(List.of(successorAccess.credential())))
			.get().extracting(value -> value.credentialStatus())
			.isEqualTo(CredentialStatus.ACTIVE);

		assertThat(inTransaction(() -> persistence.revokeSession(family.sessionId(),
				AuthSessionClosedReason.CURRENT_LOGOUT, rotationNow.plusSeconds(1)))).isTrue();
		assertThat(inTransaction(() -> persistence.revokeSession(family.sessionId(),
				AuthSessionClosedReason.REFRESH_REUSE, rotationNow.plusSeconds(2)))).isFalse();
		assertThat(jdbc.sql("select closed_reason from pinpop.auth_sessions where id = :id")
			.param("id", family.sessionId()).query(String.class).single())
			.isEqualTo("CURRENT_LOGOUT");
	}

	@Test
	void nativeRefreshCannotActivateAtOrAfterTheConfirmationDeadline() {
		Instant createdAt = inTransaction(persistence::databaseNow);
		SessionFamily expired = inTransaction(
				() -> insertNativeSessionFamily(createdAt, 146));
		Instant deadline = createdAt.plusSeconds(10 * 60);

		assertThat(inTransaction(() -> persistence.consumeRefreshCredential(
				rotation(expired, deadline, 150)))).isFalse();
		assertThat(jdbc.sql("""
				select status, confirmed_at is null
				from pinpop.auth_sessions where id = :id
				""").param("id", expired.sessionId())
			.query((rows, rowNumber) -> List.of(
					rows.getString(1), rows.getBoolean(2))).single())
			.containsExactly("PENDING_CONFIRMATION", true);
		assertThat(jdbc.sql("""
				select count(*) filter (where status = 'ACTIVE'),
				       count(*) filter (where status = 'CONSUMED')
				from pinpop.auth_refresh_credentials where session_id = :session_id
				""").param("session_id", expired.sessionId())
			.query((rows, rowNumber) -> List.of(
					rows.getLong(1), rows.getLong(2))).single())
			.containsExactly(1L, 0L);

		SessionFamily timely = inTransaction(
				() -> insertNativeSessionFamily(createdAt, 160));
		Instant beforeDeadline = deadline.minusSeconds(1);
		assertThat(inTransaction(() -> persistence.consumeRefreshCredential(
				rotation(timely, beforeDeadline, 164)))).isTrue();
		assertThat(jdbc.sql("""
				select status, confirmed_at
				from pinpop.auth_sessions where id = :id
				""").param("id", timely.sessionId())
			.query((rows, rowNumber) -> List.<Object>of(
					rows.getString(1),
					rows.getObject(2, java.time.OffsetDateTime.class).toInstant())).single())
			.containsExactly("ACTIVE", beforeDeadline);
	}

	@Test
	void maintenanceDiscoversAndErasesDueConsumedRefreshEnvelopes() {
		SessionFamily family = inTransaction(() -> insertSessionFamily(170));
		Instant rotationNow = family.createdAt().plusSeconds(60);
		assertThat(inTransaction(() -> persistence.consumeRefreshCredential(
				rotation(family, rotationNow, 174)))).isTrue();

		assertThat(inTransaction(() -> persistence.eraseExpiredReversibleMaterial(
				rotationNow.plusSeconds(29), 10))).isZero();
		assertThat(jdbc.sql("""
				select sealed_response is not null, sealed_response_key_id,
				       sealed_response_nonce is not null, sealed_response_until
				from pinpop.auth_refresh_credentials where id = :id
				""").param("id", family.refresh().id())
			.query((rows, rowNumber) -> List.<Object>of(
					rows.getBoolean(1), rows.getString(2), rows.getBoolean(3),
					rows.getObject(4, java.time.OffsetDateTime.class).toInstant())).single())
			.containsExactly(true, "retry-active", true, rotationNow.plusSeconds(30));

		assertThat(inTransaction(() -> persistence.eraseExpiredReversibleMaterial(
				rotationNow.plusSeconds(30), 10))).isEqualTo(1);
		assertThat(jdbc.sql("""
				select sealed_response is null, sealed_response_key_id is null,
				       sealed_response_nonce is null, sealed_response_until is null
				from pinpop.auth_refresh_credentials where id = :id
				""").param("id", family.refresh().id())
			.query((rows, rowNumber) -> List.of(
					rows.getBoolean(1), rows.getBoolean(2),
					rows.getBoolean(3), rows.getBoolean(4))).single())
			.containsExactly(true, true, true, true);
		assertThat(inTransaction(() -> persistence.eraseExpiredReversibleMaterial(
				rotationNow.plusSeconds(60), 10))).isZero();
	}

	@Test
	void concurrentRefreshRotationCreatesExactlyOneSuccessorFamily() throws Exception {
		SessionFamily family = inTransaction(() -> insertSessionFamily(97));
		Instant rotationNow = family.createdAt().plusSeconds(60);
		RefreshRotation first = rotation(family, rotationNow, 120);
		RefreshRotation second = rotation(family, rotationNow, 130);

		List<Boolean> results = race(
				() -> inTransaction(() -> persistence.consumeRefreshCredential(first)),
				() -> inTransaction(() -> persistence.consumeRefreshCredential(second)));

		assertThat(results).containsExactlyInAnyOrder(true, false);
		assertThat(jdbc.sql("""
				select
				  count(*) filter (where status = 'ACTIVE'),
				  count(*) filter (where status = 'CONSUMED' and successor_id is not null)
				from pinpop.auth_refresh_credentials where session_id = :session_id
				""").param("session_id", family.sessionId())
			.query((rows, rowNumber) -> List.of(rows.getLong(1), rows.getLong(2))).single())
			.containsExactly(1L, 1L);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_access_credentials
				where session_id = :session_id and status = 'ACTIVE'
				""").param("session_id", family.sessionId())
			.query(Long.class).single()).isEqualTo(1);
		assertThat(inTransaction(() -> persistence.cleanConsumedRefreshCredential(
				family.refresh().id(), rotationNow.plusSeconds(31)))).isTrue();
		assertThat(inTransaction(() -> persistence.deleteTemporaryMetadata(
				rotationNow.plusSeconds(30L * 24 * 60 * 60), 10))).isEqualTo(2);
		assertThat(jdbc.sql("""
				select
				  (select count(*) from pinpop.auth_access_credentials
				    where session_id = :session_id and status = 'ACTIVE'),
				  (select count(*) from pinpop.auth_refresh_credentials
				    where session_id = :session_id and status = 'ACTIVE')
				""").param("session_id", family.sessionId())
			.query((rows, rowNumber) -> List.of(rows.getLong(1), rows.getLong(2))).single())
			.containsExactly(1L, 1L);
	}

	@Test
	void refreshCredentialLockUsesSessionFirstOrderAgainstConcurrentLogout()
			throws Exception {
		SessionFamily family = inTransaction(() -> insertSessionFamily(150));
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch sessionLocked = new CountDownLatch(1);
		CountDownLatch refreshStarted = new CountDownLatch(1);
		try {
			Future<Boolean> logout = executor.submit(() -> inTransaction(() -> {
				jdbc.sql("""
						select id from pinpop.auth_sessions where id = :id for update
						""")
					.param("id", family.sessionId())
					.query(UUID.class)
					.single();
				sessionLocked.countDown();
				await(refreshStarted, "refresh lock did not start");
				jdbc.sql("select pg_sleep(0.25)")
					.query((rows, rowNumber) -> true)
					.single();
				return persistence.revokeSession(
						family.sessionId(), AuthSessionClosedReason.CURRENT_LOGOUT,
						family.createdAt().plusSeconds(60));
			}));
			Future<CredentialStatus> refresh = executor.submit(() -> {
				await(sessionLocked, "logout did not lock the session");
				refreshStarted.countDown();
				return inTransaction(() -> persistence
					.lockRefreshCredential(family.refresh().id())
					.orElseThrow()
					.credentialStatus());
			});

			assertThat(logout.get(10, TimeUnit.SECONDS)).isTrue();
			assertThat(refresh.get(10, TimeUnit.SECONDS)).isEqualTo(CredentialStatus.REVOKED);
		}
		finally {
			executor.shutdownNow();
		}
	}

	@Test
	void withdrawalIdentityIsResolvedFromAuthenticatedUserAndRecheckedUnderLocks() {
		Member member = inTransaction(() -> insertMember(persistence.databaseNow(), 160));
		var snapshot = persistence.findWithdrawalIdentity(member.userId())
			.orElseThrow();
		assertThat(snapshot.accountStatus()).isEqualTo(AuthAccountStatus.ACTIVE);
		assertThat(snapshot.subjectLookup()).isEqualTo(member.lookup());
		assertThat(snapshot.encryptedSubject()).isEqualTo(encrypted("pii-active", 162));

		var locked = inTransaction(() -> {
			var candidate = persistence.findWithdrawalIdentity(member.userId())
				.orElseThrow();
			persistence.acquireSubjectLock(candidate.subjectLookup());
			return persistence.findWithdrawalIdentityForUpdate(member.userId()).orElseThrow();
		});
		assertThat(locked).isEqualTo(snapshot);
		assertThat(persistence.findWithdrawalIdentity(UUID.randomUUID())).isEmpty();
	}

	@Test
	void withdrawalAndUnlinkUseDatabaseOrderingIdempotencyAndRetentionShapes() {
		Member member = inTransaction(() -> insertMember(persistence.databaseNow(), 100));
		Instant now = inTransaction(persistence::databaseNow);
		UUID tombstoneId = UUID.randomUUID();
		inTransaction(() -> {
			persistence.insertWithdrawalTombstone(new NewWithdrawalTombstone(
					tombstoneId, member.lookup(), encrypted("pii-active", 103), now));
			return null;
		});
		assertThat(persistence.hasActiveWithdrawal(member.lookup())).isTrue();
		var claim = inTransaction(() -> {
			var candidate = persistence.findDueWithdrawalCandidate().orElseThrow();
			persistence.acquireSubjectLock(candidate.subjectLookup());
			return persistence.claimWithdrawal(candidate, UUID.randomUUID()).orElseThrow();
		});
		assertThat(claim.encryptedSubject()).isEqualTo(encrypted("pii-active", 103));
		assertThat(inTransaction(() -> completeWithdrawal(
				claim, WithdrawalOutcome.PROCESSED, null))).isTrue();
		assertThat(persistence.hasActiveWithdrawal(member.lookup())).isFalse();
		assertThat(jdbc.sql("""
				select withdrawal_started_at from pinpop.auth_withdrawal_tombstones where id = :id
				""").param("id", tombstoneId)
			.query((rows, rowNumber) -> rows.getObject(1, java.time.OffsetDateTime.class).toInstant())
			.single()).isEqualTo(now);
		assertThatThrownBy(() -> completeWithdrawal(
				claim, WithdrawalOutcome.RETRY, null)).isInstanceOf(IllegalArgumentException.class);

		long fenceOrder = inTransaction(persistence::nextSecurityOrder);
		UUID eventId = UUID.randomUUID();
		NewUnlinkFence fence = new NewUnlinkFence(
				eventId, Source.WEBHOOK, Referrer.ACCOUNT_DELETE, member.lookup(),
				fenceOrder, now.minusSeconds(1), now, false);
		assertThat(persistence.hasRetainedReceiptInvariant()).isFalse();
		assertThat(inTransaction(() -> persistence.insertUnlinkFence(fence))).isTrue();
		assertThat(persistence.hasRetainedReceiptInvariant()).isTrue();
		assertThat(inTransaction(() -> persistence.insertUnlinkFence(fence))).isFalse();
		assertThat(inTransaction(() -> persistence.markReceiptProcessing(eventId))).isTrue();
		assertThat(persistence.hasRetainedReceiptInvariant()).isTrue();
		assertThat(inTransaction(() -> persistence.completeReceipt(eventId, now))).isTrue();
		assertThat(persistence.hasRetainedReceiptInvariant()).isFalse();
		assertThat(persistence.findReceiptForUpdate(eventId).orElseThrow().status())
			.isEqualTo(ReceiptStatus.PROCESSED);
		assertThat(persistence.maxActiveFenceOrder(member.lookup(), now)).isEqualTo(fenceOrder);
		assertThat(inTransaction(() -> persistence.cleanExpiredUnlinkFences(
				now.plusSeconds(15 * 60), 10))).isEqualTo(1);
		var cleanedReceipt = persistence.findReceiptForUpdate(eventId).orElseThrow();
		assertThat(cleanedReceipt.status()).isEqualTo(ReceiptStatus.PROCESSED);
		assertThat(cleanedReceipt.subjectLookup()).isNull();
		assertThat(cleanedReceipt.fenceOrder()).isNull();
		assertThat(cleanedReceipt.fenceExpiresAt()).isNull();
		assertThat(cleanedReceipt.processedAt()).isNotNull();
		assertThat(persistence.classifyReceiptTime(now.plusSeconds(60)))
			.isEqualTo(ReceiptTimeClass.FUTURE_RETRY);
		assertThat(persistence.classifyReceiptTime(now.minusSeconds(31L * 24 * 60 * 60)))
			.isEqualTo(ReceiptTimeClass.STALE);
		assertThat(inTransaction(() -> persistence.deleteTemporaryMetadata(
				persistence.databaseNow().plusSeconds(25L * 60 * 60), 10))).isEqualTo(1);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_withdrawal_tombstones where id = :id
				""").param("id", tombstoneId).query(Long.class).single()).isZero();
		assertThat(persistence.findReceiptForUpdate(eventId)).isPresent();
	}

	@Test
	void withdrawalOutcomeUsesFreshDbTimeAndEnforcesTheAnchoredDayThirtyBoundary() {
		Instant startedAt = inTransaction(persistence::databaseNow);
		UUID tombstoneId = UUID.randomUUID();
		SubjectLookup subject = lookup(107);
		inTransaction(() -> {
			persistence.insertWithdrawalTombstone(new NewWithdrawalTombstone(
					tombstoneId, subject, encrypted("pii-active", 108), startedAt));
			return null;
		});
		var claim = inTransaction(() -> {
			var candidate = persistence.findDueWithdrawalCandidate().orElseThrow();
			persistence.acquireSubjectLock(candidate.subjectLookup());
			return persistence.claimWithdrawal(candidate, UUID.randomUUID()).orElseThrow();
		});
		assertThat(claim.encryptedSubject()).isEqualTo(encrypted("pii-active", 108));
		assertThat(inTransaction(() -> completeWithdrawal(
				claim, WithdrawalOutcome.TERMINAL, FailureReason.PROVIDER_UNEXPECTED)))
			.isFalse();
		assertThat(inTransaction(() -> completeWithdrawal(
				claim, WithdrawalOutcome.RETRY, FailureReason.PROVIDER_UNAVAILABLE)))
			.isTrue();
		assertThat(inTransaction(() -> completeWithdrawal(
				claim, WithdrawalOutcome.RETRY, FailureReason.PROVIDER_UNAVAILABLE)))
			.isFalse();
		assertThat(jdbc.sql("""
				select withdrawal_started_at, attempt_count, next_attempt_at
				from pinpop.auth_withdrawal_tombstones where id = :id
				""").param("id", tombstoneId)
			.query((rows, rowNumber) -> List.of(
					rows.getObject(1, java.time.OffsetDateTime.class).toInstant(),
					rows.getInt(2),
					rows.getObject(3, java.time.OffsetDateTime.class).toInstant()))
			.single()).containsExactly(startedAt, 1, startedAt.plusSeconds(24 * 60 * 60));

		resetBusinessState();
		Instant oldStartedAt = inTransaction(persistence::databaseNow)
			.minusSeconds(31L * 24 * 60 * 60);
		UUID terminalId = UUID.randomUUID();
		inTransaction(() -> {
			persistence.insertWithdrawalTombstone(new NewWithdrawalTombstone(
					terminalId, lookup(109), encrypted("pii-active", 110), oldStartedAt));
			return null;
		});
		var terminalClaim = inTransaction(() -> {
			var candidate = persistence.findDueWithdrawalCandidate().orElseThrow();
			persistence.acquireSubjectLock(candidate.subjectLookup());
			return persistence.claimWithdrawal(candidate, UUID.randomUUID()).orElseThrow();
		});
		assertThat(terminalClaim.encryptedSubject())
			.isEqualTo(encrypted("pii-active", 110));
		assertThat(inTransaction(() -> completeWithdrawal(
				terminalClaim, WithdrawalOutcome.RETRY, FailureReason.PROVIDER_UNAVAILABLE)))
			.isFalse();
		assertThat(inTransaction(() -> completeWithdrawal(
				terminalClaim, WithdrawalOutcome.TERMINAL, FailureReason.PROVIDER_UNEXPECTED)))
			.isTrue();
		assertThat(jdbc.sql("""
				select withdrawal_started_at, status, last_failure_reason,
				       provider is null, subject_lookup_hmac is null,
				       subject_lookup_key_id is null, subject_ciphertext is null,
				       subject_key_id is null, subject_nonce is null,
				       next_attempt_at is null, claim_token is null,
				       claim_started_at is null, claim_lease_expires_at is null,
				       terminal_at is not null
				from pinpop.auth_withdrawal_tombstones where id = :id
				""").param("id", terminalId)
			.query((rows, rowNumber) -> List.of(
					rows.getObject(1, java.time.OffsetDateTime.class).toInstant(),
					rows.getString(2), rows.getString(3), rows.getBoolean(4),
					rows.getBoolean(5), rows.getBoolean(6), rows.getBoolean(7),
					rows.getBoolean(8), rows.getBoolean(9), rows.getBoolean(10),
					rows.getBoolean(11), rows.getBoolean(12), rows.getBoolean(13),
					rows.getBoolean(14)))
			.single()).containsExactly(oldStartedAt, "TERMINAL", "PROVIDER_UNEXPECTED",
					true, true, true, true, true, true, true, true, true, true, true);
		assertThat(inTransaction(() -> persistence.deleteTemporaryMetadata(
				persistence.databaseNow().plusSeconds(25L * 60 * 60), 10))).isEqualTo(1);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_withdrawal_tombstones where id = :id
				""").param("id", terminalId).query(Long.class).single()).isZero();
	}

	@Test
	void withdrawalEscalatesOnlyAfterTheDaySevenRetryFails() {
		Instant startedAt = inTransaction(persistence::databaseNow)
			.minusSeconds(8L * 24 * 60 * 60);
		UUID tombstoneId = UUID.randomUUID();
		inTransaction(() -> {
			persistence.insertWithdrawalTombstone(new NewWithdrawalTombstone(
					tombstoneId, lookup(111), encrypted("pii-active", 112), startedAt));
			return null;
		});

		for (int attempt = 1; attempt <= 3; attempt++) {
			var claim = inTransaction(() -> {
				var candidate = persistence.findDueWithdrawalCandidate().orElseThrow();
				persistence.acquireSubjectLock(candidate.subjectLookup());
				return persistence.claimWithdrawal(candidate, UUID.randomUUID()).orElseThrow();
			});
			assertThat(claim.encryptedSubject()).isEqualTo(encrypted("pii-active", 112));
			assertThat(inTransaction(() -> completeWithdrawal(
					claim, WithdrawalOutcome.RETRY, FailureReason.PROVIDER_UNAVAILABLE)))
				.isTrue();
			assertThat(jdbc.sql("""
					select attempt_count from pinpop.auth_withdrawal_tombstones where id = :id
					""").param("id", tombstoneId).query(Integer.class).single())
				.isEqualTo(attempt);
			assertThat(jdbc.sql("""
					select day_7_escalated_at is null
					from pinpop.auth_withdrawal_tombstones where id = :id
					""").param("id", tombstoneId).query(Boolean.class).single()).isTrue();
		}
		assertThat(jdbc.sql("""
				select next_attempt_at from pinpop.auth_withdrawal_tombstones where id = :id
				""").param("id", tombstoneId)
			.query((rows, rowNumber) -> rows.getObject(
					1, java.time.OffsetDateTime.class).toInstant()).single())
			.isEqualTo(startedAt.plusSeconds(7L * 24 * 60 * 60));

		var daySevenClaim = inTransaction(() -> {
			var candidate = persistence.findDueWithdrawalCandidate().orElseThrow();
			persistence.acquireSubjectLock(candidate.subjectLookup());
			return persistence.claimWithdrawal(candidate, UUID.randomUUID()).orElseThrow();
		});
		assertThat(daySevenClaim.encryptedSubject())
			.isEqualTo(encrypted("pii-active", 112));
		assertThat(inTransaction(() -> completeWithdrawal(
				daySevenClaim, WithdrawalOutcome.RETRY,
				FailureReason.PROVIDER_UNAVAILABLE))).isTrue();
		assertThat(jdbc.sql("""
				select attempt_count, day_7_escalated_at is not null,
				       next_attempt_at
				from pinpop.auth_withdrawal_tombstones where id = :id
				""").param("id", tombstoneId)
			.query((rows, rowNumber) -> List.of(
					rows.getInt(1), rows.getBoolean(2),
					rows.getObject(3, java.time.OffsetDateTime.class).toInstant()))
			.single()).containsExactly(
					4, true, startedAt.plusSeconds(14L * 24 * 60 * 60));
	}

	@Test
	void expiredSessionMaintenanceUsesAbsolutePrecedenceAndRevokesCredentials() {
		SessionFamily family = inTransaction(() -> insertSessionFamily(110));
		Instant createdAt = family.createdAt().minusSeconds(31L * 24 * 60 * 60);
		Instant absolute = createdAt.plusSeconds(30L * 24 * 60 * 60);
		jdbc.sql("""
				update pinpop.auth_sessions
				set created_at = :created_at, confirmed_at = :created_at,
				    last_refreshed_at = :created_at,
				    idle_expires_at = :idle, absolute_expires_at = :absolute
				where id = :id
				""")
			.param("created_at", createdAt.atOffset(ZoneOffset.UTC))
			.param("idle", createdAt.plusSeconds(7L * 24 * 60 * 60)
					.atOffset(ZoneOffset.UTC))
			.param("absolute", absolute.atOffset(ZoneOffset.UTC))
			.param("id", family.sessionId())
			.update();
		assertThat(inTransaction(() -> persistence.revokeExpiredSession(new ExpiredSession(
				family.sessionId(), AuthSessionClosedReason.IDLE_EXPIRED,
				persistence.databaseNow())))).isFalse();

		assertThat(inTransaction(() -> {
			var expired = persistence.lockNextExpiredActiveSession().orElseThrow();
			assertThat(expired.reason()).isEqualTo(AuthSessionClosedReason.ABSOLUTE_EXPIRED);
			return persistence.revokeExpiredSession(expired);
		})).isTrue();
		assertThat(persistence.findAccessCredential(List.of(family.access().credential())))
			.get().extracting(value -> value.credentialStatus())
			.isEqualTo(CredentialStatus.REVOKED);
		assertThat(persistence.findRefreshCredential(List.of(family.refresh().credential())))
			.get().extracting(value -> value.credentialStatus())
			.isEqualTo(CredentialStatus.REVOKED);
	}

	@Test
	void nativeConfirmationTimeoutRevokesOnlyDuePendingFamily() {
		Instant dbNow = inTransaction(persistence::databaseNow);
		Instant createdAt = dbNow.minusSeconds(10 * 60 + 1);
		Member member = inTransaction(() -> insertMember(createdAt, 140));
		UUID sessionId = UUID.randomUUID();
		NewAccessCredential access = new NewAccessCredential(
				UUID.randomUUID(), sessionId, digest("credential-active", 143),
				createdAt, createdAt.plusSeconds(15 * 60));
		NewRefreshCredential refresh = new NewRefreshCredential(
				UUID.randomUUID(), sessionId, digest("credential-active", 144),
				createdAt, createdAt.plusSeconds(30L * 24 * 60 * 60));
		inTransaction(() -> {
			persistence.insertSession(new NewSession(
					sessionId, member.userId(), UUID.randomUUID(), AuthChannel.NATIVE,
					AuthSessionStatus.PENDING_CONFIRMATION, null, createdAt, null,
					createdAt.plusSeconds(7L * 24 * 60 * 60),
					createdAt.plusSeconds(30L * 24 * 60 * 60)));
			persistence.insertAccessCredential(access);
			persistence.insertRefreshCredential(refresh);
			return null;
		});

		assertThat(inTransaction(() -> {
			var due = persistence.lockNextUnconfirmedNativeSession().orElseThrow();
			assertThat(due.reason())
				.isEqualTo(AuthSessionClosedReason.NATIVE_CONFIRMATION_TIMEOUT);
			return persistence.revokeExpiredSession(due);
		})).isTrue();
		assertThat(inTransaction(persistence::lockNextUnconfirmedNativeSession)).isEmpty();
		assertThat(jdbc.sql("""
				select status || ',' || closed_reason from pinpop.auth_sessions where id = :id
				""").param("id", sessionId).query(String.class).single())
			.isEqualTo("REVOKED,NATIVE_CONFIRMATION_TIMEOUT");
		assertThat(persistence.findAccessCredential(List.of(access.credential())))
			.get().extracting(value -> value.credentialStatus())
			.isEqualTo(CredentialStatus.REVOKED);
		assertThat(persistence.findRefreshCredential(List.of(refresh.credential())))
			.get().extracting(value -> value.credentialStatus())
			.isEqualTo(CredentialStatus.REVOKED);
	}

	@Test
	void concurrentNativeConfirmationsConvergeOnTheSameActiveSession() throws Exception {
		Instant createdAt = inTransaction(persistence::databaseNow);
		SessionFamily family = inTransaction(() -> insertNativeSessionFamily(createdAt, 150));

		List<Boolean> results = race(
				() -> inTransaction(() -> confirmOrObserveActive(family.sessionId())),
				() -> inTransaction(() -> confirmOrObserveActive(family.sessionId())));

		assertThat(results).containsExactlyInAnyOrder(true, true);
		assertThat(jdbc.sql("""
				select status || ',' || (confirmed_at is not null)::text
				from pinpop.auth_sessions where id = :id
				""").param("id", family.sessionId()).query(String.class).single())
			.isEqualTo("ACTIVE,true");
	}

	@Test
	void lateNativeConfirmationRevokesThePendingFamilyAtTheDatabaseDeadline() {
		Instant databaseNow = inTransaction(persistence::databaseNow);
		Instant createdAt = databaseNow.minusSeconds(10 * 60);
		SessionFamily family = inTransaction(() -> insertNativeSessionFamily(createdAt, 155));

		assertThat(inTransaction(() -> {
			Instant now = persistence.databaseNow();
			assertThat(persistence.confirmNativeSession(family.sessionId(), now)).isFalse();
			assertThat(persistence.isNativeSessionActive(family.sessionId())).isFalse();
			return persistence.revokeExpiredPendingNativeSession(family.sessionId(), now);
		})).isTrue();
		assertThat(jdbc.sql("""
				select status || ',' || closed_reason from pinpop.auth_sessions where id = :id
				""").param("id", family.sessionId()).query(String.class).single())
			.isEqualTo("REVOKED,NATIVE_CONFIRMATION_TIMEOUT");
		assertThat(persistence.findAccessCredential(List.of(family.access().credential())))
			.get().extracting(value -> value.credentialStatus())
			.isEqualTo(CredentialStatus.REVOKED);
		assertThat(persistence.findRefreshCredential(List.of(family.refresh().credential())))
			.get().extracting(value -> value.credentialStatus())
			.isEqualTo(CredentialStatus.REVOKED);
	}

	@Test
	void pendingNativeRefreshProjectsTheExactConfirmationDeadline() {
		Instant databaseNow = inTransaction(persistence::databaseNow);
		Instant createdAt = databaseNow.minusSeconds(10 * 60);
		SessionFamily family = inTransaction(() -> insertNativeSessionFamily(createdAt, 160));

		var refresh = persistence.findRefreshCredential(
				List.of(family.refresh().credential())).orElseThrow();

		assertThat(refresh.sessionStatus()).isEqualTo(AuthSessionStatus.PENDING_CONFIRMATION);
		assertThat(refresh.confirmationExpiresAt()).isEqualTo(databaseNow);
		assertThat(inTransaction(() -> persistence.revokeSession(family.sessionId(),
				AuthSessionClosedReason.NATIVE_CONFIRMATION_TIMEOUT, databaseNow))).isTrue();
		assertThat(jdbc.sql("""
				select status || ',' || closed_reason from pinpop.auth_sessions where id = :id
				""").param("id", family.sessionId()).query(String.class).single())
			.isEqualTo("REVOKED,NATIVE_CONFIRMATION_TIMEOUT");
	}

	@Test
	void nativeTicketCreationUsesCapturedDbNowAndRejectsAtOrAfterAttemptExpiry() {
		byte[] state = bytes(32, 210);
		var attempt = inTransaction(() -> {
			assertThat(persistence.reserveLoginAttempt(
					nativeAttempt(UUID.randomUUID(), state), 10_000, 3))
				.isEqualTo(AttemptReservation.CREATED);
			return persistence.claimNativeLoginAttempt(state).orElseThrow();
		});
		SubjectLookup subject = lookup(211);

		for (Instant expired : List.of(
				attempt.expiresAt(), attempt.expiresAt().plusSeconds(1))) {
			assertThatThrownBy(() -> inTransaction(() -> {
				persistence.insertNativeTicket(new NewNativeTicket(
						UUID.randomUUID(), attempt.id(), digest("credential-active", 212),
						attempt.nativeTicketChallenge(), subject, encrypted("pii-active", 213),
						profile("pii-active", 214), expired));
				return null;
			})).isInstanceOf(IllegalStateException.class)
				.hasMessage("Native ticket origin does not match the claimed Native attempt");
		}
		assertThat(jdbc.sql(
				"select count(*) from pinpop.auth_native_tickets where attempt_id = :id")
			.param("id", attempt.id()).query(Long.class).single()).isZero();
		jdbc.sql("""
				update pinpop.auth_login_attempts
				set created_at = statement_timestamp() - interval '10 minutes',
				    expires_at = statement_timestamp()
				where id = :id
				""")
			.param("id", attempt.id()).update();
		UUID capturedClockTicketId = UUID.randomUUID();
		inTransaction(() -> {
			persistence.insertNativeTicket(new NewNativeTicket(
					capturedClockTicketId, attempt.id(), digest("credential-active", 218),
					attempt.nativeTicketChallenge(), subject, encrypted("pii-active", 219),
					profile("pii-active", 220), attempt.expiresAt().minusSeconds(600)));
			return null;
		});
		assertThat(jdbc.sql("select count(*) from pinpop.auth_native_tickets where id = :id")
			.param("id", capturedClockTicketId).query(Long.class).single()).isEqualTo(1L);
		jdbc.sql("delete from pinpop.auth_native_tickets where id = :id")
			.param("id", capturedClockTicketId).update();

		UUID ticketId = UUID.randomUUID();
		Instant beforeExpiry = persistence.databaseNow();
		jdbc.sql("""
				update pinpop.auth_login_attempts
				set created_at = cast(:expiry as timestamptz) - interval '10 minutes',
				    expires_at = cast(:expiry as timestamptz)
				where id = :id
				""")
			.param("expiry", java.sql.Timestamp.from(attempt.expiresAt()))
			.param("id", attempt.id()).update();
		inTransaction(() -> {
			persistence.insertNativeTicket(new NewNativeTicket(
					ticketId, attempt.id(), digest("credential-active", 215),
					attempt.nativeTicketChallenge(), subject, encrypted("pii-active", 216),
					profile("pii-active", 217), beforeExpiry));
			return null;
		});
		assertThat(jdbc.sql("select count(*) from pinpop.auth_native_tickets where id = :id")
			.param("id", ticketId).query(Long.class).single()).isEqualTo(1L);
	}

	@Test
	void signupContinuationCreationUsesCapturedDbNowAndRejectsAtOrAfterAttemptExpiry() {
		byte[] state = bytes(32, 220);
		var attempt = inTransaction(() -> {
			assertThat(persistence.reserveLoginAttempt(
					nativeAttempt(UUID.randomUUID(), state), 10_000, 3))
				.isEqualTo(AttemptReservation.CREATED);
			return persistence.claimNativeLoginAttempt(state).orElseThrow();
		});
		SubjectLookup subject = lookup(221);

		for (Instant expired : List.of(
				attempt.expiresAt(), attempt.expiresAt().plusSeconds(1))) {
			assertThatThrownBy(() -> persistence.insertSignupContinuation(continuation(
					attempt, attempt.securityOrder(), AuthChannel.NATIVE, "map",
					attempt.nativeTicketChallenge(), subject, expired, 222)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("Signup continuation origin does not match the claimed login attempt");
		}
		assertThat(jdbc.sql(
				"select count(*) from pinpop.auth_signup_continuations where attempt_id = :id")
			.param("id", attempt.id()).query(Long.class).single()).isZero();
		jdbc.sql("""
				update pinpop.auth_login_attempts
				set created_at = statement_timestamp() - interval '10 minutes',
				    expires_at = statement_timestamp()
				where id = :id
				""")
			.param("id", attempt.id()).update();
		NewSignupContinuation capturedClock = continuation(
				attempt, attempt.securityOrder(), AuthChannel.NATIVE, "map",
				attempt.nativeTicketChallenge(), subject,
				attempt.expiresAt().minusSeconds(600), 224);
		persistence.insertSignupContinuation(capturedClock);
		assertThat(jdbc.sql(
				"select count(*) from pinpop.auth_signup_continuations where id = :id")
			.param("id", capturedClock.id()).query(Long.class).single()).isEqualTo(1L);
		jdbc.sql("delete from pinpop.auth_signup_continuations where id = :id")
			.param("id", capturedClock.id()).update();

		jdbc.sql("""
				update pinpop.auth_login_attempts
				set created_at = cast(:expiry as timestamptz) - interval '10 minutes',
				    expires_at = cast(:expiry as timestamptz)
				where id = :id
				""")
			.param("expiry", java.sql.Timestamp.from(attempt.expiresAt()))
			.param("id", attempt.id()).update();
		NewSignupContinuation valid = continuation(
			attempt, attempt.securityOrder(), AuthChannel.NATIVE, "map",
			attempt.nativeTicketChallenge(), subject,
				persistence.databaseNow(), 225);
		persistence.insertSignupContinuation(valid);
		assertThat(jdbc.sql(
				"select count(*) from pinpop.auth_signup_continuations where id = :id")
			.param("id", valid.id()).query(Long.class).single()).isEqualTo(1L);
	}

	@Test
	void temporaryMetadataCleanupSkipsSuccessorsStillReferencedByALockedPredecessor()
			throws Exception {
		SessionFamily family = inTransaction(() -> insertSessionFamily(600));
		Instant rotationNow = family.createdAt().plusSeconds(60);
		RefreshRotation link = rotation(family, rotationNow, 700);
		assertThat(inTransaction(() -> persistence.consumeRefreshCredential(link))).isTrue();
		UUID predecessorId = family.refresh().id();
		UUID successorId = jdbc.sql(
				"select successor_id from pinpop.auth_refresh_credentials where id = :id")
			.param("id", predecessorId).query(UUID.class).single();
		assertThat(successorId).isNotNull();

		// Both rows are due for the 30-day metadata delete.
		jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set status = 'CONSUMED', consumed_at = :consumed
				where id in (:predecessor, :successor)
				""")
			.param("consumed", java.sql.Timestamp.from(rotationNow))
			.param("predecessor", predecessorId)
			.param("successor", successorId)
			.update();
		SessionFamily unrelated = inTransaction(() -> insertSessionFamily(800));
		jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set status = 'CONSUMED', consumed_at = :consumed
				where id = :id
				""")
			.param("consumed", java.sql.Timestamp.from(rotationNow))
			.param("id", unrelated.refresh().id())
			.update();
		Instant deadline = rotationNow.plusSeconds(31L * 24 * 60 * 60);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch predecessorLocked = new CountDownLatch(1);
		CountDownLatch cleanupDone = new CountDownLatch(1);
		try {
			Future<Boolean> holder = executor.submit(() -> inTransaction(() -> {
				jdbc.sql("""
						select id from pinpop.auth_refresh_credentials
						where id = :id for update
						""")
					.param("id", predecessorId).query(UUID.class).single();
				predecessorLocked.countDown();
				await(cleanupDone, "cleanup did not finish while the predecessor was locked");
				return true;
			}));
			Future<Integer> cleanup = executor.submit(() -> {
				await(predecessorLocked, "predecessor was never locked");
				try {
					return inTransaction(() -> persistence.deleteTemporaryMetadata(deadline, 50));
				}
				finally {
					cleanupDone.countDown();
				}
			});

			assertThat(cleanup.get(20, TimeUnit.SECONDS)).isPositive();
			assertThat(holder.get(20, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			executor.shutdownNow();
		}

		// The still-referenced successor survived; no FK violation aborted the batch.
		assertThat(jdbc.sql(
				"select count(*) from pinpop.auth_refresh_credentials where id = :id")
			.param("id", successorId).query(Long.class).single()).isEqualTo(1L);
		assertThat(jdbc.sql(
				"select count(*) from pinpop.auth_refresh_credentials where id = :id")
			.param("id", unrelated.refresh().id()).query(Long.class).single()).isZero();

		// With the lock released the chain converges predecessor first, then successor.
		inTransaction(() -> persistence.deleteTemporaryMetadata(deadline, 50));
		inTransaction(() -> persistence.deleteTemporaryMetadata(deadline, 50));
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_refresh_credentials
				where id in (:predecessor, :successor)
				""")
			.param("predecessor", predecessorId)
			.param("successor", successorId)
			.query(Long.class).single()).isZero();
	}


	private static UUID insertRawNativeAttempt(String status, byte[] challenge, int seed) {
		UUID id = UUID.randomUUID();
		Instant createdAt = persistence.databaseNow();
		jdbc.sql("""
				insert into pinpop.auth_login_attempts (
				  id, state_digest, channel, return_target, status,
				  pkce_ciphertext, pkce_key_id, pkce_nonce,
				  native_ticket_challenge, created_at, expires_at
				) values (
				  :id, :state_digest, 'native', 'map', :status,
				  :pkce_ciphertext, 'attempt-active', :pkce_nonce,
				  :native_ticket_challenge, :created_at, :expires_at
				)
				""")
				.param("id", id)
				.param("state_digest", bytes(32, seed))
				.param("status", status)
				.param("pkce_ciphertext", bytes(16, seed + 1))
				.param("pkce_nonce", bytes(12, seed + 2))
				.param("native_ticket_challenge", challenge)
				.param("created_at", createdAt.atOffset(ZoneOffset.UTC))
				.param("expires_at", createdAt.plusSeconds(600).atOffset(ZoneOffset.UTC))
				.update();
		return id;
	}

	private static UUID insertRawSession(UUID userId, String clientKind, String status,
			Instant confirmedAt, int seed) {
		UUID id = UUID.randomUUID();
		Instant createdAt = persistence.databaseNow();
		boolean web = "WEB".equals(clientKind);
		boolean revoked = "REVOKED".equals(status);
		jdbc.sql("""
				insert into pinpop.auth_sessions (
				  id, user_id, family_id, client_kind, status, csrf_hmac, csrf_key_id,
				  created_at, confirmed_at, last_refreshed_at,
				  idle_expires_at, absolute_expires_at, revoked_at, closed_reason
				) values (
				  :id, :user_id, :family_id, :client_kind, :status, :csrf_hmac, :csrf_key_id,
				  :created_at, :confirmed_at, :last_refreshed_at,
				  :idle_expires_at, :absolute_expires_at, :revoked_at, :closed_reason
				)
				""")
				.param("id", id)
				.param("user_id", userId)
				.param("family_id", UUID.randomUUID())
				.param("client_kind", clientKind)
				.param("status", status)
				.param("csrf_hmac", web ? bytes(32, seed) : null)
				.param("csrf_key_id", web ? "binding-active" : null)
				.param("created_at", createdAt.atOffset(ZoneOffset.UTC))
				.param("confirmed_at",
						confirmedAt == null ? null : confirmedAt.atOffset(ZoneOffset.UTC))
				.param("last_refreshed_at", createdAt.atOffset(ZoneOffset.UTC))
				.param("idle_expires_at",
						createdAt.plusSeconds(7L * 24 * 60 * 60).atOffset(ZoneOffset.UTC))
				.param("absolute_expires_at",
						createdAt.plusSeconds(30L * 24 * 60 * 60).atOffset(ZoneOffset.UTC))
				.param("revoked_at", revoked ? createdAt.atOffset(ZoneOffset.UTC) : null)
				.param("closed_reason", revoked ? "CURRENT_LOGOUT" : null)
				.update();
		return id;
	}

	private static void assertSqlConstraintViolation(
			Runnable action, String sqlState, String constraintName) {
		Throwable failure = catchThrowable(action::run);
		assertThat(failure).isNotNull();
		Throwable root = failure;
		while (root.getCause() != null) {
			root = root.getCause();
		}
		assertThat(root).isInstanceOf(SQLException.class);
		SQLException sqlFailure = (SQLException) root;
		assertThat(sqlFailure.getSQLState()).isEqualTo(sqlState);
		assertThat(sqlFailure.getMessage()).contains(constraintName);
	}

	private static Member insertMember(Instant now, int seed) {
		UUID userId = UUID.randomUUID();
		UUID identityId = UUID.randomUUID();
		UUID profileId = UUID.randomUUID();
		SubjectLookup lookup = lookup(seed);
		persistence.insertUser(new NewUser(userId, now));
		persistence.insertProfile(new NewProfile(
				profileId, userId, profile("pii-active", seed + 1), now));
		persistence.insertIdentity(new NewIdentity(identityId, userId, lookup,
				encrypted("pii-active", seed + 2), now));
		persistence.insertPolicyAcceptance(UUID.randomUUID(), userId,
				PolicyEvidence.direct("terms-v1", "privacy-v1"), now);
		return new Member(userId, identityId, profileId, lookup);
	}

	private static SessionFamily insertSessionFamily(int seed) {
		Instant now = persistence.databaseNow();
		Member member = insertMember(now, seed);
		UUID sessionId = UUID.randomUUID();
		Instant absolute = now.plusSeconds(30L * 24 * 60 * 60);
		persistence.insertSession(new NewSession(
				sessionId, member.userId(), UUID.randomUUID(), AuthChannel.WEB,
				AuthSessionStatus.ACTIVE, digest("binding-active", seed + 1), now, now,
				now.plusSeconds(7L * 24 * 60 * 60), absolute));
		NewAccessCredential access = new NewAccessCredential(
				UUID.randomUUID(), sessionId, digest("credential-active", seed + 2),
				now, now.plusSeconds(900));
		NewRefreshCredential refresh = new NewRefreshCredential(
				UUID.randomUUID(), sessionId, digest("credential-active", seed + 3),
				now, absolute);
		persistence.insertAccessCredential(access);
		persistence.insertRefreshCredential(refresh);
		return new SessionFamily(sessionId, now, absolute, access, refresh);
	}

	private static SessionFamily insertNativeSessionFamily(Instant createdAt, int seed) {
		Member member = insertMember(createdAt, seed);
		UUID sessionId = UUID.randomUUID();
		Instant absolute = createdAt.plusSeconds(30L * 24 * 60 * 60);
		persistence.insertSession(new NewSession(
				sessionId, member.userId(), UUID.randomUUID(), AuthChannel.NATIVE,
				AuthSessionStatus.PENDING_CONFIRMATION, null, createdAt, null,
				createdAt.plusSeconds(7L * 24 * 60 * 60), absolute));
		NewAccessCredential access = new NewAccessCredential(
				UUID.randomUUID(), sessionId, digest("credential-active", seed + 2),
				createdAt, createdAt.plusSeconds(900));
		NewRefreshCredential refresh = new NewRefreshCredential(
				UUID.randomUUID(), sessionId, digest("credential-active", seed + 3),
				createdAt, absolute);
		persistence.insertAccessCredential(access);
		persistence.insertRefreshCredential(refresh);
		return new SessionFamily(sessionId, createdAt, absolute, access, refresh);
	}

	private static RefreshRotation rotation(SessionFamily family, Instant rotationNow, int seed) {
		return new RefreshRotation(
				family.refresh().id(), family.sessionId(), rotationNow,
				rotationNow.plusSeconds(7 * 24 * 60 * 60), digest("binding-active", seed),
				new NewAccessCredential(
						UUID.randomUUID(), family.sessionId(),
						digest("credential-active", seed + 1),
						rotationNow, rotationNow.plusSeconds(900)),
				new NewRefreshCredential(
						UUID.randomUUID(), family.sessionId(),
						digest("credential-active", seed + 2),
						rotationNow, family.absoluteExpiresAt()),
				encrypted("retry-active", seed + 3));
	}

	private static UUID rekeyOneIdentity(int seed) {
		var holder = persistence.lockNextIdentityForRekey("pii-active").orElseThrow();
		if (!persistence.replaceIdentityCiphertext(holder, encrypted("pii-active", seed))) {
			throw new IllegalStateException("locked PII identity lost its current value");
		}
		return holder.id();
	}

	private static boolean completeWithdrawal(WithdrawalClaim claim,
			WithdrawalOutcome outcome, FailureReason failureReason) {
		Instant completionNow = persistence.databaseNow();
		return persistence.completeWithdrawal(claim, outcome, failureReason, completionNow);
	}

	private static NewLoginAttempt webAttempt(byte[] state, KeyedDigest rate) {
		return new NewLoginAttempt(UUID.randomUUID(), state, AuthChannel.WEB, "map",
				encrypted("attempt-active", state[0] & 0xff),
				digest("binding-active", (state[0] & 0xff) + 1), rate, null,
				PolicyDescriptor.absent());
	}

	private static NewLoginAttempt nativeAttempt(byte[] state) {
		return nativeAttempt(UUID.randomUUID(), state);
	}

	private static NewLoginAttempt nativeAttempt(UUID id, byte[] state) {
		return new NewLoginAttempt(id, state, AuthChannel.NATIVE, "map",
				encrypted("attempt-active", state[0] & 0xff), null, null,
				bytes(32, (state[0] & 0xff) + 1), PolicyDescriptor.absent());
	}

	private static NewSignupContinuation continuation(
			LoginAttempt attempt,
			long securityOrder,
			AuthChannel channel,
			String returnTarget,
			byte[] verifier,
			SubjectLookup subject,
			Instant createdAt,
			int seed) {
		return new NewSignupContinuation(
				UUID.randomUUID(), attempt.id(), securityOrder, channel, returnTarget,
				digest("credential-active", seed), verifier, subject,
				encrypted("pii-active", seed + 1),
				profile("pii-active", seed + 2), createdAt);
	}

	private static List<Instant> sessionLifetimes(UUID sessionId) {
		return jdbc.sql("""
				select last_refreshed_at, idle_expires_at, absolute_expires_at
				from pinpop.auth_sessions where id = :id
				""")
			.param("id", sessionId)
			.query((rows, rowNumber) -> List.of(
					rows.getObject(1, java.time.OffsetDateTime.class).toInstant(),
					rows.getObject(2, java.time.OffsetDateTime.class).toInstant(),
					rows.getObject(3, java.time.OffsetDateTime.class).toInstant()))
			.single();
	}

	private static EncryptedProfile profile(String keyId, int seed) {
		return new EncryptedProfile(
				encrypted(keyId, seed), encrypted(keyId, seed + 1));
	}

	private static EncryptedValue encrypted(String keyId, int seed) {
		return new EncryptedValue(keyId, bytes(12, seed), bytes(16, seed + 1));
	}

	private static SubjectLookup lookup(int seed) {
		return new SubjectLookup(SubjectLookup.KEY_ID, bytes(32, seed));
	}

	private static KeyedDigest digest(String keyId, int seed) {
		return new KeyedDigest(keyId, bytes(32, seed));
	}

	private static byte[] bytes(int length, int seed) {
		byte[] value = new byte[length];
		Arrays.fill(value, (byte) (seed == 0 ? 1 : seed));
		return value;
	}

	private static <T> T inTransaction(Supplier<T> action) {
		return transactions.execute(status -> action.get());
	}

	private static boolean confirmOrObserveActive(UUID sessionId) {
		Instant databaseNow = persistence.databaseNow();
		return persistence.confirmNativeSession(sessionId, databaseNow)
				|| persistence.isNativeSessionActive(sessionId);
	}

	private static void await(CountDownLatch latch, String timeoutMessage) {
		try {
			if (!latch.await(5, TimeUnit.SECONDS)) {
				throw new IllegalStateException(timeoutMessage);
			}
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("concurrency test interrupted", exception);
		}
	}

	private static <T> List<T> race(Supplier<T> firstAction, Supplier<T> secondAction)
			throws Exception {
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		try {
			Callable<T> firstTask = racingTask(firstAction, ready, start);
			Callable<T> secondTask = racingTask(secondAction, ready, start);
			Future<T> first = executor.submit(firstTask);
			Future<T> second = executor.submit(secondTask);
			assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
		}
		finally {
			executor.shutdownNow();
		}
	}

	private static <T> Callable<T> racingTask(Supplier<T> action, CountDownLatch ready,
			CountDownLatch start) {
		return () -> {
			ready.countDown();
			if (!start.await(5, TimeUnit.SECONDS)) {
				throw new IllegalStateException("concurrency test start barrier timed out");
			}
			return action.get();
		};
	}

	private record Member(UUID userId, UUID identityId, UUID profileId, SubjectLookup lookup) {
	}

	private record SessionFamily(
			UUID sessionId,
			Instant createdAt,
			Instant absoluteExpiresAt,
			NewAccessCredential access,
			NewRefreshCredential refresh
	) {
	}
}
