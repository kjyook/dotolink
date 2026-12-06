package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.YoutubeAdmissionPolicy;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec;
import com.pinpop.extractionjob.application.service.ExtractionJobService;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobStore;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

class YoutubeRightsWithdrawalIntegrationTest {
    @Test void withdrawalPreservesPlaceAndUnrelatedSourcesAndRejectsUnscopedDeletion() throws Exception {
        try (var db = new MapVisitPostgresFixture(63, MapVisitPostgresFixture.vectorImage())) {
            var owner = UUID.randomUUID();
            var other = UUID.randomUUID();
            var epoch = UUID.randomUUID();
            var place = UUID.randomUUID();
            var card = UUID.randomUUID();
            var youtube = UUID.randomUUID();
            var otherYoutube = UUID.randomUUID();
            var instagram = UUID.randomUUID();
            db.reset(owner, other);
            var published = seedJobAndReceipt(db, owner, epoch);
            db.admin.sql("""
                    insert into pinpop.place_identities (id,owner_id,data_epoch,status,created_at,updated_at)
                    values (:place,:owner,:epoch,'PROVISIONAL',now(),now())
                    """).param("place", place).param("owner", owner).param("epoch", epoch).update();
            seedSource(db, owner, youtube, "YOUTUBE", "https://www.youtube.com/watch?v=TESTONLY001", "VIDEO", "YOUTUBE:TESTONLY001");
            seedSource(db, other, otherYoutube, "YOUTUBE", "https://www.youtube.com/watch?v=TESTONLY001", "VIDEO", "YOUTUBE:TESTONLY001");
            seedSource(db, owner, instagram, "INSTAGRAM", "https://www.instagram.com/p/ABCDEF/", "POST", null);
            db.adminTx.executeWithoutResult(transaction -> {
                db.admin.sql("""
                        insert into pinpop.user_place_cards (id,user_id,place_origin,storage_state,representative_source_id,
                          saved_at,last_saved_at,updated_at,revision,data_epoch,neutral_place_id,is_favorite)
                        values (:card,:owner,'NAVER','ACTIVE',:source,now(),now(),now(),1,:epoch,:place,true)
                        """).param("card", card).param("owner", owner).param("source", youtube)
                        .param("epoch", epoch).param("place", place).update();
                db.admin.sql("""
                        insert into pinpop.user_place_card_sources (card_id,source_id,user_id,place_origin,linked_at,
                          ai_annotation,data_epoch,neutral_place_id)
                        values (:card,:source,:owner,'NAVER',now(),
                          '{"schemaVersion":"saved-place-card-source-annotation.neutral.v1","origin":"USER_SELECTED"}',
                          :epoch,:place)
                        """).param("card", card).param("owner", owner).param("source", youtube)
                        .param("epoch", epoch).param("place", place).update();
            });
            db.postgres.copyFileToContainer(MountableFile.forHostPath(
                    Path.of("../scripts/infra/aws-prod/backend/withdraw-youtube-results.sql").toAbsolutePath()), "/tmp/withdraw.sql");

            db.admin.sql("update pinpop.youtube_admission_state set enabled=true where singleton").update();
            assertThat(runWithdrawal(db, owner, published, youtube)).isNotZero();
            db.admin.sql("update pinpop.youtube_admission_state set enabled=false where singleton").update();
            assertThat(runWithdrawal(db, owner, published, youtube, instagram)).isNotZero();
            assertThat(runWithdrawal(db, owner, published, youtube, otherYoutube)).isNotZero();
            assertThat(db.count("user_sources")).isEqualTo(3);
            assertThat(db.count("extraction_job_results")).isEqualTo(1);
            assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(1);
            assertThat(runWithdrawal(db, owner, published, youtube)).isZero();
            assertThat(runWithdrawal(db, owner, published, youtube)).isZero();

            assertThat(db.admin.sql("""
                    select s.platform from pinpop.user_place_cards c join pinpop.user_sources s
                    on s.id=c.representative_source_id where c.id=:card and c.is_favorite and c.neutral_place_id=:place
                    """).param("card", card).param("place", place).query(String.class).single()).isEqualTo("PINPOP_MAP");
            assertThat(db.admin.sql("select id from pinpop.user_sources where platform <> 'PINPOP_MAP'")
                    .query(UUID.class).list()).containsExactlyInAnyOrder(instagram, otherYoutube);
            assertThat(db.count("place_identities")).isEqualTo(1);
            assertThat(db.count("user_place_card_sources")).isEqualTo(1);
            assertThat(db.count("extraction_jobs")).isEqualTo(1);
            assertThat(db.count("extraction_job_results")).isZero();
            assertThat(db.count("saved_place_card_batch_requests")).isZero();
        }
    }

    private record Published(UUID job, UUID receipt) { }

