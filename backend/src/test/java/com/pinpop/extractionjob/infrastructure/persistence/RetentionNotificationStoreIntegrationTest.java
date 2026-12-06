package com.pinpop.extractionjob.infrastructure.persistence;

import static com.pinpop.extractionjob.application.port.in.RetentionNotificationUseCases.*;
import static com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase.Outcome.*;
import static com.pinpop.extractionjob.domain.RetentionNotificationPolicy.*;
import static org.assertj.core.api.Assertions.*;

import com.pinpop.auth.application.service.operator.OperatorAuthorityService;
import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase.Claim;
import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase.Submission;
import com.pinpop.auth.infrastructure.operator.JdbcOperatorAuthorityStore;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.savedplacecard.application.service.query.RetentionSavedPlaceService;
import com.pinpop.savedplacecard.domain.RetentionSavedPlace;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;
import com.pinpop.savedplacecard.application.port.in.query.ReadRetentionSavedPlaceUseCase;
import java.util.Optional;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRetentionSavedPlaces;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRetentionSavedPlaces.LibraryProfile;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.temporal.TemporalAdjusters;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;

class RetentionNotificationStoreIntegrationTest {
    private static final String BUNDLE = "com.fixture.retention";
    private static MapVisitPostgresFixture db;
    private final AtomicReference<Instant> clock = new AtomicReference<>();
    private final ExtractionDataCipher cipher = new AesGcmExtractionDataCipher(Map.of("test", new byte[32]),
        "test", new SecureRandom());
    private JdbcRetentionNotificationStore store;

    @BeforeAll
    static void start() throws Exception {
        db = new MapVisitPostgresFixture(60, MapVisitPostgresFixture.vectorImage());
    }

    @AfterAll
    static void stop() {
        if (db != null) db.close();
    }

    @BeforeEach
    void reset() {
        db.admin.sql("truncate pinpop.retention_notification_weekly_runs, pinpop.retention_notification_operator_batches cascade").update();
        db.reset();
        var friday = date(Instant.now()).with(TemporalAdjusters.previousOrSame(DayOfWeek.FRIDAY));
        Instant opening = time(friday, 15);
        this.clock.set(opening.isAfter(Instant.now()) ? time(friday.minusWeeks(1), 15) : opening);
        this.store = new JdbcRetentionNotificationStore(db.jdbc,
            new OperatorAuthorityService(new JdbcOperatorAuthorityStore(db.jdbc)),
            new RetentionSavedPlaceService(new JdbcRetentionSavedPlaces(db.jdbc, LibraryProfile.neutral(true))), this.cipher, BUNDLE, "SANDBOX",
            "fixture-terms", "fixture-privacy", this.clock::get);
    }

    @Test
    void freezesThousandRecipientsAcrossWorkersAndReclaimsPreSendLeasesOnSaturday() {
        seedMany(1000);
        Instant friday = this.clock.get();
        transactional(() -> {
            this.store.snapshot(date(friday), friday);
            return null;
        });
        seedMany(1001);
        transactional(() -> {
            this.store.snapshot(date(friday), friday);
            return null;
        });
        assertThat(db.count("retention_notification_weekly_runs")).isEqualTo(1);
        assertThat(db.count("retention_notification_deliveries")).isEqualTo(1000);
        var first = transactional(() -> claim(friday, friday));
        var second = transactional(() -> claim(friday, friday));
        assertThat(first).hasSize(12);
        assertThat(second).hasSize(12).noneMatch(claim -> first.stream().anyMatch(other -> other.id().equals(claim.id())));
        var saturday = time(date(friday).plusDays(1), 11);
        this.clock.set(saturday);
        transactional(() -> {
            this.store.maintain(saturday);
            return null;
        });
        assertThat(transactional(() -> claim(saturday, friday))).hasSize(12);
        assertThat(transactional(() -> claim(time(date(friday).plusDays(1), 17), friday))).isEmpty();
    }

