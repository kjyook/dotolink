package com.pinpop.placeresolution.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import org.junit.jupiter.api.Test;

/** Original cache readiness against actual source SQL, provisioned runtime ACL and history. */
class SourceContextCacheNaverReadinessIntegrationTest {

    @Test
    void v25UpgradeThroughV26AndV30KeepsReadinessAndExactPrivileges() throws Exception {
        try (var db = new DisposableNaverDatabase()) {
            db.migrate(25);
            db.provision();
            assertReady(db, "V25 predecessor");
            assertThat(db.admin.sql("""
                    select count(*) from information_schema.columns
                    where table_schema='pinpop' and table_name='user_place_cards'
                      and column_name in ('neutral_observation_id','neutral_rights_id')
                    """).query(Long.class).single()).isZero();
            assertThat(db.admin.sql("select count(*) from public.flyway_schema_history where version='26'")
                    .query(Long.class).single()).isZero();
            for (int version : List.of(26, 30)) {
                db.migrate(version);
                db.provision();
                assertReady(db, "V" + version + " upgrade");
                rejectsEachPrivilegeAndHistoryDrift(db, version);
            }
        }
    }

    @Test
    void freshV30UsesTheSameUnmodifiedRuntimeProvisioner() throws Exception {
        try (var db = new DisposableNaverDatabase()) {
            db.migrate(30);
            db.provision();
            assertReady(db, "fresh V30");
        }
    }

    private static void rejectsEachPrivilegeAndHistoryDrift(DisposableNaverDatabase db, int version) {
        for (String column : List.of("neutral_observation_id", "neutral_rights_id")) {
            rejectMutation(db, version + " missing " + column,
                    "revoke update (" + column + ") on pinpop.user_place_cards from pinpop_auth_runtime",
                    "grant update (" + column + ") on pinpop.user_place_cards to pinpop_auth_runtime");
        }
        rejectMutation(db, version + " unapproved column update",
                "grant update (user_confirmed_note) on pinpop.user_place_cards to pinpop_auth_runtime",
                "revoke update (user_confirmed_note) on pinpop.user_place_cards from pinpop_auth_runtime");
        // PostgreSQL table-level REVOKE also removes column UPDATE grants. Restore the actual prior ACL.
        var originalColumns = db.admin.sql("""
                select attribute.attname from pg_catalog.pg_attribute attribute
                cross join lateral pg_catalog.aclexplode(attribute.attacl) acl
                join pg_catalog.pg_roles role on role.oid=acl.grantee
                where attribute.attrelid='pinpop.user_place_cards'::regclass
                  and role.rolname='pinpop_auth_runtime' and acl.privilege_type='UPDATE'
                order by attribute.attnum
                """).query(String.class).list();
        assertThat(originalColumns).isNotEmpty().allMatch(name -> name.matches("[a-z][a-z0-9_]*"));
        rejectMutation(db, version + " table-level update",
                "grant update on pinpop.user_place_cards to pinpop_auth_runtime",
                "revoke update on pinpop.user_place_cards from pinpop_auth_runtime; grant update ("
                        + String.join(",", originalColumns) + ") on pinpop.user_place_cards to pinpop_auth_runtime");
        rejectMutation(db, version + " grant option",
                "grant update (neutral_observation_id) on pinpop.user_place_cards to pinpop_auth_runtime with grant option",
                "revoke grant option for update (neutral_observation_id) on pinpop.user_place_cards from pinpop_auth_runtime");
        var original = db.admin.sql("""
                select version, script, checksum, success from public.flyway_schema_history where version='26'
                """).query((row, number) -> new History(row.getString(1), row.getString(2),
                        row.getInt(3), row.getBoolean(4))).single();
        assertThat(original.success()).isTrue();
        assertReady(db, "before missing history V" + version);
        db.admin.sql("delete from public.flyway_schema_history where version='26'").update();
        try {
            assertRejected(db, "missing V26 history at V" + version);
        } finally {
            db.admin.sql("insert into public.flyway_schema_history(version,script,checksum,success) values(:v,:s,:c,:ok)")
                    .param("v", original.version()).param("s", original.script())
                    .param("c", original.checksum()).param("ok", original.success()).update();
        }
        assertReady(db, "restored V26 history at V" + version);
        rejectMutation(db, version + " failed V26 history",
                "update public.flyway_schema_history set success=false where version='26'",
                "update public.flyway_schema_history set success=true where version='26'");
    }

    private record History(String version, String script, int checksum, boolean success) { }

    private static void rejectMutation(DisposableNaverDatabase db, String name, String mutation, String inverse) {
        assertReady(db, "before " + name);
        // Auto-commit is essential: production readiness opens a separate runtime connection.
        db.admin.sql(mutation).update();
        try {
            assertRejected(db, name);
        } finally {
            db.admin.sql(inverse).update();
        }
        assertReady(db, "restored " + name);
    }

    private static void assertReady(DisposableNaverDatabase db, String name) {
        assertThat(PlaceResolutionBootstrapConfiguration.sourceContextCacheSchemaReady(db.runtime))
                .as(name).isTrue();
    }

    private static void assertRejected(DisposableNaverDatabase db, String name) {
        assertThat(PlaceResolutionBootstrapConfiguration.sourceContextCacheSchemaReady(db.runtime))
                .as(name).isFalse();
    }
}
