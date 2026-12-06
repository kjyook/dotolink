package com.pinpop.savedplacecard.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Real migration catalogs and a restricted runtime; all mutations belong to disposable databases. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SavedPlaceRecoveryCatalogReadinessIntegrationTest {
    private static final List<String> IMMUTABLE_TABLES = List.of(
            "user_sources", "user_place_card_sources", "source_context_snapshots", "source_place_contexts");
    private static final List<String> NEUTRAL_COLUMNS = List.of(
            "data_epoch", "neutral_place_id", "neutral_observation_id", "neutral_rights_id");
    private Fixture neutral;

    @AfterAll void closeDatabase() { if (neutral != null) neutral.close(); }
    @AfterEach void mutationsDoNotLeak() { if (neutral != null) assertReady(neutral, true, true); }

    @Test void realMigrationAndRuntimeGrantMatrixFromV14ThroughV53() throws Exception {
        try (var db = new Fixture(14)) {
            assertReady(db, true, false);
            for (int version : new int[]{15, 20, 26, 46, 52, 53}) {
                db.migrate(version);
                db.provision(version);
                assertThat(db.admin.sql("select count(*) from public.flyway_schema_history where success")
                        .query(Integer.class).single()).isEqualTo(version);
                assertReady(db, true, true);
            }
        }
    }

    @Test void neutralUpdateGrantsCannotBeEnabledBeforeV26() throws Exception {
        try (var db = new Fixture(20)) {
            assertReady(db, true, true);
            db.admin.sql("alter table pinpop.user_place_cards add column neutral_observation_id uuid, add column neutral_rights_id uuid").update();
            db.admin.sql("grant update(neutral_observation_id,neutral_rights_id) on pinpop.user_place_cards to pinpop_auth_runtime").update();
            assertReady(db, false, false);
            db.admin.sql("revoke update(neutral_observation_id,neutral_rights_id) on pinpop.user_place_cards from pinpop_auth_runtime").update();
            db.admin.sql("alter table pinpop.user_place_cards drop column neutral_observation_id, drop column neutral_rights_id").update();
            assertReady(db, true, true);
        }
    }

    static Stream<Arguments> constraints() {
        return Stream.of(
                Arguments.of("user_place_card_sources", "user_place_card_sources_annotation_check", false),
                Arguments.of("user_place_card_sources", "user_place_card_sources_origin_check", false),
                Arguments.of("user_place_cards", "user_place_cards_origin_check", false),
                Arguments.of("user_place_cards", "user_place_cards_selected_information_origin_check", true))
                .flatMap(args -> Stream.of("missing", "changed", "unvalidated", "unenforced")
                        .map(mode -> Arguments.of(args.get()[0], args.get()[1], args.get()[2], mode)));
    }

    @ParameterizedTest @MethodSource("constraints")
    void changedChecksRemainFailClosed(String table, String name, boolean selectionOnly, String mode) throws Exception {
        var db = neutral();
        String definition = db.admin.sql("select pg_get_constraintdef(oid,true) from pg_constraint where conrelid=to_regclass(:table) and conname=:name")
                .param("table", "pinpop." + table).param("name", name).query(String.class).single();
        String alter = "alter table pinpop." + table;
        db.admin.sql(alter + " drop constraint " + name).update();
        try {
            switch (mode) {
                case "changed" -> db.admin.sql(alter + " add constraint " + name + " check (true)").update();
                case "unvalidated" -> db.admin.sql(alter + " add constraint " + name + " " + definition + " not valid").update();
                case "unenforced" -> db.admin.sql(alter + " add constraint " + name + " " + definition + " not enforced").update();
                case "missing" -> { }
                default -> throw new AssertionError(mode);
            }
            assertReady(db, selectionOnly, false);
        } finally {
            db.admin.sql(alter + " drop constraint if exists " + name).update();
            db.admin.sql(alter + " add constraint " + name + " " + definition).update();
        }
    }

    @Test void selectionForeignKeyMustRemainDeferred() throws Exception {
        var db = neutral();
        mutation(db, "alter table pinpop.user_place_cards alter constraint user_place_cards_selected_information_source_fk not deferrable",
                "alter table pinpop.user_place_cards alter constraint user_place_cards_selected_information_source_fk deferrable initially deferred",
                () -> assertReady(db, true, false));
    }

    static Stream<Arguments> columns() {
        return Stream.of("user_place_cards", "user_place_card_sources").flatMap(table -> NEUTRAL_COLUMNS.stream()
                .flatMap(column -> Stream.of("default", "not-null", "type").map(mode -> Arguments.of(table, column, mode))));
    }

    @ParameterizedTest @MethodSource("columns")
    void neutralColumnDefinitionsMustMatch(String table, String column, String mode) throws Exception {
        var db = neutral();
        String alter = "alter table pinpop." + table + " alter column " + column;
        switch (mode) {
            case "default" -> mutation(db, alter + " set default gen_random_uuid()", alter + " drop default",
                    () -> assertReady(db, false, false));
            case "not-null" -> mutation(db, alter + " set not null", alter + " drop not null",
                    () -> assertReady(db, false, false));
            case "type" -> {
                db.admin.sql("create domain pinpop.recovery_test_uuid as uuid").update();
                try {
                    mutation(db, alter + " type pinpop.recovery_test_uuid using " + column + "::pinpop.recovery_test_uuid",
                            alter + " type uuid using " + column + "::uuid", () -> assertReady(db, false, false));
                } finally { db.admin.sql("drop domain pinpop.recovery_test_uuid").update(); }
            }
            default -> throw new AssertionError(mode);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"storage_state", "is_favorite", "removed_at", "last_saved_at", "updated_at", "revision",
            "selected_source_information_source_id", "neutral_observation_id", "neutral_rights_id"})
    void everyRequiredCardUpdateGrantIsChecked(String column) throws Exception {
        var db = neutral();
        mutation(db, "revoke update(" + column + ") on pinpop.user_place_cards from pinpop_auth_runtime",
                "grant update(" + column + ") on pinpop.user_place_cards to pinpop_auth_runtime",
                () -> assertReady(db, false, false));
    }

    @ParameterizedTest @ValueSource(strings = {"update", "update(user_confirmed_note)"})
    void additionalCardUpdatePrivilegesRemainForbidden(String privilege) throws Exception {
        var db = neutral();
        try {
            mutation(db, "grant " + privilege + " on pinpop.user_place_cards to pinpop_auth_runtime",
                    "revoke " + privilege + " on pinpop.user_place_cards from pinpop_auth_runtime",
                    () -> assertReady(db, false, false));
        } finally {
            // Revoking a table privilege also removes its column grants; restore the real minimum ACL.
            if (privilege.equals("update")) db.provision(db.version);
        }
    }

    static Stream<Arguments> immutablePrivileges() {
        return IMMUTABLE_TABLES.stream().flatMap(table -> Stream.of("select", "update", "column-update", "delete", "truncate")
                .map(privilege -> Arguments.of(table, privilege)));
    }

    @ParameterizedTest @MethodSource("immutablePrivileges")
    void immutableSourcesRequireSelectAndForbidMutations(String table, String kind) throws Exception {
        var db = neutral();
        String privilege = kind;
        if (kind.equals("column-update")) {
            String column = db.admin.sql("select attname from pg_attribute where attrelid=to_regclass(:table) and attnum>0 and not attisdropped order by attnum limit 1")
                    .param("table", "pinpop." + table).query(String.class).single();
            privilege = "update(" + column + ")";
        }
        String target = privilege + " on pinpop." + table;
        mutation(db, kind.equals("select") ? "revoke " + target + " from pinpop_auth_runtime" : "grant " + target + " to pinpop_auth_runtime",
                kind.equals("select") ? "grant " + target + " to pinpop_auth_runtime" : "revoke " + target + " from pinpop_auth_runtime",
                () -> assertReady(db, false, false));
    }

    @Test void schemaCreatePrivilegeRemainsForbidden() throws Exception {
        var db = neutral();
        mutation(db, "grant create on schema pinpop to pinpop_auth_runtime", "revoke create on schema pinpop from pinpop_auth_runtime",
                () -> assertReady(db, false, false));
    }

    @ParameterizedTest @ValueSource(strings = {"14", "15", "26"})
    void requiredMigrationMarkersCannotBeMissing(String version) throws Exception {
        var db = neutral();
        mutation(db, "update public.flyway_schema_history set version='temporarily_missing' where version='" + version + "'",
                "update public.flyway_schema_history set version='" + version + "' where version='temporarily_missing'",
                () -> assertReady(db, version.equals("15"), version.equals("14")));
    }

    @Test void failedMigrationIsNotHiddenBySuccessfulRequiredVersions() throws Exception {
        var db = neutral();
        mutation(db, "update public.flyway_schema_history set success=false where version='53'",
                "update public.flyway_schema_history set success=true where version='53'", () -> assertReady(db, false, false));
    }

    @Test void unreadableHistoryIsFailClosed() throws Exception {
        var db = neutral();
        mutation(db, "revoke select on public.flyway_schema_history from pinpop_auth_runtime",
                "grant select on public.flyway_schema_history to pinpop_auth_runtime", () -> assertReady(db, false, false));
    }

    @Test void unreadableConstraintCatalogIsFailClosed() throws Exception {
        var db = neutral();
        mutation(db, "revoke select on pg_catalog.pg_constraint from public", "grant select on pg_catalog.pg_constraint to public",
                () -> assertReady(db, false, false));
    }

    private Fixture neutral() throws Exception {
        if (neutral == null) neutral = new Fixture(53);
        assertReady(neutral, true, true);
        return neutral;
    }

    private static void mutation(Fixture db, String change, String restore, Runnable assertion) {
        db.admin.sql(change).update();
        try { assertion.run(); } finally { db.admin.sql(restore).update(); }
    }

    private static void assertReady(Fixture db, boolean privateReady, boolean selectionReady) {
        var readiness = new SavedPlaceRecoveryCatalogReadiness(db.runtime);
        assertThat(readiness.privateReady()).as("V%d private readiness", db.version).isEqualTo(privateReady);
        assertThat(readiness.selectionReady()).as("V%d selection readiness", db.version).isEqualTo(selectionReady);
    }

    private static final class Fixture implements AutoCloseable {
        private static final String MIGRATOR_PASSWORD = "disposable-recovery-migrator";
        private static final String RUNTIME_PASSWORD = "disposable-recovery-runtime";
        final PostgreSQLContainer postgres;
        final JdbcClient admin, runtime;
        int version;

        Fixture(int target) throws Exception {
            postgres = new PostgreSQLContainer(MapVisitPostgresFixture.vectorImage()).withDatabaseName("pinpop")
                    .withUsername("pinpop_migrator").withPassword(MIGRATOR_PASSWORD);
            postgres.start();
            admin = JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(), "pinpop_migrator", MIGRATOR_PASSWORD));
            runtime = JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(), "pinpop_auth_runtime", RUNTIME_PASSWORD));
            try { migrate(target); provision(target); } catch (Exception | AssertionError failed) { close(); throw failed; }
        }

        void migrate(int target) {
            try (var flyway = new GenericContainer<>("flyway/flyway:13.0.0")
                    .withNetworkMode("container:" + postgres.getContainerId())
                    .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()), "/flyway/sql")
                    .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop", "-user=pinpop_migrator", "-password=" + MIGRATOR_PASSWORD,
                            "-outOfOrder=false", "-cleanDisabled=true", "-target=" + target, "migrate")
                    .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))) {
                flyway.start();
            }
            version = target;
        }

        void provision(int target) throws Exception {
            if (target >= 26) {
                postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/runtime/provision-auth-runtime.sql").toAbsolutePath()), "/tmp/recovery-provision.sql");
                var result = postgres.execInContainer("env", "PINPOP_AUTH_DB_PASSWORD=" + RUNTIME_PASSWORD,
                        "psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/recovery-provision.sql");
                assertThat(result.getExitCode()).as(result.getStderr()).isZero();
            } else {
                // Historical V14/V15/V20 ACLs, before the neutral columns or their UPDATE grants existed.
                if (!admin.sql("select exists(select 1 from pg_roles where rolname='pinpop_auth_runtime')").query(Boolean.class).single())
                    admin.sql("create role pinpop_auth_runtime login password '" + RUNTIME_PASSWORD + "'").update();
                admin.sql("grant usage on schema pinpop,public to pinpop_auth_runtime").update();
                admin.sql("grant select on public.flyway_schema_history to pinpop_auth_runtime").update();
                admin.sql("grant select on pinpop.user_place_cards,pinpop.user_sources,pinpop.user_place_card_sources,pinpop.source_context_snapshots,pinpop.source_place_contexts to pinpop_auth_runtime").update();
                admin.sql("grant update(storage_state,is_favorite,removed_at,last_saved_at,updated_at,revision) on pinpop.user_place_cards to pinpop_auth_runtime").update();
                if (target >= 15) admin.sql("grant update(selected_source_information_source_id) on pinpop.user_place_cards to pinpop_auth_runtime").update();
            }
        }

        @Override public void close() { postgres.close(); }
    }
}