    private static Published seedJobAndReceipt(MapVisitPostgresFixture db, UUID owner, UUID epoch) {
        db.admin.sql("update pinpop.place_runtime_state set producer_enabled=true where singleton").update();
        db.admin.sql("update pinpop.youtube_admission_state set enabled=true where singleton").update();
        var keys = new InMemoryExtractionDigestKeys(Map.of("fixture", new byte[32]), "fixture");
        var cipher = new AesGcmExtractionDataCipher(Map.of("fixture", new byte[32]), "fixture", new SecureRandom());
        var policy = new YoutubeAdmissionPolicy() {
            public boolean ready() { return true; }
            public boolean permits(UUID candidate, Instant acceptedAt) { return owner.equals(candidate); }
        };
        var authority = new NaverResultAuthority() {
            public UUID currentEpoch(UUID candidate, boolean producer) { return epoch; }
            public void requireMetadata(UUID candidate, UUID currentEpoch) { }
            public void require(UUID candidate, UUID currentEpoch, List<ExtractionJobWorkerStore.Right> rights, boolean produce) { }
        };
        var store = new JdbcExtractionJobStore(db.jdbc, db.tx, cipher, keys)
                .withNaverAuthority(authority).withYoutubeAdmission(() -> policy);
        var service = new ExtractionJobService(store, new NormalizeInstagramUrlService(),
                new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),
                Clock.systemUTC(), true, true).forNaver(authority, () -> true);
        var worker = new JdbcExtractionJobWorkerStore(db.jdbc, db.tx, cipher, keys, JsonMapper.builder().build(), true)
                .withNaverAuthority(authority).withYoutubeBudget(() -> true).withYoutubeSupport(true);
        var first = claim(service, worker, owner, "TESTONLY002");
        var empty = new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE, false, null, null);
        var checks = new AtomicInteger();
        assertThatThrownBy(() -> worker.completeYoutube(first, empty, () -> checks.getAndIncrement() == 0))
                .isInstanceOf(IllegalStateException.class).hasMessage("result publication authorization ended");
        assertThat(checks).hasValue(2);
        assertThat(db.admin.sql("select status from pinpop.extraction_jobs where id=:id")
                .param("id", first.jobId()).query(String.class).single()).isEqualTo("PROCESSING");
        worker.failAfterDispatch(first, com.pinpop.extractionjob.domain.ExtractionJobFailureCode.RETENTION_NOT_AUTHORIZED, false);

        var second = claim(service, worker, owner, "TESTONLY001");
        var right = new ExtractionJobWorkerStore.Right("NAVER_LOCAL", "fixture", "a".repeat(64), List.of("name"),
                second.expiresAt().plusSeconds(60), second.expiresAt().plusSeconds(60));
        byte[] projection = """
                {"schemaVersion":"naver-source-durable.youtube.v1","source":{"platform":"YOUTUBE"}}
                """.strip().getBytes(StandardCharsets.UTF_8);
        var data = new ExtractionJobWorkerStore.NaverData(epoch, projection, 0, false, List.of(right));
        assertThat(worker.completeYoutube(second, new ExtractionJobWorkerStore.Completion(
                ExtractionJobWorkerStore.Outcome.NO_CANDIDATE, false, null, null, null, data, null), () -> true)).isTrue();
        UUID receipt = UUID.randomUUID();
        assertThat(db.admin.sql("""
                insert into pinpop.saved_place_card_batch_requests
                  (id,user_id,idempotency_digest,request_fingerprint,created_at,completed_at,response_schema_version,data_epoch,neutral_rights_id,contract_profile)
                select :id,owner_id,sha256(uuid_send(:id)),sha256(uuid_send(:id)),now(),now(),
                  'saved-place-card-batch.youtube.v1',data_epoch,neutral_rights_id,'NAVER_V1'
                from pinpop.extraction_job_results where job_id=:job
                """).param("id", receipt).param("job", second.jobId()).update()).isEqualTo(1);
        return new Published(second.jobId(), receipt);
    }

    private static ExtractionJobWorkerStore.Lease claim(ExtractionJobService service, JdbcExtractionJobWorkerStore worker,
            UUID owner, String video) {
        var result = service.create(new ExtractionJobUseCase.CreateCommand(owner, UUID.randomUUID(),
                "https://www.youtube.com/watch?v=" + video, UUID.randomUUID(), null,
                ExtractionResultProfile.NAVER_V1, "neutral-v2", false, SocialSourceContract.SOCIAL_V2));
        assertThat(result).isInstanceOf(ExtractionJobUseCase.Found.class);
        var job = ((ExtractionJobUseCase.Found) result).job();
        var claim = worker.claim(job.jobId());
        assertThat(claim).isInstanceOf(ExtractionJobWorkerStore.Execute.class);
        var lease = ((ExtractionJobWorkerStore.Execute) claim).lease();
        assertThat(worker.markProviderDispatchStarted(lease)).isTrue();
        return lease;
    }

    private static void seedSource(MapVisitPostgresFixture db, UUID owner, UUID source, String platform, String url,
            String type, String event) {
        db.admin.sql("""
                insert into pinpop.user_sources (id,user_id,platform,normalized_url,resolved_content_type,source_event_key)
                values (:id,:owner,:platform,:url,:type,:event)
                """).param("id", source).param("owner", owner).param("platform", platform)
                .param("url", url).param("type", type).param("event", event).update();
    }

    private static long runWithdrawal(MapVisitPostgresFixture db, UUID owner, Published published, UUID... sources) throws Exception {
        String ids = "{" + String.join(",", java.util.Arrays.stream(sources).map(UUID::toString).toList()) + "}";
        return db.postgres.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator",
                "-d", "pinpop", "-v", "withdrawal_owner=" + owner, "-v", "withdrawal_jobs={" + published.job() + "}",
                "-v", "withdrawal_sources=" + ids, "-v", "withdrawal_receipts={" + published.receipt() + "}",
                "-f", "/tmp/withdraw.sql").getExitCode();
    }
}