    @Test
    void sharesDailySlotAndResolvesOnlyTheAcceptedDeviceAndGeneration() {
        UUID operator = UUID.randomUUID();
        var device = seedSingle(operator);
        grant(operator);
        Instant friday = this.clock.get();
        Instant startAt = friday.minusSeconds(6 * 3600);
        transactional(() -> {
            this.store.snapshot(date(friday), friday);
            return null;
        });
        var preview = transactional(() -> this.store.preview(operator, Audience.SELF_TEST, "테스트", "공지"));
        var key = JdbcRetentionNotificationStore.digest("receipt-test".getBytes(StandardCharsets.US_ASCII));
        var batch = transactional(() -> this.store.confirm(operator, preview.previewId(), key));
        assertThat(batch.queued()).isEqualTo(1);
        var replay = transactional(() -> this.store.confirm(operator, preview.previewId(), key));
        assertThat(replay.receipt()).isEqualTo(batch.receipt());
        assertThat(replay.queued()).isZero();

        var claims = transactional(() -> claim(friday, startAt));
        assertThat(claims).hasSize(2);
        var started = transactional(() -> begin(claims.getFirst(), startAt)).orElseThrow();
        assertThat(started.operator()).isFalse();
        assertThat(started.body()).isEqualTo("장소를 저장해봐요!");
        var digest = JdbcRetentionNotificationStore.digest(Base64.getUrlDecoder().decode(started.locator()));
        var mismatch = UUID.randomUUID();
        assertThatThrownBy(() -> transactional(() -> this.store.resolve(operator, mismatch, digest)))
            .isInstanceOf(Failure.class);
        assertThat(transactional(() -> begin(claims.getLast(), startAt))).isEmpty();

        transactional(() -> {
            this.store.finish(started, ACCEPTED, null);
            return null;
        });
        var resolved = transactional(() -> this.store.resolve(operator, device.installation(), digest));
        assertThat(resolved.destination()).isEqualTo(Destination.APP_HOME);
        assertThat(resolved.firstOpen()).isTrue();
        assertThat(transactional(() -> this.store.resolve(operator, device.installation(), digest)).firstOpen()).isFalse();
        assertThat(transactional(() -> this.store.batches(operator)))
            .singleElement().satisfies(item -> assertThat(item.skippedCount()).isEqualTo(1));

        db.admin.sql("update pinpop.native_notification_devices set client_generation = 2 where owner_id = :owner")
            .param("owner", operator).update();
        assertThatThrownBy(() -> transactional(() -> this.store.resolve(operator, device.installation(), digest)))
            .isInstanceOf(Failure.class);
    }

    @Test
    void checksAdminAuthorityAndDoesNotPartiallyAcceptTheFiveHundredAndFirstRecipient() {
        UUID operator = UUID.randomUUID();
        seedSingle(operator);
        assertThatThrownBy(() -> transactional(() -> this.store.preview(operator, Audience.REGISTERED, "공지", "본문")))
            .isInstanceOfSatisfying(Failure.class, failure -> assertThat(failure.problem()).isEqualTo(Problem.FORBIDDEN));
        grant(operator);
        seedMany(499);
        var preview = transactional(() -> this.store.preview(operator, Audience.REGISTERED, "공지", "본문"));
        assertThat(preview.recipientCount()).isEqualTo(500);
        seedMany(500);
        assertThatThrownBy(() -> transactional(() -> this.store.preview(operator, Audience.REGISTERED, "공지", "본문")))
            .isInstanceOfSatisfying(Failure.class, failure -> assertThat(failure.problem()).isEqualTo(Problem.RECIPIENT_COUNT));
        var receipt = transactional(() -> this.store.confirm(operator, preview.previewId(), new byte[32]));
        assertThat(receipt.receipt().batchId()).isNotNull();
        assertThat(db.count("retention_notification_deliveries")).isEqualTo(500);
    }


