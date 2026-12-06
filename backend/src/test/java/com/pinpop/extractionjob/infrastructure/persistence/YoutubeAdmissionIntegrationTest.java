package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase;
import com.pinpop.extractionjob.application.port.in.YoutubeAdmissionPolicy;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec;
import com.pinpop.extractionjob.application.service.ExtractionJobService;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static com.pinpop.extraction.application.port.in.SocialSourceContract.SOCIAL_V2;
import static com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;

class YoutubeAdmissionIntegrationTest {
    private static final String WATCH = "https://www.youtube.com/watch?v=DemoPlace5_";
    private static final String SHARE = "https://youtu.be/DemoPlace5_?t=10";

    @Test void preservesWireReplayAndFiltersOldJobAndNotificationReadersBeforePagination() throws Exception {
        try (var db = new MapVisitPostgresFixture(63, MapVisitPostgresFixture.vectorImage())) {
            UUID owner = UUID.randomUUID();
            UUID other = UUID.randomUUID();
            UUID epoch = UUID.randomUUID();
            db.reset(owner);
            var technicalReady = new AtomicBoolean();
            var policy = new YoutubeAdmissionPolicy() {
                public boolean ready() { return technicalReady.get(); }
                public boolean permits(UUID candidate, Instant now) { return owner.equals(candidate); }
            };
            var keys = new InMemoryExtractionDigestKeys(Map.of("fixture", new byte[32]), "fixture");
            var cipher = new AesGcmExtractionDataCipher(Map.of("fixture", new byte[32]), "fixture", new SecureRandom());
            var authority = new NaverResultAuthority() {
                public UUID currentEpoch(UUID candidate, boolean producer) { return epoch; }
                public void requireMetadata(UUID candidate, UUID currentEpoch) {}
                public void require(UUID candidate, UUID currentEpoch, List<ExtractionJobWorkerStore.Right> rights, boolean produce) {}
            };
            var store = new JdbcExtractionJobStore(db.jdbc, db.tx, cipher, keys)
                    .withNaverAuthority(authority).withYoutubeAdmission(() -> policy);
            var service = new ExtractionJobService(store, new NormalizeInstagramUrlService(),
                    new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),
                    Clock.systemUTC(), true, true).forNaver(authority, () -> true);
            UUID key = UUID.randomUUID();
            var gate = new JdbcYoutubeAdmissionState(db.jdbc);
            assertThat(gate.enabled()).isFalse();
            assertThat(service.create(command(owner, key, SHARE, SOCIAL_V2))).isEqualTo(rejected(FEATURE_UNAVAILABLE));
            db.admin.sql("update pinpop.place_runtime_state set producer_enabled=true where singleton").update();
            db.admin.sql("update pinpop.youtube_admission_state set enabled=true where singleton").update();
            assertThat(service.create(command(owner, key, SHARE, SOCIAL_V2))).isEqualTo(rejected(FEATURE_UNAVAILABLE));
            technicalReady.set(true);
            assertThat(service.create(command(other, key, SHARE, SOCIAL_V2))).isEqualTo(rejected(FEATURE_UNAVAILABLE));
            assertThat(service.create(command(owner, key, SHARE, SocialSourceContract.TIKTOK_V1))).isEqualTo(rejected(REQUEST_INVALID));
            assertThat(db.count("extraction_jobs")).isZero();

            var instagram = (ExtractionJobUseCase.Found) service.create(command(owner, UUID.randomUUID(),
                    "https://www.instagram.com/p/ABCDE/", SocialSourceContract.LEGACY));
            var youtube = (ExtractionJobUseCase.Found) service.create(command(owner, key, SHARE, SOCIAL_V2));
            var youtubeId = youtube.job().jobId();
            assertThat(db.admin.sql("select source_platform from pinpop.extraction_jobs where id=:id")
                    .param("id", youtubeId).query(String.class).single()).isEqualTo("YOUTUBE");
            assertThat(service.get(owner, youtubeId)).isEqualTo(rejected(NOT_FOUND));
            assertThat(service.get(owner, youtubeId, true)).isEqualTo(rejected(NOT_FOUND));
            assertThat(service.get(owner, youtubeId, SOCIAL_V2)).isInstanceOf(ExtractionJobUseCase.Found.class);
            var page = service.list(owner, 1, null, SOCIAL_V2);
            assertThat(page.nextCursor()).isNotNull();
            assertThat(page.items()).extracting(job -> job.jobId()).containsExactly(youtubeId);
            assertThat(service.list(owner, 1, page.nextCursor(), true).failure()).isEqualTo(REQUEST_INVALID);
            assertThat(service.list(owner, 1, page.nextCursor(), SOCIAL_V2).items())
                    .extracting(job -> job.jobId()).containsExactly(instagram.job().jobId());

            var notifications = new JdbcNaverExtractionNotificationService(db.jdbc,
                    new JdbcExtractionNotificationService(db.jdbc, db.tx, keys,
                            new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.NOTIFICATIONS_BY_OCCURRED_AT),
                            Clock.systemUTC(), (user, session) -> com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
                            true), authority);
            assertThat(notifications.summary(owner).value().processingCount()).isOne();
            assertThat(notifications.summary(owner, true).value().processingCount()).isOne();
            assertThat(notifications.summary(owner, SOCIAL_V2).value().processingCount()).isEqualTo(2);
            assertThat(notifications.markRead(owner, youtubeId, 1, true)).isEqualTo(ExtractionNotificationUseCase.Reason.NOT_FOUND);

