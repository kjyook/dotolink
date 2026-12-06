package com.pinpop.auth.bootstrap.database;

import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.paidadmission.bootstrap.PaidAdmissionSchemaRequirement;
import com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import static org.assertj.core.api.Assertions.*;

class PostgresqlNaverAdmissionReadinessIntegrationTest {
    private List<AuthSchemaRequirement> requirements(){var result=new ArrayList<AuthSchemaRequirement>(DisposableNaverDatabase.routines());result.add(new ExtractionJobSchemaRequirement(()->{throw new AssertionError("production supplier invoked");}));result.add(new PaidAdmissionSchemaRequirement());return result;}
    @Test void LegacyUpgradeFreshAndEveryNewColumnCheckAndGrantStayBoundToHistory()throws Exception {
        try(var db=new DisposableNaverDatabase()){
            for(int v:new int[]{12,21,24,25,26,27}){db.migrate(v);db.provision();var health=new PostgresqlAuthHealthIndicator(db.runtime,requirements()).health();assertThat(health.getStatus()).as("V%s %s",v,health.getDetails()).isEqualTo(Status.UP);}
            var before=db.admin.sql("SELECT conname||':'||encode(sha256(convert_to(pg_get_constraintdef(oid,true),'UTF8')),'hex') FROM pg_constraint WHERE conrelid='pinpop.paid_extraction_budget_windows'::regclass AND conname<>'paid_extraction_budget_windows_naver_count_check' ORDER BY conname").query(String.class).list();
            for(String col:List.of("naver_local_cap","naver_local_used","naver_geocode_cap","naver_geocode_used","tavily_basic_credit_cap","tavily_basic_credit_used")){
                for(String mutation:List.of("ALTER COLUMN "+col+" DROP NOT NULL","ALTER COLUMN "+col+" SET DEFAULT 1","ALTER COLUMN "+col+" TYPE bigint")){
                    String restore=mutation.endsWith("bigint")?"ALTER COLUMN "+col+" TYPE integer":mutation.endsWith("1")?"ALTER COLUMN "+col+" SET DEFAULT 0":"ALTER COLUMN "+col+" SET NOT NULL";
                    db.admin.sql("ALTER TABLE pinpop.paid_extraction_budget_windows "+mutation).update();down(db);db.admin.sql("ALTER TABLE pinpop.paid_extraction_budget_windows "+restore).update();
                }
            }
            for(String col:List.of("naver_local_used","naver_geocode_used","tavily_basic_credit_used")){
                db.admin.sql("REVOKE UPDATE("+col+") ON pinpop.paid_extraction_budget_windows FROM pinpop_auth_runtime").update();down(db);db.admin.sql("GRANT UPDATE("+col+") ON pinpop.paid_extraction_budget_windows TO pinpop_auth_runtime").update();
            }
            for(String grant:List.of("UPDATE","UPDATE(naver_local_cap)","UPDATE(tavily_basic_credit_cap)")){
                db.admin.sql("GRANT "+grant+" ON pinpop.paid_extraction_budget_windows TO pinpop_auth_runtime").update();down(db);db.admin.sql("REVOKE "+grant+" ON pinpop.paid_extraction_budget_windows FROM pinpop_auth_runtime").update();
            }
            String definition=db.admin.sql("SELECT pg_get_constraintdef(oid,true) FROM pg_constraint WHERE conrelid='pinpop.paid_extraction_budget_windows'::regclass AND conname='paid_extraction_budget_windows_naver_count_check'").query(String.class).single();
            db.admin.sql("ALTER TABLE pinpop.paid_extraction_budget_windows DROP CONSTRAINT paid_extraction_budget_windows_naver_count_check,ADD CONSTRAINT paid_extraction_budget_windows_naver_count_check CHECK(true)").update();down(db);
            db.admin.sql("ALTER TABLE pinpop.paid_extraction_budget_windows DROP CONSTRAINT paid_extraction_budget_windows_naver_count_check,ADD CONSTRAINT paid_extraction_budget_windows_naver_count_check "+definition+" NOT VALID").update();down(db);
            db.admin.sql("ALTER TABLE pinpop.paid_extraction_budget_windows VALIDATE CONSTRAINT paid_extraction_budget_windows_naver_count_check").update();
            db.admin.sql("DELETE FROM public.flyway_schema_history WHERE version='27'").update();down(db);
            assertThat(before).isEqualTo(db.admin.sql("SELECT conname||':'||encode(sha256(convert_to(pg_get_constraintdef(oid,true),'UTF8')),'hex') FROM pg_constraint WHERE conrelid='pinpop.paid_extraction_budget_windows'::regclass AND conname<>'paid_extraction_budget_windows_naver_count_check' ORDER BY conname").query(String.class).list());
        }
        try(var db=new DisposableNaverDatabase()){db.migrate(27);db.provision();assertThat(new PostgresqlAuthHealthIndicator(db.runtime,requirements()).health().getStatus()).isEqualTo(Status.UP);}
    }
    private void down(DisposableNaverDatabase db){var h=new PostgresqlAuthHealthIndicator(db.runtime,requirements()).health();assertThat(h.getStatus()).as("%s",h.getDetails()).isEqualTo(Status.DOWN);assertThat(h.getDetails().toString()).doesNotContain("password","SELECT","ALTER","Exception");}
}
