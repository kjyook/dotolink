package com.pinpop.auth.infrastructure.observability;

import java.time.Duration;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads only aggregate maintenance state using PostgreSQL time. */
public final class JdbcAuthOperationsSnapshotReader implements AuthOperationsSnapshotReader {

	private final JdbcClient jdbc;

	private final String activePiiKeyId;
    private final JdbcAppleTokenReferenceReader appleTokens;

	public JdbcAuthOperationsSnapshotReader(JdbcClient jdbc, String activePiiKeyId) {
        this(jdbc, activePiiKeyId, new JdbcAppleTokenReferenceReader(jdbc, null, java.util.Set.of()));
    }

    public JdbcAuthOperationsSnapshotReader(JdbcClient jdbc, String activePiiKeyId, JdbcAppleTokenReferenceReader appleTokens) {
        this.appleTokens = appleTokens;
		this.jdbc = java.util.Objects.requireNonNull(jdbc, "JDBC client is required");
		if (activePiiKeyId == null
				|| !activePiiKeyId.matches("^[a-z0-9][a-z0-9_-]{0,31}$")) {
			throw new IllegalArgumentException("invalid active PII key ID");
		}
		this.activePiiKeyId = activePiiKeyId;
	}

	@Override
	public AuthOperationsSnapshot read() {
		long stalePii = stalePiiReferences();
		return this.jdbc.sql("""
				with clock as (select statement_timestamp() as db_now),
				oldest as (
				  select min(eligible_at) as eligible_at from (
				    select least(idle_expires_at, absolute_expires_at) as eligible_at
				      from pinpop.auth_sessions, clock where status = 'ACTIVE'
				        and (idle_expires_at <= db_now or absolute_expires_at <= db_now)
				    union all select created_at + interval '10 minutes'
				      from pinpop.auth_sessions, clock where client_kind = 'NATIVE'
				        and status = 'PENDING_CONFIRMATION'
				        and created_at + interval '10 minutes' <= db_now
				    union all select expires_at from pinpop.auth_login_attempts, clock
				      where status in ('PENDING', 'PROCESSING') and expires_at <= db_now
				    union all select case when status = 'PENDING' then expires_at
				        else sealed_response_until end
				      from pinpop.auth_native_tickets, clock where
				        (status = 'PENDING' and expires_at <= db_now)
				        or (status = 'CONSUMED' and sealed_response_until <= db_now)
				    union all select case when status = 'PENDING' then expires_at
				        else sealed_response_until end
				      from pinpop.auth_signup_continuations, clock where
				        (status = 'PENDING' and expires_at <= db_now)
				        or (status = 'CONSUMED' and sealed_response_until <= db_now)
				    union all select sealed_response_until
				      from pinpop.auth_refresh_credentials, clock where status = 'CONSUMED'
				        and sealed_response_until <= db_now
				    union all select fence_expires_at
				      from pinpop.auth_unlink_events, clock where status = 'PROCESSED'
				        and subject_lookup_hmac is not null and fence_expires_at <= db_now
				    union all select expires_at + interval '24 hours'
				      from pinpop.auth_login_attempts, clock
				      where status in ('CONSUMED', 'TERMINAL')
				        and expires_at + interval '24 hours' <= db_now
				    union all select expires_at + interval '24 hours'
				      from pinpop.auth_native_tickets, clock
				      where status in ('CONSUMED', 'EXPIRED') and credential_hmac is null
				        and expires_at + interval '24 hours' <= db_now
				    union all select coalesce(resolved_at, expires_at) + interval '24 hours'
				      from pinpop.auth_signup_continuations, clock
				      where status <> 'PENDING' and credential_hmac is null
				        and coalesce(resolved_at, expires_at) + interval '24 hours' <= db_now
				    union all select coalesce(processed_at, terminal_at) + interval '24 hours'
				      from pinpop.auth_withdrawal_tombstones, clock where
				        (status = 'PROCESSED' and processed_at + interval '24 hours' <= db_now)
				        or (status = 'TERMINAL' and terminal_at + interval '24 hours' <= db_now)
				    union all select revoked_at + interval '30 days'
				      from pinpop.auth_access_credentials, clock where status = 'REVOKED'
				        and revoked_at + interval '30 days' <= db_now
				    union all select consumed_at + interval '30 days'
				      from pinpop.auth_refresh_credentials candidate, clock
				      where candidate.status = 'CONSUMED'
				        and candidate.consumed_at + interval '30 days' <= db_now
				        and not exists (select 1 from pinpop.auth_refresh_credentials predecessor
				          where predecessor.successor_id = candidate.id)
				    union all select revoked_at + interval '30 days'
				      from pinpop.auth_sessions, clock where status = 'REVOKED'
				        and revoked_at + interval '30 days' <= db_now
				    union all select greatest(processed_at, received_at) + interval '30 days'
				        - interval '30 seconds'
				      from pinpop.auth_unlink_events, clock where status = 'PROCESSED'
				        and subject_lookup_hmac is null
				        and greatest(processed_at, received_at) + interval '30 days'
				          - interval '30 seconds' <= db_now
				    union all select case when status = 'PENDING' then next_attempt_at
				        else claim_lease_expires_at end
				      from pinpop.auth_withdrawal_tombstones, clock where
				        (status = 'PENDING' and next_attempt_at <= db_now)
				        or (status = 'PROCESSING' and claim_lease_expires_at <= db_now)
				  ) eligible
				)
				select
				  (select count(*) from pinpop.auth_sessions, clock where status = 'ACTIVE'
				    and (idle_expires_at <= db_now or absolute_expires_at <= db_now)) as expired_active,
				  (select count(*) from pinpop.auth_sessions, clock
				    where client_kind = 'NATIVE' and status = 'PENDING_CONFIRMATION'
				      and created_at + interval '10 minutes' <= db_now) as unconfirmed,
				  (select count(*) from pinpop.auth_login_attempts, clock
				    where status in ('PENDING', 'PROCESSING')
				      and expires_at + interval '30 seconds' <= db_now)
				  + (select count(*) from pinpop.auth_native_tickets, clock where
				      (status = 'PENDING' and expires_at + interval '30 seconds' <= db_now)
				      or (status = 'CONSUMED' and sealed_response_until + interval '30 seconds' <= db_now))
				  + (select count(*) from pinpop.auth_signup_continuations, clock where
				      (status = 'PENDING' and expires_at + interval '30 seconds' <= db_now)
				      or (status = 'CONSUMED' and sealed_response_until + interval '30 seconds' <= db_now))
				  + (select count(*) from pinpop.auth_refresh_credentials, clock
				      where status = 'CONSUMED'
				        and sealed_response_until + interval '30 seconds' <= db_now)
				  + (select count(*) from pinpop.auth_unlink_events, clock
				      where status = 'PROCESSED' and subject_lookup_hmac is not null
				        and fence_expires_at + interval '30 seconds' <= db_now)
				    as reversible_overdue,
				  (select count(*) from pinpop.auth_login_attempts, clock
				    where status in ('CONSUMED', 'TERMINAL')
				      and expires_at + interval '24 hours' <= db_now)
				  + (select count(*) from pinpop.auth_native_tickets, clock
				    where status in ('CONSUMED', 'EXPIRED') and credential_hmac is null
				      and expires_at + interval '24 hours' <= db_now)
				  + (select count(*) from pinpop.auth_signup_continuations, clock
				    where status <> 'PENDING' and credential_hmac is null
				      and coalesce(resolved_at, expires_at) + interval '24 hours' <= db_now)
				  + (select count(*) from pinpop.auth_withdrawal_tombstones, clock where
				      (status = 'PROCESSED' and processed_at + interval '24 hours' <= db_now)
				      or (status = 'TERMINAL' and terminal_at + interval '24 hours' <= db_now))
				  + (select count(*) from pinpop.auth_access_credentials, clock
				      where status = 'REVOKED'
				        and revoked_at + interval '30 days' <= db_now)
				  + (select count(*) from pinpop.auth_refresh_credentials candidate, clock
				      where candidate.status = 'CONSUMED'
				        and candidate.consumed_at + interval '30 days' <= db_now
				        and not exists (select 1 from pinpop.auth_refresh_credentials predecessor
				          where predecessor.successor_id = candidate.id))
				  + (select count(*) from pinpop.auth_sessions, clock
				      where status = 'REVOKED'
				        and revoked_at + interval '30 days' <= db_now)
				    as metadata_overdue,
				  (select count(*) from pinpop.auth_unlink_events, clock
				    where status = 'PROCESSED' and subject_lookup_hmac is null
				      and greatest(processed_at, received_at) + interval '30 days' <= db_now)
				    as receipt_overdue,
				  (select count(*) from pinpop.auth_withdrawal_tombstones, clock where
				      (status = 'PENDING' and next_attempt_at <= db_now)
				      or (status = 'PROCESSING' and claim_lease_expires_at <= db_now))
				    as withdrawal_due,
				  coalesce(extract(epoch from ((select db_now from clock)
				    - (select eligible_at from oldest))), 0)::bigint as oldest_age_seconds
				""")
				.query((rows, rowNumber) -> new AuthOperationsSnapshot(
						rows.getLong("expired_active"), rows.getLong("unconfirmed"),
						rows.getLong("reversible_overdue"), rows.getLong("metadata_overdue"),
						rows.getLong("receipt_overdue"), rows.getLong("withdrawal_due"),
						stalePii, this.appleTokens.read().stale(), Duration.ofSeconds(rows.getLong("oldest_age_seconds"))))
				.single();
	}

	private long stalePiiReferences() {
		return this.jdbc.sql("""
				select
				  (select count(*) from pinpop.auth_oauth_identities
				    where subject_key_id <> :active_key_id)
				  + (select count(*) from pinpop.auth_user_profiles
				    where (email_key_id is not null and email_key_id <> :active_key_id)
				      or (name_key_id is not null and name_key_id <> :active_key_id))
				  + (select count(*) from pinpop.auth_native_tickets where
				    subject_key_id <> :active_key_id or email_key_id <> :active_key_id
				    or name_key_id <> :active_key_id)
				  + (select count(*) from pinpop.auth_signup_continuations where
				    subject_key_id <> :active_key_id or email_key_id <> :active_key_id
				    or name_key_id <> :active_key_id)
				  + (select count(*) from pinpop.auth_withdrawal_tombstones
				    where subject_key_id <> :active_key_id)
				""")
				.param("active_key_id", this.activePiiKeyId)
				.query(Long.class).single();
	}
}