            db.admin.sql("update pinpop.youtube_admission_state set enabled=false where singleton").update();
            var replay = (ExtractionJobUseCase.Found) service.create(command(owner, key, SHARE, SOCIAL_V2));
            assertThat(replay.job().jobId()).isEqualTo(youtubeId);
            assertThat(service.create(command(owner, key, WATCH, SOCIAL_V2))).isEqualTo(rejected(IDEMPOTENCY_CONFLICT));
            assertThat(service.create(command(owner, UUID.randomUUID(), SHARE, SOCIAL_V2))).isEqualTo(rejected(FEATURE_UNAVAILABLE));
            assertThat(db.count("extraction_jobs")).isEqualTo(2);
            assertRekeyAndPurge(db, cipher, keys, authority, owner, epoch, youtubeId, youtube.job().expiresAt());
        }
    }

    private static void assertRekeyAndPurge(MapVisitPostgresFixture db, AesGcmExtractionDataCipher cipher,
            InMemoryExtractionDigestKeys keys, NaverResultAuthority authority, UUID owner, UUID epoch, UUID job, Instant expiry) {
        var mapper = JsonMapper.builder().build();
        var observed = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var right = new ExtractionJobWorkerStore.Right("NAVER_LOCAL", "fixture", "fixture", List.of("name"),
                expiry.plusSeconds(60), expiry.plusSeconds(60));
        UUID rights = UUID.randomUUID();
        String bindings = mapper.writeValueAsString(List.of(right));
        db.admin.sql("""
                insert into pinpop.place_observation_rights
                    (id,owner_id,data_epoch,binding_digest,bindings,valid_until,retention_deadline,created_at)
                values (:id,:owner,:epoch,sha256(convert_to(:bindings,'UTF8')),cast(:bindings as jsonb),
                    :right_expiry,:right_expiry,now())
                """).param("id", rights).param("owner", owner).param("epoch", epoch).param("bindings", bindings)
                .param("right_expiry", right.validUntil().atOffset(ZoneOffset.UTC)).update();
        byte[] projection = """
                {"schemaVersion":"naver-source-durable.youtube.v1","source":{"platform":"YOUTUBE"}}
                """.strip().getBytes(StandardCharsets.UTF_8);
        var data = new ExtractionJobWorkerStore.NaverData(epoch, projection, 0, false, List.of(right));
        var completion = new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,
                false, null, null, null, data, null);
        byte[] result = NaverResultEnvelopeCodec.encode(completion, observed, "YOUTUBE");
        byte[] digest = NaverResultEnvelopeCodec.digest(result);
        byte[] aad = ExtractionEnvelopeAad.naverResult(owner, job, 1, digest, null, epoch, "YOUTUBE", expiry);
        assertThat(aad).isNotEqualTo(ExtractionEnvelopeAad.naverResult(owner, job, 1, digest, null, epoch, "YOUTUBE", expiry.plusSeconds(1)));
        var encrypted = cipher.encrypt(result, aad);
        db.admin.sql("""
                insert into pinpop.extraction_job_results
                    (job_id,owner_id,result_revision,result_digest,result_key_id,result_nonce,result_ciphertext,
                     original_observed_at,expires_at,created_at,result_profile,data_epoch,neutral_rights_id)
                values (:job,:owner,1,:digest,:key,:nonce,:body,:observed,:expiry,now(),'NAVER_V1',:epoch,:rights)
                """).param("job", job).param("owner", owner).param("digest", digest).param("key", encrypted.keyId())
                .param("nonce", encrypted.nonce()).param("body", encrypted.ciphertext())
                .param("observed", observed.atOffset(ZoneOffset.UTC)).param("expiry", OffsetDateTime.ofInstant(expiry, ZoneOffset.UTC))
                .param("epoch", epoch).param("rights", rights).update();
        var rotating = new AesGcmExtractionDataCipher(Map.of("fixture", new byte[32], "new", new byte[32]),
                "new", new SecureRandom());
        var rekey = new JdbcExtractionEnvelopeRekeyWorker(db.jdbc, db.tx, rotating, true);
        assertThat(rekey.rekeyOnce()).isPositive();
        assertThat(rekey.rekeyOnce()).isPositive();
        assertThat(rekey.rekeyOnce()).isZero();
        var renewed = db.admin.sql("select result_key_id,result_nonce,result_ciphertext from pinpop.extraction_job_results where job_id=:job")
                .param("job", job).query((row, index) -> new ExtractionDataCipher.Envelope(row.getString(1), row.getBytes(2), row.getBytes(3))).single();
        assertThat(renewed.keyId()).isEqualTo("new");
        assertThat(rotating.decrypt(renewed, aad)).isEqualTo(result);
        db.admin.sql("""
                update pinpop.extraction_jobs set accepted_at=accepted_at-interval '25 hours',
                    created_at=created_at-interval '25 hours',processing_deadline_at=processing_deadline_at-interval '25 hours',
                    expires_at=expires_at-interval '25 hours',tombstone_expires_at=tombstone_expires_at-interval '25 hours'
                where id=:job
                """).param("job", job).update();
        var worker = new JdbcExtractionJobWorkerStore(db.jdbc, db.tx, rotating, keys, mapper, true).withNaverAuthority(authority);
        assertThat(worker.sweepExpired()).isPositive();
        assertThat(db.count("extraction_job_results")).isZero();
        assertThat(db.admin.sql("select tombstoned_at is not null and url_ciphertext is null from pinpop.extraction_jobs where id=:job")
                .param("job", job).query(Boolean.class).single()).isTrue();
    }

    private static ExtractionJobUseCase.CreateCommand command(UUID owner, UUID key, String url, SocialSourceContract contract) {
        return new ExtractionJobUseCase.CreateCommand(owner, UUID.randomUUID(), url, key, null,
                ExtractionResultProfile.NAVER_V1, "neutral-v2", false, contract);
    }

    private static ExtractionJobUseCase.Rejected rejected(ExtractionJobUseCase.Reason reason) {
        return new ExtractionJobUseCase.Rejected(reason);
    }
}
