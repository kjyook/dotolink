package com.pinpop.extractionjob.bootstrap;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Refuses readiness when a retiring key is removed while a durable reference remains. */
final class ExtractionJobKeyReferenceHealthIndicator implements HealthIndicator {

	private static final String DATA_REFERENCES = """
			select key_id from (
			 select url_key_id as key_id from pinpop.extraction_jobs
			 union select result_key_id from pinpop.extraction_job_results
			 union select replay_key_id from pinpop.native_share_ingestion_grants
			 union select token_key_id from pinpop.native_notification_devices
			 union select resume_key_id from pinpop.extraction_job_push_deliveries
			) referenced where key_id is not null
			""";

	private static final String DIGEST_REFERENCES = """
			select key_id from (
			 select caller_hmac_key_id as key_id from pinpop.extraction_jobs
			 union select effective_hmac_key_id from pinpop.extraction_jobs
			 union select request_digest_key_id from pinpop.native_share_ingestion_grants
			 union select grant_verifier_key_id from pinpop.native_share_ingestion_grants
			 union select last_request_key_id from pinpop.native_notification_devices
			 union select token_digest_key_id from pinpop.native_notification_devices
			 union select resume_digest_key_id from pinpop.extraction_job_push_deliveries
			) referenced where key_id is not null
			""";

	private static final String SAVED_REPLAY_REFERENCES = """
			select distinct v3_replay_key_id
			from pinpop.saved_place_card_batch_requests
			where v3_replay_key_id is not null
			""";

	private final JdbcClient jdbc;
	private final Set<String> dataKeys;
	private final Set<String> digestKeys;

	ExtractionJobKeyReferenceHealthIndicator(JdbcClient jdbc,
			ExtractionDataCipher dataCipher, ExtractionDigestKeys digestKeys) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.dataKeys = Set.copyOf(dataCipher.keyIds());
		this.digestKeys = Set.copyOf(digestKeys.keyIds());
	}

	@Override
	public Health health() {
		try {
			if (!this.dataKeys.containsAll(references(DATA_REFERENCES))) {
				return down("referenced-data-key-unavailable");
			}
			if (!this.digestKeys.containsAll(references(DIGEST_REFERENCES))) {
				return down("referenced-digest-key-unavailable");
			}
			if (!this.digestKeys.containsAll(references(SAVED_REPLAY_REFERENCES))) {
				return down("referenced-saved-replay-key-unavailable");
			}
			return Health.up().build();
		}
		catch (RuntimeException unavailable) {
			return down("key-reference-audit-unavailable");
		}
	}

	private Set<String> references(String sql) {
		return new LinkedHashSet<>(this.jdbc.sql(sql).query(String.class).list());
	}

	private static Health down(String reason) {
		return Health.down().withDetail("reason", reason).build();
	}
}
