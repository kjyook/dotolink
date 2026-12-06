package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extractionjob.application.port.out.ExtractionJobOperationsSnapshotPort;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import java.util.EnumMap;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A single aggregate statement: no payload, provider calls, writes, or scrape-time SQL. */
public final class JdbcExtractionJobOperationsSnapshotReader implements ExtractionJobOperationsSnapshotPort {
	private final JdbcClient jdbc;

	public JdbcExtractionJobOperationsSnapshotReader(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc);
	}

	@Override
	public Snapshot read() {
		var rows = this.jdbc.sql("""
				select status, failure_code, count(*) as total,
				       greatest(0, extract(epoch from (statement_timestamp() - min(accepted_at)))) as age,
				       count(*) filter (where status in ('QUEUED', 'PROCESSING')
				         and processing_deadline_at < statement_timestamp()) as overdue
				from pinpop.extraction_jobs
				where tombstoned_at is null and status in ('QUEUED', 'PROCESSING', 'FAILED')
				group by status, failure_code
				""").query((rs, row) -> new Row(rs.getString("status"), rs.getString("failure_code"),
					rs.getLong("total"), rs.getDouble("age"), rs.getLong("overdue"))).list();
		var backlog = new EnumMap<State, Backlog>(State.class);
		for (State state : State.values()) backlog.put(state, new Backlog(0, 0));
		var failures = new EnumMap<ExtractionJobFailureCode, Long>(ExtractionJobFailureCode.class);
		for (var reason : ExtractionJobFailureCode.values()) failures.put(reason, 0L);
		long overdue = 0;
		for (Row row : rows) {
			if (row.status().equals("FAILED")) {
				failures.merge(ExtractionJobFailureCode.valueOf(row.failure()), row.total(), Long::sum);
			}
			else {
				State state = State.valueOf(row.status());
				Backlog old = backlog.get(state);
				backlog.put(state, new Backlog(old.count() + row.total(), Math.max(old.oldestAgeSeconds(), row.age())));
			}
			overdue += row.overdue();
		}
		return new Snapshot(backlog, overdue, failures);
	}

	private record Row(String status, String failure, long total, double age, long overdue) { }
}
