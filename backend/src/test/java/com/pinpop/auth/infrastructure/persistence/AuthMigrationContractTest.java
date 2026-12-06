package com.pinpop.auth.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

class AuthMigrationContractTest {

	private static final Path MIGRATION = Path.of("..", "infra", "postgresql", "sql",
			"V2__create_auth_session_lifecycle.sql");

	private static final Pattern TABLE =
			Pattern.compile("(?m)^CREATE TABLE pinpop\\.([a-z0-9_]+) \\(");

	@Test
	void v2OwnsTheExactFullyQualifiedInventoryAndNoRejectedColumns() throws IOException {
		String sql = Files.readString(MIGRATION);
		List<String> expectedTables = Files.readAllLines(
				Path.of("src", "test", "resources", "auth", "persistence", "v2-tables.txt"));
		Matcher matcher = TABLE.matcher(sql);
		List<String> actualTables = matcher.results().map(result -> result.group(1)).sorted().toList();

		assertThat(actualTables).containsExactlyElementsOf(expectedTables);
		assertThat(sql).contains("CREATE SEQUENCE pinpop.auth_security_order_seq");
		assertThat(sql).doesNotContain(
				"provider_email_verified", "provider_consent_observed_at", "row_version",
				"last_login_at", "config_generation", "'VERIFIED'");
		assertThat(sql).contains(
				"status IN ('PENDING', 'PROCESSING', 'CONSUMED', 'TERMINAL')",
				"acceptance_source IN ('PINPOP_DIRECT', 'KAKAO_SYNC')",
				"AND native_ticket_challenge IS NOT NULL",
				"(status = 'ACTIVE' AND confirmed_at IS NOT NULL)",
				"UNIQUE (id, security_order, channel, return_target)",
				"FOREIGN KEY (attempt_id, security_order, channel, return_target)",
				"CHECK (successor_id IS NULL OR successor_id <> id)",
				"FOREIGN KEY (successor_id, session_id)",
				"REFERENCES pinpop.auth_refresh_credentials (id, session_id)",
				"GREATEST(processed_at, received_at)",
				"withdrawal_started_at timestamptz NOT NULL",
				"singleton_id smallint PRIMARY KEY");
		assertThat(sql).doesNotContain(
				"successor_id uuid REFERENCES pinpop.auth_refresh_credentials (id)",
				"CREATE TABLE pinpop.auth_signup_continuations (\n"
						+ "\tid uuid PRIMARY KEY,\n"
						+ "\tattempt_id uuid NOT NULL REFERENCES "
						+ "pinpop.auth_login_attempts (id)");
	}

	@Test
	void everyForeignKeyAndIndexTargetNamesThePinpopSchema() throws IOException {
		String sql = Files.readString(MIGRATION);

		assertThat(Pattern.compile("REFERENCES (?!pinpop\\.)").matcher(sql).find()).isFalse();
		assertThat(Pattern.compile("(?m)^\\s*ON (?!pinpop\\.)auth_").matcher(sql).find())
			.isFalse();
		assertThat(sql).doesNotContain("processed_at >= received_at");
	}
}