    @Test
    void replicaWithOperatorClaimYieldsToAlreadyClaimedWeeklyDelivery() {
        UUID owner = UUID.randomUUID();
        seedSingle(owner);
        grant(owner);
        Instant friday = this.clock.get();
        Instant enabledSince = friday.minusSeconds(6 * 3600);
        transactional(() -> {
            this.store.snapshot(date(friday), friday);
            return null;
        });
        var preview = transactional(() -> this.store.preview(owner, Audience.SELF_TEST, "공지", "안내"));
        transactional(() -> this.store.confirm(owner, preview.previewId(), new byte[32]));

        var claims = transactional(() -> claim(friday, enabledSince));
        assertThat(claims).hasSize(2);
        assertThat(transactional(() -> begin(claims.getLast(), enabledSince))).isEmpty();
        var weekly = transactional(() -> begin(claims.getFirst(), enabledSince)).orElseThrow();
        assertThat(weekly.operator()).isFalse();
    }

    @Test
    void defersWeeklyWhenManualUsesFridayAndRetriesOnlyOnceInTheSaturdayWindow() {
        UUID operator = UUID.randomUUID();
        seedSingle(operator);
        grant(operator);
        Instant friday = this.clock.get();
        Instant enabledSince = friday.minusSeconds(6 * 3600);
        Instant beforeWeekly = friday.minusSeconds(60);
        this.clock.set(beforeWeekly);

        var preview = transactional(() -> this.store.preview(operator, Audience.SELF_TEST, "공지", "안내"));
        transactional(() -> this.store.confirm(operator, preview.previewId(), new byte[32]));
        var operatorClaim = transactional(() -> claim(beforeWeekly, enabledSince)).getFirst();
        var manual = transactional(() -> begin(operatorClaim, enabledSince)).orElseThrow();
        assertThat(manual.operator()).isTrue();
        assertThat(transactional(() -> this.store.finish(manual, ACCEPTED, null))).isTrue();

        this.clock.set(friday);
        transactional(() -> {
            this.store.snapshot(date(friday), friday);
            return null;
        });
        var weekly = transactional(() -> claim(friday, enabledSince)).getFirst();
        assertThat(transactional(() -> begin(weekly, enabledSince))).isEmpty();
        assertThat(transactional(() -> claim(friday, enabledSince))).isEmpty();

        Instant saturday = time(date(friday).plusDays(1), 11);
        this.clock.set(saturday);
        var first = transactional(() -> claim(saturday, enabledSince)).getFirst();
        var initial = transactional(() -> begin(first, enabledSince)).orElseThrow();
        assertThat(initial.operator()).isFalse();
        Instant retry = saturday.plusSeconds(75);
        assertThat(transactional(() -> this.store.finish(initial, RETRY, retry))).isTrue();
        assertThat(transactional(() -> claim(retry.minusSeconds(1), enabledSince))).isEmpty();
        this.clock.set(retry);
        var second = transactional(() -> claim(retry, enabledSince)).getFirst();
        var last = transactional(() -> begin(second, enabledSince)).orElseThrow();
        assertThat(transactional(() -> this.store.finish(last, RETRY, retry.plusSeconds(60)))).isTrue();
        assertThat(transactional(() -> claim(retry.plusSeconds(180), enabledSince))).isEmpty();
        assertThat(db.admin.sql("""
            select status from pinpop.retention_notification_deliveries where id = :id
            """).param("id", second.id()).query(String.class).single()).isEqualTo("FAILED");
    }

