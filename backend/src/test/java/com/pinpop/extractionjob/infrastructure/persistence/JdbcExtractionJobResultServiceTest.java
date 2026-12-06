package com.pinpop.extractionjob.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Answers.RETURNS_SELF;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore.StoredEnvelope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

class JdbcExtractionJobResultServiceTest {

	private static final Instant NOW = Instant.parse("2026-09-16T00:20:00Z");
	private static final Instant OBSERVED = NOW.minusSeconds(1_200);
	private static final Instant EXPIRES = NOW.plusSeconds(86_000);
	private final UUID owner = UUID.randomUUID();
	private final UUID job = UUID.randomUUID();
	private final UUID snapshot = UUID.randomUUID();
	private final byte[] digest = new byte[32];
	private final JdbcClient jdbc = mock(JdbcClient.class);
	private final ResultSet rows = mock(ResultSet.class);
	private final ObjectMapper mapper = new ObjectMapper();
	private final AesGcmExtractionDataCipher cipher = new AesGcmExtractionDataCipher(
			Map.of("v1", new byte[32]), "v1", new SecureRandom());
	private final JdbcExtractionJobResultService service = new JdbcExtractionJobResultService(
			this.jdbc, this.cipher, this.mapper, true);
	private ExtractionJobWorkerStore.Selection selection;

	@BeforeEach
	void storedReadyResult() throws Exception {
		this.selection = new ExtractionJobWorkerStore.Selection(
				new ExtractionJobWorkerStore.Source("INSTAGRAM",
						"https://www.instagram.com/p/FIXTURE/", "POST", null),
				List.of(new ExtractionJobWorkerStore.Place("pc-1", "테스트 장소", "CANDIDATES",
						List.of(new ExtractionJobWorkerStore.Candidate(
								"pc-1:kakao:123", "KAKAO", "123", "테스트 장소", null, null, null,
								null, "서울특별시", null, new BigDecimal("127.1"), new BigDecimal("37.5"),
								"https://place.map.kakao.com/123", 1, "VERIFIED")))));
		String hex = HexFormat.of().formatHex(this.digest);
		var stored = new StoredEnvelope("extraction-job-result-envelope.v1", this.selection,
				hex, hex, hex, OBSERVED.toString());
		var envelope = this.cipher.encrypt(this.mapper.writeValueAsBytes(stored),
				ExtractionEnvelopeAad.result(this.owner, this.job, 1, this.digest, this.snapshot));
		when(this.rows.getString("status")).thenReturn("READY");
		when(this.rows.getObject("expires_at", OffsetDateTime.class)).thenReturn(EXPIRES.atOffset(ZoneOffset.UTC));
		when(this.rows.getObject("original_observed_at", OffsetDateTime.class)).thenReturn(OBSERVED.atOffset(ZoneOffset.UTC));
		when(this.rows.getLong("result_revision")).thenReturn(1L);
		when(this.rows.getBytes("result_digest")).thenReturn(this.digest);
		when(this.rows.getObject("source_context_snapshot_id", UUID.class)).thenReturn(this.snapshot);
		when(this.rows.getBytes("source_context_digest")).thenReturn(this.digest);
		when(this.rows.getBytes("extraction_output_sha256")).thenReturn(this.digest);
		when(this.rows.getString("result_key_id")).thenReturn(envelope.keyId());
		when(this.rows.getBytes("result_nonce")).thenReturn(envelope.nonce());
		when(this.rows.getBytes("result_ciphertext")).thenReturn(envelope.ciphertext());
		JdbcClient.StatementSpec resultQuery = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
		when(this.jdbc.sql(startsWith("select j.status"))).thenReturn(resultQuery);
		when(resultQuery.query(any(RowMapper.class))).thenAnswer(call -> {
			RowMapper<?> rowMapper = call.getArgument(0);
			JdbcClient.MappedQuerySpec<?> result = mock(JdbcClient.MappedQuerySpec.class);
			doReturn(Optional.of(rowMapper.mapRow(this.rows, 0))).when(result).optional();
			return result;
		});
		JdbcClient.StatementSpec timeQuery = mock(JdbcClient.StatementSpec.class);
		when(this.jdbc.sql("select transaction_timestamp()")).thenReturn(timeQuery);
		when(timeQuery.query(any(RowMapper.class))).thenAnswer(call -> {
			JdbcClient.MappedQuerySpec<?> result = mock(JdbcClient.MappedQuerySpec.class);
			doReturn(NOW).when(result).single();
			return result;
		});
	}

	@Test
	void decryptsOnlyTheDurableSelectionAndImmutableSnapshotIdentity() {
		var found = (ExtractionJobResultStore.Stored) this.service.load(this.owner, this.job);
		assertThat(found.selection()).isEqualTo(this.selection);
		assertThat(found.jobId()).isEqualTo(this.job);
		assertThat(found.resultRevision()).isEqualTo(1);
		assertThat(found.expiresAt()).isEqualTo(EXPIRES);
		assertThat(found.snapshotIdentity().snapshotId()).isEqualTo(this.snapshot);
		assertThat(found.snapshotIdentity().providerSnapshotObservedAt()).isEqualTo(OBSERVED);
	}

	@Test
	void ciphertextCannotBeReadUnderAnotherOwner() {
		assertThat(this.service.load(UUID.randomUUID(), this.job)).isEqualTo(
				new ExtractionJobResultStore.Rejected(
						ExtractionJobResultStore.Reason.RESULT_PROJECTION_INVALID));
	}

	@Test
	void snapshotDigestMismatchCannotIssueProof() throws Exception {
		byte[] mismatch = new byte[32];
		mismatch[0] = 1;
		when(this.rows.getBytes("extraction_output_sha256")).thenReturn(mismatch);
		assertThat(this.service.load(this.owner, this.job)).isEqualTo(
				new ExtractionJobResultStore.Rejected(
						ExtractionJobResultStore.Reason.RESULT_PROJECTION_INVALID));
	}

	@Test
	void missingImmutableSnapshotIdentityIsPermanent() throws Exception {
		when(this.rows.getObject("source_context_snapshot_id", UUID.class)).thenReturn(null);
		assertThat(this.service.load(this.owner, this.job)).isEqualTo(
				new ExtractionJobResultStore.Rejected(
						ExtractionJobResultStore.Reason.RESULT_PROJECTION_INVALID));
	}

	@Test
	void databaseTimeoutRemainsRetryable() {
		when(this.jdbc.sql(startsWith("select j.status")))
				.thenThrow(new QueryTimeoutException("redacted"));
		assertThat(this.service.load(this.owner, this.job)).isEqualTo(
				new ExtractionJobResultStore.Rejected(
						ExtractionJobResultStore.Reason.INTERNAL_RETRYABLE));
	}

	@Test
	void expiredOrRevokedResultsCannotIssueProof() throws Exception {
		when(this.rows.getObject("expires_at", OffsetDateTime.class)).thenReturn(NOW.atOffset(ZoneOffset.UTC));
		assertThat(this.service.load(this.owner, this.job)).isEqualTo(
				new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_EXPIRED));
		when(this.rows.getObject("expires_at", OffsetDateTime.class)).thenReturn(EXPIRES.atOffset(ZoneOffset.UTC));
		when(this.rows.getObject("retention_revoked_at", OffsetDateTime.class)).thenReturn(NOW.atOffset(ZoneOffset.UTC));
		assertThat(this.service.load(this.owner, this.job)).isEqualTo(
				new ExtractionJobResultStore.Rejected(ExtractionJobResultStore.Reason.RESULT_FAILED));
	}
}
