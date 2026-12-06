package com.pinpop.savedplacecard.bootstrap.query.imagesv1;

import static org.assertj.core.api.Assertions.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import com.pinpop.placeimage.application.port.in.*;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.application.service.PlaceImageService;
import com.pinpop.placeimage.bootstrap.database.*;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.placeimage.infrastructure.persistence.JdbcImageRepository;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.*;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Full Flyway V1..V25/runtime grants, one API connection and real encoded WebP with an object stub. */
class PlaceImageBatchDatabaseIntegrationTest {
    @Test void runtimeOwnerSnapshotReusesSharedAssetsWithNoCollectionAndNoSecondConnection() throws Exception {
        try (var database = new PlaceImageQueryDatabaseFixture()) {
            database.start(25);
            UUID place = database.seed(), emptyPlace = database.seed();
            UUID owner = owner(database), other = owner(database);
            UUID card = card(database, owner, place), otherCard = card(database, other, place);
            UUID emptyCard = card(database, owner, emptyPlace), personal = card(database, owner, null);
            HikariConfig poolConfig = new HikariConfig();
            poolConfig.setJdbcUrl(database.postgres.getJdbcUrl()); poolConfig.setUsername("pinpop_auth_runtime");
            poolConfig.setPassword("image-fixture-runtime"); poolConfig.setMaximumPoolSize(1); poolConfig.setMinimumIdle(0);
            poolConfig.setConnectionTimeout(500);
            try (var pool = new HikariDataSource(poolConfig); var codec = new ProcessImageCodec()) {
                JdbcClient jdbc = JdbcClient.create(pool); var manager = new JdbcTransactionManager(pool);
                var repository = new TransactionalImageRepository(new JdbcImageRepository(jdbc), manager);
                var calls = new AtomicInteger(); var uploads = new AtomicInteger();
                var stored = new java.util.HashMap<String, byte[]>();
                var collector = new PlaceImageService(repository, (uri, remaining) -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    int index = calls.incrementAndGet();
                    try {
                        var image = new BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB);
                        for (int x = 0; x < 32; x++) for (int y = 0; y < 24; y++) image.setRGB(x, y, index * 0x223344);
                        var bytes = new ByteArrayOutputStream(); ImageIO.write(image, "png", bytes);
                        return codec.encode(bytes.toByteArray(), remaining);
                    } catch (java.io.IOException failure) { throw new AssertionError(failure); }
                }, (key, bytes, remaining) -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    assertThat(new String(bytes, 0, 4, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("RIFF");
                    assertThat(new String(bytes, 8, 4, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("WEBP");
                    uploads.incrementAndGet(); stored.put(key, bytes.clone());
                });
                var candidates = java.util.stream.IntStream.rangeClosed(1, 3).mapToObj(index -> new PlaceImages.Candidate(
                        URI.create("https://source.example/image" + index + "?signature=query-sentinel"),
                        URI.create("https://source.example/page?signature=query-sentinel"), PlaceImages.Path.BODY, index)).toList();
                assertThat(collector.collect(place, UUID.randomUUID(), candidates).status()).isEqualTo(PlaceImages.Status.READY);
                assertThat(candidates).allSatisfy(candidate -> { assertThat(candidate.image()).isNull(); assertThat(candidate.sourcePage()).isNull(); });
                var reader = new PlaceImageService(repository,
                        (uri, remaining) -> { throw new AssertionError("query image fetch"); },
                        (key, bytes, remaining) -> { throw new AssertionError("query upload"); });
                PlaceImageReadiness readiness = () -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                    assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
                    assertThat(jdbc.sql("select current_setting('transaction_isolation')").query(String.class).single()).isEqualTo("repeatable read");
                    return new ImageDatabaseReadiness(jdbc).isReady();
                };
                var context = new WebApplicationContextRunner().withUserConfiguration(PlaceImageBatchConfiguration.class)
                        .withPropertyValues("pinpop.place-images.query-enabled=true", "pinpop.place-images.public-origin=https://images.example.test")
                        .withBean(JdbcClient.class, () -> jdbc).withBean(JdbcTransactionManager.class, () -> manager)
                        .withBean(PlaceImageQueryUseCase.class, () -> reader).withBean(PlaceImageReadiness.class, () -> readiness);
                int initialRuns = count(database, "provider_place_image_runs"), initialAssets = count(database, "provider_place_images");
                context.run(app -> {
                    assertThat(app).hasNotFailed(); var query = app.getBean(QueryPlaceImagesUseCase.class);
                    var own = (PlaceImageBatch.Found) query.query(new PlaceImageBatch.Query(owner, List.of(personal, card, emptyCard)));
                    assertThat(own.items()).extracting(PlaceImageBatch.Item::cardId).containsExactly(personal, card, emptyCard);
                    assertThat(own.items().get(0).status()).isEqualTo(PlaceImageBatch.Status.NOT_COLLECTED);
                    assertThat(own.items().get(1).images()).hasSize(3);
                    assertThat(own.items().get(2).status()).isEqualTo(PlaceImageBatch.Status.NOT_COLLECTED);
                    var shared = (PlaceImageBatch.Found) query.query(new PlaceImageBatch.Query(other, List.of(otherCard)));
                    assertThat(shared.items().getFirst().images()).isEqualTo(own.items().get(1).images());
                    for (var ids : List.of(List.of(otherCard), List.of(card, otherCard), List.of(UUID.randomUUID())))
                        assertThat(query.query(new PlaceImageBatch.Query(owner, ids))).isEqualTo(PlaceImageBatch.Rejected.NOT_FOUND);
                    String projection = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(own);
                    assertThat(projection).doesNotContain("query-sentinel", "source.example", "objectKey", "providerPlace", owner.toString());
                    assertThat(count(database, "provider_place_image_runs")).isEqualTo(initialRuns);
                    assertThat(count(database, "provider_place_images")).isEqualTo(initialAssets);
                    assertThat(calls).hasValue(3); assertThat(uploads).hasValue(3); assertThat(stored).hasSize(3);
                    // A later empty attempt retains the old set and remains observable as EMPTY.
                    assertThat(collector.collect(place, UUID.randomUUID(), List.of()).status()).isEqualTo(PlaceImages.Status.EMPTY);
                    var empty = (PlaceImageBatch.Found) query.query(new PlaceImageBatch.Query(owner, List.of(card)));
                    assertThat(empty.items().getFirst().status()).isEqualTo(PlaceImageBatch.Status.EMPTY);
                    assertThat(empty.items().getFirst().images()).isEqualTo(own.items().get(1).images());
                    database.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED', removed_at=clock_timestamp() where id=:id").param("id",card).update();
                    assertThat(query.query(new PlaceImageBatch.Query(owner, List.of(card)))).isEqualTo(PlaceImageBatch.Rejected.NOT_FOUND);
                });
            }
        }
    }
    @Test void defaultOffAndMissingCompositionNeverOpenDatabaseOrCreateWorkerResources() {
        JdbcClient jdbc = org.mockito.Mockito.mock(JdbcClient.class);
        new WebApplicationContextRunner().withUserConfiguration(PlaceImageBatchConfiguration.class)
                .withBean(JdbcClient.class, () -> jdbc).run(app -> {
                    assertThat(app).hasNotFailed();
                    assertThat(app).hasSingleBean(QueryPlaceImagesUseCase.class)
                            .hasSingleBean(com.pinpop.savedplacecard.api.query.imagesv1.PlaceImageBatchController.class);
                    assertThat(app.getBean(QueryPlaceImagesUseCase.class).query(new PlaceImageBatch.Query(UUID.randomUUID(),List.of(UUID.randomUUID()))))
                            .isEqualTo(PlaceImageBatch.Rejected.UNAVAILABLE);
                    org.mockito.Mockito.verifyNoInteractions(jdbc);
                    assertThat(app.getBeansOfType(ImageAssetProcessor.class)).isEmpty();
                    assertThat(app.getBeansOfType(ImageObjectStore.class)).isEmpty();
                });
        new WebApplicationContextRunner().withUserConfiguration(PlaceImageBatchConfiguration.class)
                .withPropertyValues("pinpop.place-images.query-enabled=true", "pinpop.place-images.public-origin=https://images.example.test")
                .run(app -> assertThat(app.getBean(QueryPlaceImagesUseCase.class).query(new PlaceImageBatch.Query(UUID.randomUUID(), List.of(UUID.randomUUID()))))
                        .isEqualTo(PlaceImageBatch.Rejected.UNAVAILABLE));
    }
    private static int count(PlaceImageQueryDatabaseFixture db, String table) {
        return db.admin.sql("select count(*) from pinpop." + table).query(Integer.class).single();
    }
    private static UUID owner(PlaceImageQueryDatabaseFixture db) {
        UUID id = UUID.randomUUID();
        db.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())").param("id",id).update(); return id;
    }
    private static UUID card(PlaceImageQueryDatabaseFixture db, UUID owner, UUID place) {
        UUID card = UUID.randomUUID(), source = UUID.randomUUID();
        var data = new org.springframework.jdbc.datasource.DriverManagerDataSource(db.postgres.getJdbcUrl(),db.postgres.getUsername(),db.postgres.getPassword());
        new TransactionTemplate(new JdbcTransactionManager(data)).executeWithoutResult(transaction -> {
            JdbcClient jdbc = JdbcClient.create(data);
            jdbc.sql("insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type) values(:id,:owner,'INSTAGRAM',:url,'POST')")
                    .param("id",source).param("owner",owner).param("url","https://www.instagram.com/p/" + source + "/").update();
            if (place != null) jdbc.sql("""
                    insert into pinpop.user_place_cards(id,user_id,provider_place_fk,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision)
                    values(:id,:owner,:place,'ACTIVE',:source,now(),now(),now(),1)
                    """).param("id",card).param("owner",owner).param("place",place).param("source",source).update();
            else jdbc.sql("""
                    insert into pinpop.user_place_cards(id,user_id,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,
                        place_origin,user_confirmed_draft_id,user_confirmed_name,user_confirmed_address,user_confirmed_longitude,user_confirmed_latitude,user_confirmed_at)
                    values(:id,:owner,'ACTIVE',:source,now(),now(),now(),1,'USER_CONFIRMED',:draft,'개인 장소','서울','127.000000000000000','37.500000000000000',now())
                    """).param("id",card).param("owner",owner).param("source",source).param("draft",UUID.randomUUID()).update();
            String origin = place == null ? "USER_CONFIRMED" : "KAKAO";
            String annotation = place == null ? "{\"schemaVersion\":\"saved-place-card-source-annotation.v3\",\"origin\":\"USER_CONFIRMED\"}"
                    : "{\"schemaVersion\":\"saved-place-card-source-annotation.v1\",\"captionPlaceName\":\"카페\"}";
            UUID snapshot = place == null ? null : jdbc.sql("select current_snapshot_id from pinpop.provider_places where id=:id").param("id",place).query(UUID.class).single();
            jdbc.sql("""
                    insert into pinpop.user_place_card_sources(card_id,source_id,user_id,provider_place_fk,provider_snapshot_id,linked_at,ai_annotation,place_origin)
                    values(:id,:source,:owner,:place,:snapshot,now(),cast(:annotation as jsonb),:origin)
                    """).param("id",card).param("source",source).param("owner",owner).param("place",place).param("snapshot",snapshot)
                    .param("annotation",annotation).param("origin",origin).update();
        }); return card;
    }
}
