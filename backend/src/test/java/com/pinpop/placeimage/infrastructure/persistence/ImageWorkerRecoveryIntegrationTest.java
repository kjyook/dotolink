package com.pinpop.placeimage.infrastructure.persistence;

import com.pinpop.placeimage.bootstrap.database.ImageDatabaseReadiness;
import com.pinpop.placeimage.application.port.out.ImageRepository;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.assertj.core.api.Assertions.*;

class ImageWorkerRecoveryIntegrationTest {
    @Test void readinessRejectsEveryWidenedAclIncludingGrantOptionsPublicAndUnexpectedGrantees() throws Exception {
        try(var f=new ImageDatabaseFixture()) {
            f.start(25);var ready=new ImageDatabaseReadiness(JdbcClient.create(f.runtime));
            assertThat(ready.isReady()).isTrue();
            for(String privilege:List.of("TRUNCATE","REFERENCES","TRIGGER","MAINTAIN")) {
                f.admin.sql("grant "+privilege+" on pinpop.provider_place_images to pinpop_auth_runtime").update();
                assertThat(ready.isReady()).as(privilege).isFalse();
                f.admin.sql("revoke "+privilege+" on pinpop.provider_place_images from pinpop_auth_runtime").update();
                assertThat(ready.isReady()).isTrue();
            }
            f.admin.sql("create role image_fixture_grantee nologin").update();
            String[][] mutations={
                {"grant select on pinpop.provider_place_images to public","revoke select on pinpop.provider_place_images from public"},
                {"grant select on pinpop.provider_place_images to image_fixture_grantee","revoke select on pinpop.provider_place_images from image_fixture_grantee"},
                {"grant select on pinpop.provider_place_images to pinpop_auth_runtime with grant option","revoke grant option for select on pinpop.provider_place_images from pinpop_auth_runtime"},
                {"grant update(state) on pinpop.provider_place_images to pinpop_auth_runtime with grant option","revoke grant option for update(state) on pinpop.provider_place_images from pinpop_auth_runtime"},
                {"grant update(object_key) on pinpop.provider_place_images to pinpop_auth_runtime","revoke update(object_key) on pinpop.provider_place_images from pinpop_auth_runtime"},
                {"grant select(object_key) on pinpop.provider_place_images to pinpop_auth_runtime","revoke select(object_key) on pinpop.provider_place_images from pinpop_auth_runtime"},
                {"revoke insert on pinpop.provider_place_images from pinpop_auth_runtime","grant insert on pinpop.provider_place_images to pinpop_auth_runtime"},
                {"alter table pinpop.provider_place_images enable row level security","alter table pinpop.provider_place_images disable row level security"}
            };
            for(String[] mutation:mutations) {
                f.admin.sql(mutation[0]).update();assertThat(ready.isReady()).as(mutation[0]).isFalse();
                f.admin.sql(mutation[1]).update();assertThat(ready.isReady()).as(mutation[1]).isTrue();
            }
            f.provision();assertThat(ready.isReady()).isTrue();
        }
    }
    @Test void terminalRecoveryNeverCreatesAClaimOrAbortsALiveOrDifferentDeliveryAndPreservesCurrentImages() throws Exception {
        try(var f=new ImageDatabaseFixture()) {
            f.start(25);UUID place=f.seed(),delivery=UUID.randomUUID();var db=f.repository;
            assertThat(db.recoverExpired(place,delivery,Duration.ofSeconds(2))).isFalse();
            assertThat(f.admin.sql("select count(*) from pinpop.provider_place_image_state").query(Integer.class).single()).isZero();
            var old=db.claim(place,UUID.randomUUID()).orElseThrow();
            var asset=new JdbcImageRepositoryIntegrationTest().asset(1);
            assertThat(db.reserve(old,asset)).isTrue();assertThat(db.uploaded(old,asset.id())).isTrue();assertThat(db.finish(old,List.of(asset.id()),"COMPLETE")).isTrue();
            var live=db.claim(place,delivery).orElseThrow();
            assertThat(db.recoverExpired(place,delivery,Duration.ofSeconds(2))).isFalse();
            assertThat(db.recoverExpired(place,UUID.randomUUID(),Duration.ofSeconds(2))).isFalse();
            f.admin.sql("update pinpop.provider_place_image_runs set lease_until=clock_timestamp()-interval '1 second' where id=:id").param("id",live.id()).update();
            assertThat(db.recoverExpired(place,delivery,Duration.ofSeconds(2))).isTrue();
            assertThat(db.recoverExpired(place,delivery,Duration.ofSeconds(2))).isFalse();
            assertThat(db.claim(place,delivery)).isEmpty();
            assertThat(db.finish(live,List.of(),"NO_IMAGE")).isFalse();
            assertThat(db.current(List.of(place)).get(place).images()).extracting(ImageRepository.StoredAsset::id).containsExactly(asset.id());
            assertThat(f.admin.sql("select state from pinpop.provider_place_image_runs where id=:id").param("id",live.id()).query(String.class).single()).isEqualTo("ABANDONED");
            assertThat(f.admin.sql("select count(*) from pinpop.provider_place_image_runs").query(Integer.class).single()).isEqualTo(2);
            var newer=db.claim(place,UUID.randomUUID()).orElseThrow();
            assertThat(db.recoverExpired(place,delivery,Duration.ofSeconds(2))).isFalse();
            assertThat(f.admin.sql("select active_run_id from pinpop.provider_place_image_state where provider_place_fk=:p").param("p",place).query(UUID.class).single()).isEqualTo(newer.id());
        }
    }
}
