package com.pinpop.extractionjob.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.pinpop.extractionjob.application.port.out.ExtractionJobOperationsSnapshotPort.State;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

class JdbcExtractionJobOperationsSnapshotReaderTest {
	@Test
	void disposableDatabaseProjectsOnlyRetainedAggregatesAndFailsWhenQueryFails() {
		try (var database = new PostgreSQLContainer("postgres:18.4-trixie")) {
			database.start();
			var jdbc = JdbcClient.create(new DriverManagerDataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword()));
			// Only projection columns are needed here; the existing retention suite verifies the real migration chain.
			jdbc.sql("create schema pinpop").update();
			jdbc.sql("""
					create table pinpop.extraction_jobs (status text, failure_code text,
					 accepted_at timestamptz, processing_deadline_at timestamptz, tombstoned_at timestamptz)
					""").update();
			var reader = new JdbcExtractionJobOperationsSnapshotReader(jdbc);
			assertThat(reader.read().backlog().get(State.QUEUED).count()).isZero();
			jdbc.sql("""
					insert into pinpop.extraction_jobs values
					 ('QUEUED',null,now()-interval '30 seconds',now()+interval '1 minute',null),
					 ('QUEUED',null,now()-interval '10 seconds',now()-interval '1 minute',null),
					 ('PROCESSING',null,now()-interval '20 seconds',now()-interval '1 minute',null),
					 ('FAILED','PROCESSING_OUTCOME_UNKNOWN',now(),now(),null),
					 ('FAILED','PROVIDER_BUDGET_EXHAUSTED',now(),now(),null),
					 ('FAILED','RESULT_INVALID',now(),now(),now()),
					 ('QUEUED',null,now()-interval '1 day',now(),now()),
					 ('READY',null,now(),now(),null)
					""").update();
			var snapshot = reader.read();
			assertThat(snapshot.backlog().get(State.QUEUED).count()).isEqualTo(2);
			assertThat(snapshot.backlog().get(State.PROCESSING).count()).isEqualTo(1);
			assertThat(snapshot.backlog().get(State.QUEUED).oldestAgeSeconds()).isBetween(30.0, 40.0);
			assertThat(snapshot.deadlineOverdue()).isEqualTo(2);
			assertThat(snapshot.failures().get(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN)).isEqualTo(1);
			assertThat(snapshot.failures().get(ExtractionJobFailureCode.RESULT_INVALID)).isZero();
			jdbc.sql("drop table pinpop.extraction_jobs").update();
			assertThatThrownBy(reader::read).isInstanceOf(org.springframework.dao.DataAccessException.class);
		}
	}
}
