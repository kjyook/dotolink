package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec;
import com.pinpop.extractionjob.application.service.ExtractionJobService;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;

class TikTokAdmissionIntegrationTest {
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID EPOCH = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();

    @Test
    void offPreservesReplayWhileLegacyReadsExcludeTikTokBeforePagination() throws Exception {
        try (var db = new MapVisitPostgresFixture(54, MapVisitPostgresFixture.vectorImage())) {
            db.reset(OWNER);
            var keys = new InMemoryExtractionDigestKeys(Map.of("fixture", new byte[32]), "fixture");
            var cipher = new AesGcmExtractionDataCipher(Map.of("fixture", new byte[32]), "fixture", new SecureRandom());
            var currentEpoch = new java.util.concurrent.atomic.AtomicReference<>(EPOCH);
            var authority = new NaverResultAuthority() {
                public UUID currentEpoch(UUID owner, boolean producer) { return currentEpoch.get(); }
                public void requireMetadata(UUID owner, UUID epoch) {}
                public void require(UUID owner, UUID epoch, List<ExtractionJobWorkerStore.Right> rights, boolean producer) {}
            };
            var store = new JdbcExtractionJobStore(db.jdbc, db.tx, cipher, keys).withNaverAuthority(authority);
            var service = new ExtractionJobService(store, new NormalizeInstagramUrlService(),
                    new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),
                    Clock.systemUTC(), true, true).forNaver(authority, () -> true);
            var state = new JdbcTikTokAdmissionState(db.jdbc);
            String shortUrl = "https://vt.tiktok.com/fixture";
            UUID request = UUID.randomUUID();
            assertThat(state.enabled()).isFalse();
            assertThat(service.create(create(shortUrl, request, false))).isEqualTo(rejected(ExtractionJobUseCase.Reason.REQUEST_INVALID));
            assertThat(service.create(create(shortUrl, request, true))).isEqualTo(rejected(ExtractionJobUseCase.Reason.TIKTOK_ADMISSION_DISABLED));
            assertThat(db.count("extraction_jobs")).isZero();

            try (var flyway = new GenericContainer<>("flyway/flyway:13.0.0")
                    .withNetworkMode("container:" + db.postgres.getContainerId())
                    .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()), "/flyway/sql")
                    .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop", "-user=pinpop_migrator",
                            "-password=naver-flow-disposable", "-target=55", "migrate")
                    .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))) {
                flyway.start();
            }
            var provision = db.postgres.execInContainer("env", "PINPOP_AUTH_DB_PASSWORD=disposable-runtime-fixture",
                    "psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
            assertThat(provision.getExitCode()).withFailMessage(provision.getStderr()).isZero();
            assertThat(state.enabled()).isFalse();
            assertThat(service.create(create(shortUrl, request, true))).isEqualTo(rejected(ExtractionJobUseCase.Reason.TIKTOK_ADMISSION_DISABLED));
            assertThat(db.count("extraction_job_quotas")).isZero();
            assertThat(db.count("extraction_job_outbox")).isZero();

            setEnabled(db, true);
            assertThat(state.enabled()).isFalse();
            assertThat(service.create(create(shortUrl, request, true)))
                    .isEqualTo(rejected(ExtractionJobUseCase.Reason.TIKTOK_ADMISSION_DISABLED));
            db.admin.sql("update pinpop.place_runtime_state set producer_enabled=true where singleton").update();
            assertThat(state.enabled()).isTrue();
            db.admin.sql("alter table pinpop.extraction_jobs alter column source_platform drop default").update();
            assertThat(state.enabled()).isFalse();
            assertThat(service.create(create(shortUrl, request, true)))
                    .isEqualTo(rejected(ExtractionJobUseCase.Reason.TIKTOK_ADMISSION_DISABLED));
            assertThat(db.count("extraction_jobs")).isZero();
            db.admin.sql("alter table pinpop.extraction_jobs alter column source_platform set default 'INSTAGRAM'").update();
            assertThat(state.enabled()).isTrue();
            var instagram = (ExtractionJobUseCase.Found) service.create(create("https://www.instagram.com/p/ABCDE/", UUID.randomUUID(), false));
            var tiktok = (ExtractionJobUseCase.Found) service.create(create(shortUrl, request, true));
            assertThat(tiktok.accepted()).isTrue();
            assertThat(db.admin.sql("select source_platform from pinpop.extraction_jobs where id = :id")
                    .param("id", tiktok.job().jobId()).query(String.class).single()).isEqualTo("TIKTOK");
            assertThat(service.list(OWNER, 1, null).items()).extracting(job -> job.jobId()).containsExactly(instagram.job().jobId());
            assertThat(service.get(OWNER, tiktok.job().jobId())).isEqualTo(rejected(ExtractionJobUseCase.Reason.NOT_FOUND));
            assertThat(service.get(OWNER, tiktok.job().jobId(), true)).isInstanceOf(ExtractionJobUseCase.Found.class);
            var firstPage = service.list(OWNER, 1, null, true);
            assertThat(firstPage.items()).extracting(job -> job.jobId()).containsExactly(tiktok.job().jobId());
            assertThat(firstPage.nextCursor()).isNotNull();
            assertThat(service.list(OWNER, 1, firstPage.nextCursor()).failure())
                    .isEqualTo(ExtractionJobUseCase.Reason.REQUEST_INVALID);
            assertThat(service.list(OWNER, 1, firstPage.nextCursor(), true).items())
                    .extracting(job -> job.jobId()).containsExactly(instagram.job().jobId());
            assertThat(db.count("extraction_job_push_deliveries")).isZero();

            var notifications = new JdbcNaverExtractionNotificationService(db.jdbc,
                    new JdbcExtractionNotificationService(db.jdbc, db.tx, keys,
                            new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.NOTIFICATIONS_BY_OCCURRED_AT),
                            Clock.systemUTC(), (owner, session) -> com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
                            true), authority);
            assertThat(notifications.summary(OWNER).value().processingCount()).isOne();
            assertThat(notifications.summary(OWNER, true).value().processingCount()).isEqualTo(2);
            var notificationPage = notifications.list(OWNER, 1, null, true).value();
            assertThat(notificationPage.items()).extracting(item -> item.jobId()).containsExactly(tiktok.job().jobId());
            assertThat(notifications.list(OWNER, 1, notificationPage.nextCursor()).value().failure())
                    .isEqualTo(com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Reason.REQUEST_INVALID);
            assertThat(notifications.markRead(OWNER, tiktok.job().jobId(), 1))
                    .isEqualTo(com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Reason.NOT_FOUND);
            assertThat(notifications.markRead(OWNER, tiktok.job().jobId(), 1, true))
                    .isEqualTo(com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Reason.OK);

            var worker = new JdbcExtractionJobWorkerStore(db.jdbc, db.tx, cipher, keys,
                    tools.jackson.databind.json.JsonMapper.builder().build(), true);
            assertThat(worker.claim(tiktok.job().jobId())).isInstanceOf(ExtractionJobWorkerStore.Ignore.class);
            assertThat(worker.claim(5)).extracting(lease -> lease.jobId()).containsExactly(instagram.job().jobId());

            setEnabled(db, false);
            var replay = (ExtractionJobUseCase.Found) service.create(create(shortUrl + "/?share=1", request, true));
            assertThat(replay.accepted()).isTrue();
            assertThat(replay.job().jobId()).isEqualTo(tiktok.job().jobId());
            assertThat(service.create(create(shortUrl, request, false)))
                    .isEqualTo(rejected(ExtractionJobUseCase.Reason.IDEMPOTENCY_CONFLICT));
            assertThat(service.create(create(shortUrl, UUID.randomUUID(), false)))
                    .isEqualTo(rejected(ExtractionJobUseCase.Reason.REQUEST_INVALID));
            assertThat(service.create(create("https://vt.tiktok.com/other", request, true)))
                    .isEqualTo(rejected(ExtractionJobUseCase.Reason.IDEMPOTENCY_CONFLICT));
            assertThat(db.count("extraction_jobs")).isEqualTo(2);
            assertThat(db.count("extraction_job_outbox")).isEqualTo(2);
            assertRekeyPolicies(db, cipher, instagram.job().jobId(), tiktok.job().jobId());
            currentEpoch.set(UUID.randomUUID());
            assertThat(service.get(OWNER, tiktok.job().jobId()))
                    .isEqualTo(rejected(ExtractionJobUseCase.Reason.NOT_FOUND));
            assertThat(service.get(OWNER, tiktok.job().jobId(), true))
                    .isEqualTo(rejected(ExtractionJobUseCase.Reason.PLACE_DATA_EPOCH_EXPIRED));
            assertThat(notifications.markRead(OWNER, tiktok.job().jobId(), 1))
                    .isEqualTo(com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase.Reason.NOT_FOUND);
        }
    }

    @Test void overdueTikTokStillPostsAnInAppFailureWithoutAnyPushOrResumeToken() throws Exception {
        try (var db = new MapVisitPostgresFixture(55, MapVisitPostgresFixture.vectorImage())) {
            db.reset(OWNER);
            db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1,producer_enabled=true where singleton")
                    .param("epoch", EPOCH).update();
            db.admin.sql("""
                    insert into pinpop.auth_sessions(id,user_id,family_id,client_kind,status,created_at,confirmed_at,
                        last_refreshed_at,idle_expires_at,absolute_expires_at)
                    values(:id,:owner,:family,'NATIVE','ACTIVE',now()-interval '1 hour',now()-interval '1 hour',
                        now(),now()+interval '1 day',now()+interval '7 days')
                    """).param("id", SESSION).param("owner", OWNER).param("family", UUID.randomUUID()).update();
            var keys = new InMemoryExtractionDigestKeys(Map.of("fixture", new byte[32]), "fixture");
            var cipher = new AesGcmExtractionDataCipher(Map.of("fixture", new byte[32]), "fixture", new SecureRandom());
            var access = new JdbcNativeExtractionAccessService(db.jdbc, db.tx, cipher, keys,
                    (owner, session) -> com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
                    new SecureRandom(), "com.sm17.pinpop.example", "SANDBOX");
            var device = (NativeExtractionAccessUseCase.DeviceRegistered) access.putDevice(
                    new NativeExtractionAccessUseCase.PutDeviceCommand(OWNER, SESSION, UUID.randomUUID(), UUID.randomUUID(),
                        1, "IOS", "aabbccdd", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
            var authority = new NaverResultAuthority() {
                public UUID currentEpoch(UUID owner, boolean producer) { return EPOCH; }
                public void requireMetadata(UUID owner, UUID epoch) {}
                public void require(UUID owner, UUID epoch, List<ExtractionJobWorkerStore.Right> rights, boolean producer) {}
            };
            var store = new JdbcExtractionJobStore(db.jdbc, db.tx, cipher, keys).withNaverAuthority(authority);
            var service = new ExtractionJobService(store, new NormalizeInstagramUrlService(),
                    new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),
                    Clock.systemUTC(), true, true).forNaver(authority, () -> true);
            setEnabled(db, true);
            var tiktok = (ExtractionJobUseCase.Found) service.create(new ExtractionJobUseCase.CreateCommand(OWNER, SESSION,
                    "https://vt.tiktok.com/fixture", UUID.randomUUID(), device.deviceRegistrationId(),
                    ExtractionResultProfile.NAVER_V1, "neutral-v2", false, true));
            UUID job = tiktok.job().jobId();
            assertThat(db.admin.sql("select frozen_device_id from pinpop.extraction_jobs where id=:job")
                    .param("job", job).query(UUID.class).single()).isEqualTo(device.deviceRegistrationId());
            db.admin.sql("""
                    update pinpop.extraction_jobs set accepted_at=accepted_at-interval '16 minutes',
                        created_at=created_at-interval '16 minutes',processing_deadline_at=processing_deadline_at-interval '16 minutes',
                        expires_at=expires_at-interval '16 minutes',tombstone_expires_at=tombstone_expires_at-interval '16 minutes'
                    where id=:job
                    """).param("job", job).update();
            var worker = new JdbcExtractionJobWorkerStore(db.jdbc, db.tx, cipher, keys,
                    tools.jackson.databind.json.JsonMapper.builder().build(), true);
            assertThat(worker.failOverdue()).isOne();
            assertThat(db.admin.sql("select kind from pinpop.extraction_job_notifications where job_id=:job")
                    .param("job", job).query(String.class).single()).isEqualTo("FAILED");
            assertThat(db.count("extraction_job_push_deliveries")).isZero();
        }
    }

    private static void assertRekeyPolicies(MapVisitPostgresFixture db, AesGcmExtractionDataCipher oldCipher,
            UUID instagram, UUID tiktok) {
        UUID rights = UUID.randomUUID();
        db.admin.sql("""
                insert into pinpop.place_observation_rights
                    (id, owner_id, data_epoch, binding_digest, bindings, valid_until, retention_deadline, created_at)
                values (:id, :owner, :epoch, :digest, cast(:bindings as jsonb), now() + interval '2 days',
                    now() + interval '2 days', now())
                """).param("id", rights).param("owner", OWNER).param("epoch", EPOCH).param("digest", new byte[32])
                .param("bindings", """
                        [{"source":"NAVER_LOCAL","rightsProfileId":"fixture","rightsProfileDigest":"fixture",
                          "effectiveFieldAllowlist":["name"],"validUntil":"2099-01-01T00:00:00Z",
                          "retentionDeadline":"2099-01-01T00:00:00Z"}]
                        """).update();
        Instant observed = Instant.parse("2026-11-15T00:00:00Z");
        var right = new com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.Right(
                "NAVER_LOCAL", "fixture", "fixture", List.of("name"), observed.plusSeconds(86400), observed.plusSeconds(86400));
        byte[] tiktokPayload = """
                {"schemaVersion":"naver-source-durable.v4","source":{"platform":"TIKTOK"}}
                """.strip().getBytes(StandardCharsets.UTF_8);
        var naver = new com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.NaverData(
                EPOCH, tiktokPayload, 0, false, List.of(right));
        var tiktokEnvelope = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(
                new NaverResultEnvelopeCodec.Envelope("extraction-job-result-envelope.naver.v4", "NAVER_V1", naver,
                        null, null, null, observed));
        var channels = Map.of(instagram, "INSTAGRAM", tiktok, "TIKTOK");
        var payloads = Map.of(instagram, "synthetic encrypted result".getBytes(StandardCharsets.UTF_8), tiktok, tiktokEnvelope);
        var digests = Map.of(instagram, new byte[32], tiktok, NaverResultEnvelopeCodec.digest(tiktokEnvelope));
        for (var entry : channels.entrySet()) {
            UUID job = entry.getKey();
            byte[] aad = ExtractionEnvelopeAad.naverResult(OWNER, job, 1, digests.get(job), null, EPOCH, entry.getValue());
            var result = oldCipher.encrypt(payloads.get(job), aad);
            db.admin.sql("""
                    insert into pinpop.extraction_job_results
                        (job_id, owner_id, result_revision, result_digest, result_key_id, result_nonce,
                         result_ciphertext, original_observed_at, expires_at, created_at, result_profile, data_epoch, neutral_rights_id)
                    values (:job, :owner, 1, :digest, :key, :nonce, :ciphertext, now(), now() + interval '1 day',
                         now(), 'NAVER_V1', :epoch, :rights)
                    """).param("job", job).param("owner", OWNER).param("digest", digests.get(job))
                    .param("key", result.keyId()).param("nonce", result.nonce()).param("ciphertext", result.ciphertext())
                    .param("epoch", EPOCH).param("rights", rights).update();
        }
        var rotating = new AesGcmExtractionDataCipher(Map.of("fixture", new byte[32], "new", new byte[32]), "new", new SecureRandom());
        var rekey = new JdbcExtractionEnvelopeRekeyWorker(db.jdbc, db.tx, rotating, true);
        assertThat(rekey.rekeyOnce()).isEqualTo(2);
        assertThat(rekey.rekeyOnce()).isEqualTo(2);
        assertThat(rekey.rekeyOnce()).isZero();
        for (var entry : channels.entrySet()) {
            UUID job = entry.getKey();
            byte[] aad = ExtractionEnvelopeAad.naverResult(OWNER, job, 1, digests.get(job), null, EPOCH, entry.getValue());
            var renewed = db.admin.sql("select result_key_id, result_nonce, result_ciphertext from pinpop.extraction_job_results where job_id=:id")
                    .param("id", job).query((row, index) -> new com.pinpop.extractionjob.application.port.out.ExtractionDataCipher.Envelope(
                            row.getString(1), row.getBytes(2), row.getBytes(3))).single();
            assertThat(renewed.keyId()).isEqualTo("new");
            assertThat(rotating.decrypt(renewed, aad)).isEqualTo(payloads.get(job));
        }
    }

    private static void setEnabled(MapVisitPostgresFixture db, boolean enabled) {
        db.adminTx.executeWithoutResult(status -> {
            db.admin.sql("select pg_advisory_xact_lock(hashtextextended('pinpop.tiktok-admission-state.v1', 0))")
                    .query((row, index) -> true).single();
            db.admin.sql("update pinpop.tiktok_admission_state set enabled = :enabled")
                    .param("enabled", enabled).update();
        });
    }

    private static ExtractionJobUseCase.CreateCommand create(String url, UUID request, boolean tiktok) {
        return new ExtractionJobUseCase.CreateCommand(OWNER, SESSION, url, request, null,
                ExtractionResultProfile.NAVER_V1, "neutral-v2", false, tiktok);
    }

    private static ExtractionJobUseCase.Rejected rejected(ExtractionJobUseCase.Reason reason) {
        return new ExtractionJobUseCase.Rejected(reason);
    }
}
