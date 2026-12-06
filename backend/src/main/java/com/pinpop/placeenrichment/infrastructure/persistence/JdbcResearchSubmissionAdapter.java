package com.pinpop.placeenrichment.infrastructure.persistence;

import java.util.Objects;

import com.pinpop.placeenrichment.application.port.out.research.ResearchSubmissionPort;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.ExecutionContext;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Bootstrap wraps each method in a short transaction, never spanning a provider call. */
public final class JdbcResearchSubmissionAdapter implements ResearchSubmissionPort {
	private final JdbcClient jdbc;
	public JdbcResearchSubmissionAdapter(JdbcClient jdbc) { this.jdbc = Objects.requireNonNull(jdbc); }

	private boolean lock(ExecutionContext execution) {
		return this.jdbc.sql("""
			select id from pinpop.place_enrichment_jobs
			where id = :job and status = 'PROCESSING'
			  and processing_fence = :fence and processing_token = :token
			  and processing_until > clock_timestamp()
			for update
			""").param("job", execution.jobId()).param("fence", execution.fence())
			.param("token", execution.token()).query(java.util.UUID.class).optional().isPresent();
	}

	@Override
	public Reservation reserve(ExecutionContext execution, byte[] digest) {
		if (!lock(execution)) throw new IllegalStateException("research lease is unavailable");
		boolean inserted = this.jdbc.sql("""
			insert into pinpop.place_enrichment_research_requests
			(job_id, state, policy_version, identity_digest, submitted_at, deadline_at, updated_at)
			select :job, 'SUBMITTING', 'tavily-research-mini.v1', :digest, now, now + interval '900 seconds', now
			from (select date_trunc('second', transaction_timestamp()) as now) clock
			on conflict (job_id) do nothing
			""").param("job", execution.jobId()).param("digest", digest).update() == 1;
		return this.jdbc.sql("""
			select state, request_id, policy_version, identity_digest, deadline_at,
			       clock_timestamp() as database_now
			from pinpop.place_enrichment_research_requests where job_id = :job
			""").param("job", execution.jobId()).query((row, index) -> {
			if (!"tavily-research-mini.v1".equals(row.getString("policy_version")))
				throw new IllegalStateException("research policy changed after submission");
			if (!java.util.Arrays.equals(digest, row.getBytes("identity_digest")))
				throw new IllegalStateException("research input changed after submission");
			return new Reservation(inserted,
					"SUBMITTED".equals(row.getString("state")) ? row.getString("request_id") : null,
					row.getTimestamp("database_now").toInstant(),
					row.getTimestamp("deadline_at").toInstant());
		}).single();
	}

	@Override
	public boolean accepted(ExecutionContext execution, String requestId) {
		if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,128}"))
			throw new IllegalArgumentException("invalid research request identifier");
		if (!lock(execution)) return false;
		return this.jdbc.sql("""
			update pinpop.place_enrichment_research_requests
			set state = 'SUBMITTED', request_id = :request,
			    updated_at = date_trunc('second', transaction_timestamp())
			where job_id = :job and state = 'SUBMITTING' and deadline_at > clock_timestamp()
			""").param("job", execution.jobId()).param("request", requestId).update() == 1;
	}

	@Override
	public boolean reservePoll(ExecutionContext execution, String requestId) {
		if (!lock(execution)) return false;
		return this.jdbc.sql("""
			update pinpop.place_enrichment_research_requests
			set poll_count = poll_count + 1, updated_at = date_trunc('second', transaction_timestamp())
			where job_id = :job and state = 'SUBMITTED' and request_id = :request
			  and poll_count < 36 and deadline_at > clock_timestamp()
			""").param("job", execution.jobId()).param("request", requestId).update() == 1;
	}
}