    @Test
    void recommendsLatestVisibleCardAndFallsBackAfterRemovalWithoutUsingPrivateName() {
        UUID owner = UUID.randomUUID();
        var device = seedSingle(owner);
        Instant friday = this.clock.get();
        Instant older = friday.minusSeconds(45L * 86400);
        var cards = new JdbcRetentionSavedPlaces(db.jdbc, LibraryProfile.neutral(true));
        UUID first = privateCard(owner, "first", older);
        assertThat(cards.latest(owner).orElseThrow().cardId()).isEqualTo(first);
        UUID second = privateCard(owner, "second", older);
        UUID expected = first.toString().compareTo(second.toString()) > 0 ? first : second;
        assertThat(cards.latest(owner).orElseThrow().cardId()).isEqualTo(expected);
        assertThat(cards.latest(UUID.randomUUID())).isEmpty();

        transactional(() -> {
            this.store.snapshot(date(friday), friday);
            return null;
        });
        var claim = transactional(() -> claim(friday, friday)).getFirst();
        var sent = transactional(() -> begin(claim, friday)).orElseThrow();
        assertThat(sent.body()).isEqualTo("이번 주말에 저장한 장소 방문 어때요?");
        transactional(() -> this.store.finish(sent, ACCEPTED, null));
        byte[] hashed = JdbcRetentionNotificationStore.digest(Base64.getUrlDecoder().decode(sent.locator()));
        var detail = transactional(() -> this.store.resolve(owner, device.installation(), hashed));
        assertThat(detail.cardId()).isEqualTo(expected);

        db.admin.sql("""
            update pinpop.user_place_cards
            set storage_state = 'REMOVED', removed_at = now(), updated_at = now(), revision = revision + 1
            where id = :card
            """).param("card", expected).update();
        assertThat(transactional(() -> this.store.resolve(owner, device.installation(), hashed)).destination())
            .isEqualTo(Destination.LIBRARY);
        assertThat(cards.latest(owner).orElseThrow().cardId()).isNotEqualTo(expected);

        db.admin.sql("""
            update pinpop.user_place_cards
            set storage_state = 'ACTIVE', removed_at = null, last_saved_at = now(), updated_at = now(), revision = revision + 1
            where id = :card
            """).param("card", expected).update();
        assertThat(cards.latest(owner).orElseThrow().cardId()).isEqualTo(expected);
    }

    @Test
    void closesWeeklyRunWithExpiredAndDeletedRecipientsAndNeverReclaimsUncertainSend() {
        UUID sentOwner = UUID.randomUUID();
        UUID deletedOwner = UUID.randomUUID();
        seedSingle(sentOwner);
        seedSingle(deletedOwner);
        seedMany(1);
        Instant friday = this.clock.get();
        transactional(() -> {
            this.store.snapshot(date(friday), friday);
            return null;
        });
        db.admin.sql("delete from pinpop.auth_users where id = :owner").param("owner", deletedOwner).update();

        db.admin.sql("""
            update pinpop.retention_notification_deliveries set available_at = :now
            where owner_id = :owner
            """).param("now", java.sql.Timestamp.from(friday.plusSeconds(1))).param("owner", sentOwner).update();
        Instant startedAt = friday.plusSeconds(1);
        this.clock.set(startedAt);
        var claims = transactional(() -> claim(startedAt, friday));
        assertThat(claims).hasSize(2);
        var sent = transactional(() -> begin(claims.getLast(), friday)).orElseThrow();

        Instant end = time(date(friday).plusDays(2), 17);
        this.clock.set(end);
        transactional(() -> {
            this.store.maintain(end);
            return null;
        });
        assertThat(transactional(() -> this.store.finish(sent, ACCEPTED, null))).isFalse();
        assertThat(transactional(() -> claim(end, friday))).isEmpty();
        assertThat(db.admin.sql("""
            select array[recipient_count, unknown_count, expired_count, deleted_count] as counts
            from pinpop.retention_notification_weekly_runs where closed_at is not null
            """).query((rs, row) -> (Integer[]) rs.getArray("counts").getArray()).single()).containsExactly(3, 1, 1, 1);
    }

