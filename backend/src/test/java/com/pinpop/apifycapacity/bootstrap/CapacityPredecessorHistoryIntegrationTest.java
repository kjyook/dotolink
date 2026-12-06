package com.pinpop.apifycapacity.bootstrap;

import static org.assertj.core.api.Assertions.*;
import java.util.List;
import com.pinpop.apifycapacity.application.port.out.RunCapacityLedger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CapacityPredecessorHistoryIntegrationTest {
    @ParameterizedTest @CsvSource({"21,false","22,false","21,true","22,true"})
    void onlyTheCompleteActualCanonicalOrApprovedRdsHistoryCanProveFirstOff(int target,boolean rds) throws Exception {
        try(var db=new CapacityDatabaseFixture()) {
            db.start(target,rds);
            var off=db.ledger(false,"",1,1);
            assertThat(db.admin.sql("select checksum from public.flyway_schema_history where version='8'").query(Integer.class).single())
                    .isEqualTo(rds?2057563601:211821368);
            assertThat(off.inspect()).isEqualTo(RunCapacityLedger.Mode.LEGACY);
            assertThat(db.ledger(true,"test-account",1,1).inspect()).isEqualTo(RunCapacityLedger.Mode.CLOSED);
            db.admin.sql("create table public.w2_history_backup as table public.flyway_schema_history").update();
            for(String mutation:List.of(
                    "delete from public.flyway_schema_history where version<>'1'",
                    "delete from public.flyway_schema_history where version='12'",
                    "update public.flyway_schema_history set checksum=0 where version='8'",
                    "update public.flyway_schema_history set checksum=null where version='8'",
                    "update public.flyway_schema_history set script='unexpected.sql' where version='8'",
                    "update public.flyway_schema_history set version='08' where version='8'",
                    "update public.flyway_schema_history set version=null where version='8'",
                    "update public.flyway_schema_history set success=false where version='8'",
                    "update public.flyway_schema_history set version='24' where version='8'",
                    "insert into public.flyway_schema_history select 99,version,description,type,script,checksum,installed_by,installed_on,execution_time,success from public.w2_history_backup where version='1'")) {
                try {
                    db.admin.sql(mutation).update();
                    assertThat(off.inspect()).as(mutation).isEqualTo(RunCapacityLedger.Mode.CLOSED);
                } finally {
                    db.admin.sql("truncate public.flyway_schema_history").update();
                    db.admin.sql("insert into public.flyway_schema_history select * from public.w2_history_backup").update();
                }
                assertThat(off.inspect()).isEqualTo(RunCapacityLedger.Mode.LEGACY);
            }
            db.admin.sql("create function pinpop.prune_released_apify_run_permits() returns boolean language sql as 'select true'").update();
            assertThat(off.inspect()).isEqualTo(RunCapacityLedger.Mode.CLOSED);
            db.admin.sql("drop function pinpop.prune_released_apify_run_permits()").update();
            assertThat(off.inspect()).isEqualTo(RunCapacityLedger.Mode.LEGACY);
        }
    }
}
