package com.pinpop.savedplacecard.infrastructure.persistence;

import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ManualSourceContextV26CatalogIntegrationTest {
    @Test void legacyAndV26RequireTheirOwnSuccessfulHistoryAndExactAnnotationCheck() throws Exception {
        try (var db = new DisposableNaverDatabase()) {
            db.migrate(24);
            assertThat(ManualSourceContextCatalog.ready(db.admin)).isTrue();
            db.migrate(26);
            assertThat(ManualSourceContextCatalog.ready(db.admin)).isTrue();
            db.admin.sql("update public.flyway_schema_history set success=false where version='26'").update();
            assertThat(ManualSourceContextCatalog.ready(db.admin)).isFalse();
            db.admin.sql("delete from public.flyway_schema_history where version='26'").update();
            assertThat(ManualSourceContextCatalog.ready(db.admin)).isFalse();
            db.admin.sql("insert into public.flyway_schema_history(version,success) values ('26',true)").update();
            assertThat(ManualSourceContextCatalog.ready(db.admin)).isTrue();
            db.admin.sql("alter table pinpop.user_place_card_sources drop constraint user_place_card_sources_annotation_check, add constraint user_place_card_sources_annotation_check check (true)").update();
            assertThat(ManualSourceContextCatalog.ready(db.admin)).isFalse();
        }
    }
}