    @Test
    void previewIsActorBoundAndExpiredOrMovedWindowsCannotBeConfirmed() {
        UUID operator = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        var device = seedSingle(operator);
        seedSingle(other);
        grant(operator);
        grant(other);
        Instant friday = this.clock.get();
        Instant closing = time(date(friday), 17);
        this.clock.set(closing.minusSeconds(1));
        var draft = transactional(() -> this.store.preview(operator, Audience.SELF_TEST, "안내", "본문"));
        var key = JdbcRetentionNotificationStore.digest("key-1".getBytes(StandardCharsets.US_ASCII));
        assertProblem(Problem.EXPIRED, () -> this.store.confirm(other, draft.previewId(), key));
        this.clock.set(closing);
        assertProblem(Problem.CONFLICT, () -> this.store.confirm(operator, draft.previewId(), key));

        var moved = transactional(() -> this.store.preview(operator, Audience.SELF_TEST, "안내", "본문"));
        this.clock.set(closing.plusSeconds(600));
        assertProblem(Problem.EXPIRED, () -> this.store.confirm(operator, moved.previewId(), key));
        var valid = transactional(() -> this.store.preview(operator, Audience.SELF_TEST, "안내", "본문"));
        transactional(() -> this.store.confirm(operator, valid.previewId(), key));
        assertProblem(Problem.CONFLICT, () -> this.store.confirm(operator, valid.previewId(), new byte[32]));
        assertProblem(Problem.CONFLICT, () -> this.store.confirm(operator, UUID.randomUUID(), key));

        db.admin.sql("update pinpop.auth_operator_capabilities set revoked_at = now() where user_id = :id")
            .param("id", operator).update();
        var saturday = time(date(friday).plusDays(1), 11);
        this.clock.set(saturday);
        var claim = transactional(() -> claim(saturday, friday)).getFirst();
        assertThat(transactional(() -> begin(claim, friday))).isEmpty();
        assertThat(transactional(() -> this.store.batches(other))).singleElement()
            .satisfies(batch -> assertThat(batch.skippedCount()).isEqualTo(1));
        assertProblem(Problem.FORBIDDEN, () -> this.store.batches(operator));

        db.admin.sql("update pinpop.native_notification_devices set expires_at = now() where id = :id")
            .param("id", device.id()).update();
        db.admin.sql("update pinpop.auth_operator_capabilities set revoked_at = null where user_id = :id")
            .param("id", operator).update();
        assertProblem(Problem.RECIPIENT_COUNT, () -> this.store.preview(operator, Audience.SELF_TEST, "안내", "본문"));
    }

    @Test
    void picksOneMostRecentDeviceWithDeterministicTieBreakAndRejectsExpiredSessions() {
        UUID owner = UUID.randomUUID();
        var first = seedSingle(owner);
        var second = seedDevice(owner);
        db.admin.sql("""
            update pinpop.native_notification_devices set last_seen_at = statement_timestamp()
            where owner_id = :owner
            """).param("owner", owner).update();
        var expected = first.id().toString().compareTo(second.id().toString()) > 0 ? first : second;
        var other = expected.equals(first) ? second : first;
        Instant friday = this.clock.get();
        assertThat(transactional(() -> this.store.snapshot(date(friday), friday))).isEqualTo(1);
        var candidate = transactional(() -> claim(friday, friday)).getFirst();
        var sent = transactional(() -> begin(candidate, friday)).orElseThrow();
        transactional(() -> this.store.finish(sent, ACCEPTED, null));
        var hash = JdbcRetentionNotificationStore.digest(Base64.getUrlDecoder().decode(sent.locator()));
        assertThat(transactional(() -> this.store.resolve(owner, expected.installation(), hash)).destination())
            .isEqualTo(Destination.APP_HOME);
        assertProblem(Problem.NOT_FOUND, () -> this.store.resolve(owner, other.installation(), hash));
        assertProblem(Problem.NOT_FOUND, () -> this.store.resolve(UUID.randomUUID(), expected.installation(), hash));

        db.admin.sql("update pinpop.auth_sessions set idle_expires_at = now() where user_id = :owner")
            .param("owner", owner).update();
        assertProblem(Problem.NOT_FOUND, () -> this.store.resolve(owner, expected.installation(), hash));
        db.admin.sql("update pinpop.auth_sessions set idle_expires_at = now() + interval '1 day' where user_id = :owner")
            .param("owner", owner).update();
        assertThat(transactional(() -> this.store.resolve(owner, expected.installation(), hash)).firstOpen()).isFalse();
        db.admin.sql("""
            update pinpop.retention_notification_deliveries
            set started_at = started_at - interval '168 hours', last_attempt_at = last_attempt_at - interval '168 hours',
                attempt_window_ends_at = attempt_window_ends_at - interval '168 hours',
                locator_expires_at = locator_expires_at - interval '168 hours', opened_at = null
            where id = :id
            """).param("id", candidate.id()).update();
        assertProblem(Problem.NOT_FOUND, () -> this.store.resolve(owner, expected.installation(), hash));
    }

