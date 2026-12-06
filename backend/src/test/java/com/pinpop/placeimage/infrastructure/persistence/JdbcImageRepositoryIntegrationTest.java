package com.pinpop.placeimage.infrastructure.persistence;

import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.domain.ImageMetadata;
import java.net.URI;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class JdbcImageRepositoryIntegrationTest {
    ImageRepository.PendingAsset asset(int order) {
        UUID id=UUID.randomUUID();var source=ImageMetadata.source(URI.create("https://source.example.org/path-token-secret?query-token-secret=1"));
        return new ImageRepository.PendingAsset(id,"place-images/v1/"+id+".webp",source.origin(),source.digest(),"BODY",order,1280,960,20000,ImageMetadata.hash(new byte[]{(byte)order}));
    }
    void upload(ImageRepository db,ImageRepository.Claim c,ImageRepository.PendingAsset a){assertThat(db.reserve(c,a)).isTrue();assertThat(db.uploaded(c,a.id())).isTrue();}
    @Test void upgradeRepeatAtomicReplaceFencingOrphansAndLeastPrivilege() throws Exception {
        try(var fixture=new ImageDatabaseFixture()) {
            fixture.start(24);UUID place=fixture.seed();
            assertThat(new com.pinpop.placeimage.bootstrap.database.ImageDatabaseReadiness(org.springframework.jdbc.core.simple.JdbcClient.create(fixture.runtime)).isReady()).isFalse();
            assertThat(fixture.admin.sql("select to_regclass('pinpop.provider_place_images') is null").query(Boolean.class).single()).isTrue();
            fixture.migrate(25);fixture.provision();fixture.migrate(25);fixture.provision();fixture.catalog();
            assertThat(new com.pinpop.placeimage.bootstrap.database.ImageDatabaseReadiness(org.springframework.jdbc.core.simple.JdbcClient.create(fixture.runtime)).isReady()).isTrue();
            assertThat(fixture.admin.sql("select count(*) from public.flyway_schema_history where success").query(Integer.class).single()).isEqualTo(25);
            var db=fixture.repository;assertThat(db.current(List.of(place)).get(place).status()).isEqualTo(ImageRepository.ReadState.NOT_COLLECTED);UUID delivery=UUID.randomUUID();var first=db.claim(place,delivery).orElseThrow();
            assertThat(db.claim(place,UUID.randomUUID())).isEmpty();
            assertThat(db.current(List.of(place)).get(place).status()).isEqualTo(ImageRepository.ReadState.PENDING);
            var a=asset(1);upload(db,first,a);assertThat(db.current(List.of(place)).get(place).images()).isEmpty();
            assertThat(db.finish(first,List.of(a.id()),"COMPLETE")).isTrue();
            assertThat(db.current(List.of(place)).get(place).images()).extracting(x->x.id()).containsExactly(a.id());
            assertThat(db.claim(place,delivery)).isEmpty();
            var empty=db.claim(place,UUID.randomUUID()).orElseThrow();assertThat(db.finish(empty,List.of(),"NO_IMAGE")).isTrue();
            assertThat(db.current(List.of(place)).get(place).images()).extracting(x->x.id()).containsExactly(a.id());
            assertThat(db.current(List.of(place)).get(place).status()).isEqualTo(ImageRepository.ReadState.EMPTY);
            var failed=db.claim(place,UUID.randomUUID()).orElseThrow();
            assertThat(db.finish(failed,List.of(),"TRANSPORT")).isTrue();
            assertThat(db.current(List.of(place)).get(place).status()).isEqualTo(ImageRepository.ReadState.FAILED);
            assertThat(db.current(List.of(place)).get(place).images()).extracting(x->x.id()).containsExactly(a.id());
            var older=db.claim(place,UUID.randomUUID()).orElseThrow();var orphan=asset(2);upload(db,older,orphan);
            fixture.admin.sql("update pinpop.provider_place_image_runs set lease_until=clock_timestamp()-interval '1 second' where id=:r").param("r",older.id()).update();
            assertThat(db.current(List.of(place)).get(place).status()).isEqualTo(ImageRepository.ReadState.FAILED);
            var newer=db.claim(place,UUID.randomUUID()).orElseThrow();assertThat(newer.fence()).isGreaterThan(older.fence());
            assertThat(db.finish(older,List.of(orphan.id()),"COMPLETE")).isFalse();
            var b=asset(1);var c=asset(2);upload(db,newer,b);upload(db,newer,c);
            assertThatThrownBy(()->db.finish(newer,List.of(b.id(),UUID.randomUUID()),"COMPLETE")).isInstanceOf(ImageFailure.class);
            assertThat(db.current(List.of(place)).get(place).images()).extracting(x->x.id()).containsExactly(a.id());
            assertThat(db.finish(newer,List.of(b.id(),c.id()),"COMPLETE")).isTrue();
            assertThat(db.current(List.of(place)).get(place).images()).extracting(x->x.id()).containsExactly(b.id(),c.id());
            assertThat(fixture.admin.sql("select count(*) from pinpop.provider_place_images i join pinpop.provider_place_image_state s on s.provider_place_fk=i.provider_place_fk where i.run_id<>s.current_run_id").query(Integer.class).single()).isEqualTo(2);
            String stored=fixture.admin.sql("select string_agg(row_to_json(i)::text,',') from pinpop.provider_place_images i").query(String.class).single();
            assertThat(stored).doesNotContain("path-token-secret","query-token-secret","https://images.");
            var runtime=org.springframework.jdbc.core.simple.JdbcClient.create(fixture.runtime);
            assertThatThrownBy(()->runtime.sql("update pinpop.provider_place_images set source_origin=source_origin where false").update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(()->runtime.sql("delete from pinpop.provider_place_images where false").update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(()->db.claim(UUID.randomUUID(),UUID.randomUUID())).isInstanceOf(ImageFailure.class);
        }
    }
    @Test void freshMigrationAndDuplicateContentConstraint() throws Exception {
        try(var fixture=new ImageDatabaseFixture()) {
            fixture.start(25);fixture.catalog();var db=fixture.repository;UUID place=fixture.seed();var claim=db.claim(place,UUID.randomUUID()).orElseThrow();
            var a=asset(1);upload(db,claim,a);var b=asset(2);
            var duplicate=new ImageRepository.PendingAsset(b.id(),b.objectKey(),b.sourceOrigin(),b.sourceDigest(),b.selectionPath(),2,b.width(),b.height(),b.bytes(),a.contentHash());
            assertThat(db.reserve(claim,duplicate)).isTrue();
            assertThatThrownBy(()->db.uploaded(claim,duplicate.id())).isInstanceOf(ImageFailure.class);
            assertThat(db.finish(claim,List.of(a.id()),"COMPLETE")).isTrue();
            assertThat(db.current(List.of(place)).get(place).images()).hasSize(1);
            var readiness=new com.pinpop.placeimage.bootstrap.database.ImageDatabaseReadiness(org.springframework.jdbc.core.simple.JdbcClient.create(fixture.runtime));
            assertThat(readiness.isReady()).isTrue();
            fixture.admin.sql("revoke update(state) on pinpop.provider_place_images from pinpop_auth_runtime").update();
            assertThat(readiness.isReady()).isFalse();
            fixture.admin.sql("grant update(state) on pinpop.provider_place_images to pinpop_auth_runtime").update();
            assertThat(readiness.isReady()).isTrue();
            fixture.admin.sql("grant update(source_origin) on pinpop.provider_place_images to pinpop_auth_runtime").update();
            assertThat(readiness.isReady()).isFalse();
            fixture.admin.sql("revoke update(source_origin) on pinpop.provider_place_images from pinpop_auth_runtime").update();
            assertThat(readiness.isReady()).isTrue();
            fixture.admin.sql("alter table pinpop.provider_place_images drop constraint provider_place_images_byte_count_check").update();
            assertThat(readiness.isReady()).isFalse();
            assertThatThrownBy(fixture::provision).isInstanceOf(AssertionError.class).hasMessageContaining("V25 image shape mismatch");
        }
    }
    @Test void bootstrapTransactionsCommitBetweenObjectOperationsAndReleaseCandidates() throws Exception {
        try (var fixture = new ImageDatabaseFixture()) {
            fixture.start(25);
            UUID place = fixture.seed();
            var candidate = new com.pinpop.placeimage.application.port.in.PlaceImages.Candidate(
                URI.create("https://images.example.org/transient-secret.jpg?signature=sentinel"),
                URI.create("https://source.example.org/path-token-secret?signature=sentinel"),
                com.pinpop.placeimage.application.port.in.PlaceImages.Path.BODY, 1);
            var service = new com.pinpop.placeimage.application.service.PlaceImageService(fixture.repository, (uri, budget) -> {
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(fixture.admin.sql("select count(*) from pinpop.provider_place_image_runs where state='PROCESSING'").query(Integer.class).single()).isEqualTo(1);
                return new ImageCodec.Encoded(new byte[]{1}, 1, 1);
            }, (key, bytes, budget) -> {
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(fixture.admin.sql("select count(*) from pinpop.provider_place_images where state='RESERVED'").query(Integer.class).single()).isEqualTo(1);
            });
            assertThat(service.collect(place, UUID.randomUUID(), List.of(candidate)).count()).isEqualTo(1);
            assertThat(candidate.image()).isNull();
            assertThat(candidate.sourcePage()).isNull();
            assertThat(fixture.repository.current(List.of(place)).get(place).images()).hasSize(1);
        }
    }

    @Test void duplicateExpiredDeliveryRecoversOnlyStateAndPreservesOldImages() throws Exception {
        try (var fixture = new ImageDatabaseFixture()) {
            fixture.start(25); UUID place = fixture.seed(); var db = fixture.repository;
            var original = db.claim(place, UUID.randomUUID()).orElseThrow();
            var old = asset(1); upload(db, original, old);
            assertThat(db.finish(original, List.of(old.id()), "COMPLETE")).isTrue();
            UUID delivery = UUID.randomUUID();
            var interrupted = db.claim(place, delivery).orElseThrow();
            var orphan = asset(2); upload(db, interrupted, orphan);
            fixture.admin.sql("update pinpop.provider_place_image_runs set lease_until=clock_timestamp()-interval '1 second' where id=:id")
                .param("id", interrupted.id()).update();
            assertThat(db.claim(place, delivery)).isEmpty();
            assertThat(db.claim(place, delivery)).isEmpty();
            assertThat(fixture.admin.sql("select state from pinpop.provider_place_image_runs where id=:id")
                .param("id", interrupted.id()).query(String.class).single()).isEqualTo("ABANDONED");
            assertThat(fixture.admin.sql("select active_run_id is null from pinpop.provider_place_image_state where provider_place_fk=:p")
                .param("p", place).query(Boolean.class).single()).isTrue();
            assertThat(fixture.admin.sql("select count(*) from pinpop.provider_place_image_runs where delivery_id=:id")
                .param("id", delivery).query(Integer.class).single()).isEqualTo(1);
            assertThat(db.current(List.of(place)).get(place).status()).isEqualTo(ImageRepository.ReadState.FAILED);
            assertThat(db.current(List.of(place)).get(place).images()).extracting(ImageRepository.StoredAsset::id).containsExactly(old.id());
            assertThat(db.finish(interrupted, List.of(orphan.id()), "COMPLETE")).isFalse();
        }
    }

    @Test void laterPersistenceFailureLeavesUploadedObjectsUnreferencedInsteadOfReplacingCurrent() throws Exception {
        try (var fixture = new ImageDatabaseFixture()) {
            fixture.start(25); UUID place = fixture.seed(); var db = fixture.repository;
            var original = db.claim(place, UUID.randomUUID()).orElseThrow();
            var old = asset(1); upload(db, original, old);
            assertThat(db.finish(original, List.of(old.id()), "COMPLETE")).isTrue();
            for (boolean failReserve : List.of(true, false)) {
                var failed = new ImageRepository() {
                    int reservations, confirmations;
                    public Optional<Claim> claim(UUID p, UUID d, java.time.Duration b) { return db.claim(p,d,b); }
                    public boolean reserve(Claim c, PendingAsset a, java.time.Duration b) {
                        if (++reservations == 2 && failReserve) throw new ImageFailure(ImageFailure.Reason.PERSISTENCE);
                        return db.reserve(c,a,b);
                    }
                    public boolean uploaded(Claim c, UUID a, java.time.Duration b) {
                        if (++confirmations == 2 && !failReserve) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
                        return db.uploaded(c,a,b);
                    }
                    public boolean finish(Claim c, List<UUID> a, String reason, java.time.Duration b) { return db.finish(c,a,reason,b); }
                    public Map<UUID,Current> current(Collection<UUID> p) { return db.current(p); }
                };
                var fetched = new java.util.concurrent.atomic.AtomicInteger();
                var uploaded = new ArrayList<String>();
                var service = new com.pinpop.placeimage.application.service.PlaceImageService(failed,
                    (uri, budget) -> new ImageCodec.Encoded(new byte[]{(byte) fetched.incrementAndGet()}, 1, 1),
                    (key, bytes, budget) -> uploaded.add(key));
                var candidates = java.util.stream.IntStream.rangeClosed(1,3).mapToObj(i ->
                    new com.pinpop.placeimage.application.port.in.PlaceImages.Candidate(
                        URI.create("https://images.example.org/transient-secret/"+i+"?signature=sentinel"),
                        URI.create("https://source.example.org/transient-secret"),
                        com.pinpop.placeimage.application.port.in.PlaceImages.Path.BODY,i)).toList();
                var result = service.collect(place, UUID.randomUUID(), candidates);
                assertThat(result.status()).isEqualTo(com.pinpop.placeimage.application.port.in.PlaceImages.Status.FAILED);
                assertThat(result.count()).isZero(); assertThat(fetched).hasValue(2);
                assertThat(uploaded).hasSize(failReserve ? 1 : 2);
                assertThat(db.current(List.of(place)).get(place).images()).extracting(ImageRepository.StoredAsset::id).containsExactly(old.id());
                assertThat(db.current(List.of(place)).get(place).status()).isEqualTo(ImageRepository.ReadState.FAILED);
                for (String key : uploaded) assertThat(fixture.admin.sql("""
                    select count(*) from pinpop.provider_place_images i join pinpop.provider_place_image_state s
                    on i.provider_place_fk=s.provider_place_fk where i.object_key=:key and i.run_id<>s.current_run_id
                    """).param("key",key).query(Integer.class).single()).isEqualTo(1);
                assertThat(candidates).allSatisfy(candidate -> {
                    assertThat(candidate.image()).isNull(); assertThat(candidate.sourcePage()).isNull();
                });
            }
        }
    }

}