    @Test
    void invalidApnsTokenClearsOnlyTheFailedGeneration() {
        var original = seedSingle(UUID.randomUUID());
        var rotated = seedSingle(UUID.randomUUID());
        Instant friday = this.clock.get();
        transactional(() -> this.store.snapshot(date(friday), friday));
        var claims = transactional(() -> claim(friday, friday));
        var submissions = claims.stream().map(item -> transactional(() -> begin(item, friday)).orElseThrow()).toList();
        db.admin.sql("update pinpop.native_notification_devices set client_generation = 2 where id = :id")
            .param("id", rotated.id()).update();
        this.clock.set(Instant.now());
        for (var submission : submissions) {
            assertThat(transactional(() -> this.store.finish(submission, INVALID_DEVICE, null))).isTrue();
        }
        assertThat(db.admin.sql("""
            select status = 'PERMANENTLY_INACTIVE' and token_ciphertext is null
            from pinpop.native_notification_devices where id = :id
            """).param("id", original.id()).query(Boolean.class).single()).isTrue();
        assertThat(db.admin.sql("""
            select status = 'ACTIVE' and token_ciphertext is not null and client_generation = 2
            from pinpop.native_notification_devices where id = :id
            """).param("id", rotated.id()).query(Boolean.class).single()).isTrue();
    }

    @Test
    void unavailableLibraryFailsDeliveryWithoutMintingLocatorOrFirstSaveMessage() {
        seedSingle(UUID.randomUUID());
        var brokenLibrary = new ReadRetentionSavedPlaceUseCase() {
            @Override public Optional<RetentionSavedPlace> latest(UUID owner) {
                throw new org.springframework.dao.QueryTimeoutException("fixture");
            }
            @Override public boolean isVisible(UUID owner, UUID card) { return false; }
        };
        this.store = new JdbcRetentionNotificationStore(db.jdbc,
            new OperatorAuthorityService(new JdbcOperatorAuthorityStore(db.jdbc)), brokenLibrary,
            this.cipher, BUNDLE, "SANDBOX", "fixture-terms", "fixture-privacy", this.clock::get);
        Instant friday = this.clock.get();
        transactional(() -> this.store.snapshot(date(friday), friday));
        var candidate = transactional(() -> claim(friday, friday)).getFirst();
        assertThatThrownBy(() -> transactional(() -> begin(candidate, friday)))
            .isInstanceOf(JdbcRetentionNotificationStore.LibraryLookupFailure.class);
        db.tx.executeWithoutResult(status -> this.store.failLookup(candidate));
        assertThat(db.admin.sql("""
            select status = 'FAILED' and attempts = 0 and locator_digest is null
            from pinpop.retention_notification_deliveries where id = :id
            """).param("id", candidate.id()).query(Boolean.class).single()).isTrue();
    }

    private static void assertProblem(Problem expected, Supplier<?> operation) {
        assertThatThrownBy(() -> transactional(operation))
            .isInstanceOfSatisfying(Failure.class, failure -> assertThat(failure.problem()).isEqualTo(expected));
    }

    private static UUID privateCard(UUID owner, String slug, Instant savedAt) {
        var places = new JdbcNeutralPlacePersistenceStore(db.jdbc);
        return transactional(() -> places.privateCard(owner, "https://www.instagram.com/p/" + slug + "/",
            new UserConfirmedPlace(UUID.randomUUID(), "공개하면 안 되는 제목", "비공개 주소",
                "126.987388200000000", "37.566610300000000", null), savedAt)).cardId();
    }

    private Optional<Submission> begin(Claim claim, Instant enabledSince) {
        return this.store.begin(claim, enabledSince, () -> {});
    }

    private List<Claim> claim(
            Instant now, Instant enabledSince) {
        return this.store.claim(now, enabledSince, now.plusSeconds(3));
    }

    private static void grant(UUID actor) {
        db.admin.sql("insert into pinpop.auth_operator_capabilities values (:actor, 'announcement.manage', now(), null)")
            .param("actor", actor).update();
    }

    private static <T> T transactional(Supplier<T> operation) {
        return db.tx.execute(status -> operation.get());
    }

    private Device seedSingle(UUID owner) {
        db.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:owner,'ACTIVE',now(),now())")
            .param("owner", owner).update();
        seedSessionsAndPolicies();
        return seedDevice(owner);
    }

    private Device seedDevice(UUID owner) {
        UUID device = UUID.randomUUID();
        UUID installation = UUID.randomUUID();
        UUID generation = UUID.randomUUID();
        var encrypted = this.cipher.encrypt("aabb".getBytes(StandardCharsets.US_ASCII),
            ExtractionEnvelopeAad.deviceToken(owner, device, installation, generation, 1, "SANDBOX", BUNDLE));
        db.admin.sql("""
            insert into pinpop.native_notification_devices
                (id, owner_id, session_id, installation_id, installation_generation, client_generation,
                 last_operation, last_request_key_id, last_request_verifier, platform, token_digest_key_id, token_digest,
                 token_key_id, token_nonce, token_ciphertext, environment, bundle_id, permission, status,
                 last_seen_at, expires_at, created_at, updated_at)
            select :device, user_id, id, :install, :generation, 1, 'PUT', 'test', sha256('request'::bytea),
                'IOS', 'test', sha256(cast(:device as text)::bytea),
                :key, :nonce, :cipher, 'SANDBOX', :bundle, 'AUTHORIZED', 'ACTIVE',
                now(), now() + interval '7 days', now(), now()
            from pinpop.auth_sessions where user_id = :owner
            """).param("device", device).param("install", installation).param("generation", generation)
            .param("key", encrypted.keyId()).param("nonce", encrypted.nonce()).param("cipher", encrypted.ciphertext())
            .param("bundle", BUNDLE).param("owner", owner).update();
        return new Device(device, installation);
    }

    private static void seedMany(int count) {
        db.admin.sql("""
            insert into pinpop.auth_users(id, status, created_at, updated_at)
            select md5('fake-owner-' || n)::uuid, 'ACTIVE', now(), now()
            from generate_series(1, :count) n on conflict do nothing
            """).param("count", count).update();
        seedSessionsAndPolicies();
        db.admin.sql("""
            insert into pinpop.native_notification_devices
                (id, owner_id, session_id, installation_id, installation_generation, client_generation,
                 last_operation, last_request_key_id, last_request_verifier, platform, token_digest_key_id, token_digest,
                 token_key_id, token_nonce, token_ciphertext, environment, bundle_id, permission, status,
                 last_seen_at, expires_at, created_at, updated_at)
            select gen_random_uuid(), user_id, id, gen_random_uuid(), gen_random_uuid(), 1, 'PUT', 'test',
                sha256('request'::bytea), 'IOS', 'test', sha256(cast(user_id as text)::bytea), 'test',
                decode(repeat('ab', 12), 'hex'), decode(repeat('cd', 16), 'hex'), 'SANDBOX', :bundle,
                'AUTHORIZED', 'ACTIVE', now(), now() + interval '7 days', now(), now()
            from pinpop.auth_sessions s where not exists (
                select 1 from pinpop.native_notification_devices d where d.owner_id = s.user_id)
            """).param("bundle", BUNDLE).update();
    }

    private static void seedSessionsAndPolicies() {
        db.admin.sql("""
            insert into pinpop.auth_sessions(id,user_id,family_id,client_kind,status,created_at,confirmed_at,
                last_refreshed_at,idle_expires_at,absolute_expires_at)
            select gen_random_uuid(),u.id,gen_random_uuid(),'NATIVE','ACTIVE',now(),now(),now(),
                now()+interval '1 day',now()+interval '7 days'
            from pinpop.auth_users u where not exists (select 1 from pinpop.auth_sessions s where s.user_id = u.id)
            """).update();
        db.admin.sql("""
            insert into pinpop.auth_policy_acceptances(id,user_id,terms_version,privacy_version,acceptance_source,accepted_at)
            select gen_random_uuid(),id,'fixture-terms','fixture-privacy','PINPOP_DIRECT',now()
            from pinpop.auth_users on conflict (user_id,terms_version,privacy_version) do nothing
            """).update();
    }

    private record Device(UUID id, UUID installation) {}
}
