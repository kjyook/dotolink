package com.pinpop.extractionjob.infrastructure.persistence;

import static com.pinpop.extractionjob.application.port.in.RetentionNotificationUseCases.Problem.*;
import static com.pinpop.extractionjob.domain.RetentionNotificationPolicy.*;

import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority.AccountState;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority.Capability;
import com.pinpop.extractionjob.application.port.in.RetentionNotificationUseCases.*;
import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase.*;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.domain.RetentionNotificationPolicy;
import com.pinpop.savedplacecard.application.port.in.query.ReadRetentionSavedPlaceUseCase;
import com.pinpop.savedplacecard.domain.RetentionSavedPlace;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** V60 queue and operations, called exclusively within a short transaction. */
public final class JdbcRetentionNotificationStore {
    private static final String DEVICE = """
        from pinpop.native_notification_devices d
        join pinpop.auth_users u on u.id = d.owner_id
        join pinpop.auth_sessions s on (s.id, s.user_id) = (d.session_id, d.owner_id)
        where u.status = 'ACTIVE' and s.client_kind = 'NATIVE' and s.status = 'ACTIVE'
          and s.idle_expires_at > statement_timestamp() and s.absolute_expires_at > statement_timestamp()
          and d.platform = 'IOS' and d.status = 'ACTIVE' and d.expires_at > statement_timestamp()
          and d.permission in ('AUTHORIZED', 'PROVISIONAL') and d.revoked_at is null
          and d.bundle_id = :bundle and d.environment = :environment
          and exists (select 1 from pinpop.auth_policy_acceptances accepted
                      where accepted.user_id = u.id and accepted.terms_version = :terms
                        and accepted.privacy_version = :privacy)
        """;
    private static final String UNUSED_DAY = """
        and not exists (select 1 from pinpop.retention_notification_deliveries sent
                        where sent.owner_id = d.owner_id and sent.dispatch_kst_date = :day)
        """;
    private static final String FENCED = " where id = :id and claim_token = :fence ";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final OperatorAuthority operators;
    private final ReadRetentionSavedPlaceUseCase cards;
    private final ExtractionDataCipher cipher;
    private final String bundle;
    private final String environment;
    private final String terms;
    private final String privacy;
    private final java.util.function.Supplier<Instant> timeSource;

    public JdbcRetentionNotificationStore(JdbcClient jdbc, OperatorAuthority operators,
            ReadRetentionSavedPlaceUseCase cards, ExtractionDataCipher cipher,
            String bundle, String environment, String terms, String privacy) {
        this(jdbc, operators, cards, cipher, bundle, environment, terms, privacy,
            () -> jdbc.sql("select clock_timestamp()").query(Timestamp.class).single().toInstant());
    }

    JdbcRetentionNotificationStore(JdbcClient jdbc, OperatorAuthority operators,
            ReadRetentionSavedPlaceUseCase cards, ExtractionDataCipher cipher,
            String bundle, String environment, String terms, String privacy,
            java.util.function.Supplier<Instant> timeSource) {
        this.jdbc = jdbc;
        this.operators = operators;
        this.cards = cards;
        this.cipher = cipher;
        this.bundle = bundle;
        this.environment = environment;
        this.terms = terms;
        this.privacy = privacy;
        this.timeSource = timeSource;
    }

    private JdbcClient.StatementSpec eligible(String sql) {
        return this.jdbc.sql(sql).param("bundle", this.bundle).param("environment", this.environment)
            .param("terms", this.terms).param("privacy", this.privacy);
    }

    public Instant now() {
        return this.timeSource.get();
    }

    public Resolved resolve(UUID owner, UUID installation, byte[] digest) {
        var delivery = eligible("""
            select sent.id, sent.destination, sent.card_id, sent.operator_batch_id is not null as operator from pinpop.retention_notification_deliveries sent
            where sent.owner_id = :owner and sent.locator_digest = :digest
              and sent.started_at is not null and sent.locator_expires_at > statement_timestamp()
              and exists (select 1
            """ + DEVICE + """
                and d.id = sent.device_id and d.owner_id = sent.owner_id and d.installation_id = :installation
                and d.client_generation = sent.device_generation)
            for update of sent
            """).param("owner", owner).param("digest", digest).param("installation", installation)
            .query((rs, row) -> new ResolvedRow(uuid(rs, "id"),
                Destination.valueOf(rs.getString("destination")), uuid(rs, "card_id"), rs.getBoolean("operator"))).optional()
            .orElseThrow(() -> new Failure(NOT_FOUND));
        int opened = this.jdbc.sql("""
            update pinpop.retention_notification_deliveries set opened_at = statement_timestamp()
            where id = :id and opened_at is null and locator_expires_at > statement_timestamp()
            """).param("id", delivery.id()).update();
        if (delivery.destination() == Destination.APP_HOME) return new Resolved(Destination.APP_HOME, null, opened == 1, delivery.operator());
        UUID card = delivery.card();
        return card != null && this.cards.isVisible(owner, card)
            ? new Resolved(Destination.CARD_DETAIL, card, opened == 1, delivery.operator())
            : new Resolved(Destination.LIBRARY, null, opened == 1, delivery.operator());
    }

    public Preview preview(UUID actor, Audience audience, String title, String body) {
        requireOperator(actor);
        Instant now = now();
        var window = operatorWindow(now);
        List<UUID> recipients = recipients(actor, audience, window.day(), null);
        checkCount(recipients);
        var id = UUID.randomUUID();
        this.jdbc.sql("delete from pinpop.retention_notification_operator_previews where actor_id = :actor")
            .param("actor", actor).update();
        this.jdbc.sql("""
            insert into pinpop.retention_notification_operator_previews
                (id, actor_id, audience, title, body, recipient_count, kst_date, created_at, expires_at)
                values (:id, :actor, :audience, :title, :body, :count, :day, :now, cast(:now as timestamptz) + interval '10 minutes')
            """).param("id", id).param("actor", actor).param("audience", audience.name())
            .param("title", title).param("body", body).param("count", recipients.size()).param("day", window.day())
            .param("now", time(now)).update();
        this.jdbc.sql("""
            insert into pinpop.retention_notification_preview_recipients (preview_id, owner_id, position)
            select :id, id, row_number() over(order by id)
            from pinpop.auth_users where id in (:owners)
            """)
            .param("id", id).param("owners", recipients).update();
        return new Preview(id, audience, title, body, recipients.size(), window.opensAt(), window.expiresAt(), now.plusSeconds(600));
    }

    public Admission confirm(UUID actor, UUID preview, byte[] keyDigest) {
        requireOperator(actor);
        Instant now = now();
        this.jdbc.sql("""
            delete from pinpop.retention_notification_operator_receipts
            where actor_id = :actor and expires_at <= :now
            """).param("actor", actor).param("now", time(now)).update();
        var previous = this.jdbc.sql("""
            select batch.id, batch.opens_at, batch.expires_at, receipt.preview_id,
                   receipt.key_digest = :digest as same_key
            from pinpop.retention_notification_operator_receipts receipt
            join pinpop.retention_notification_operator_batches batch on batch.id = receipt.batch_id
            where receipt.actor_id = :actor and (receipt.key_digest = :digest or receipt.preview_id = :preview)
            """).param("digest", keyDigest).param("actor", actor).param("preview", preview)
            .query((rs, row) -> new PriorReceipt(receipt(rs), uuid(rs, "preview_id"), rs.getBoolean("same_key"))).list();
        if (!previous.isEmpty()) {
            PriorReceipt found = previous.getFirst();
            if (previous.size() != 1 || !found.sameKey() || !preview.equals(found.preview())) throw new Failure(CONFLICT);
            return new Admission(found.receipt(), 0);
        }
        var draft = this.jdbc.sql("""
            select audience, title, body, kst_date, expires_at
            from pinpop.retention_notification_operator_previews where id = :id and actor_id = :actor
            """).param("id", preview).param("actor", actor).query((rs, row) ->
                new Draft(Audience.valueOf(rs.getString("audience")), rs.getString("title"), rs.getString("body"),
                    rs.getObject("kst_date", LocalDate.class), instant(rs, "expires_at"))).optional()
            .orElseThrow(() -> new Failure(EXPIRED));
        if (!now.isBefore(draft.expires())) throw new Failure(EXPIRED);
        var window = operatorWindow(now);
        if (!window.day().equals(draft.day())) throw new Failure(CONFLICT);
        List<UUID> recipients = recipients(actor, draft.audience(), window.day(), preview);
        checkCount(recipients);
        UUID batch = UUID.randomUUID();
        try {
            this.jdbc.sql("""
                insert into pinpop.retention_notification_operator_batches
                    (id, actor_id, audience, title, body, recipient_count, kst_date, created_at)
                values (:id, :actor, :audience, :title, :body, :count, :day, :now)
                """).param("id", batch).param("actor", actor).param("audience", draft.audience().name())
                .param("title", draft.title()).param("body", draft.body()).param("count", recipients.size())
                .param("day", window.day()).param("now", time(now)).update();
            this.jdbc.sql("""
                insert into pinpop.retention_notification_deliveries (owner_id, operator_batch_id, available_at)
                select id, :batch, :open from pinpop.auth_users where id in (:owners)
                """).param("batch", batch).param("open", time(window.opensAt())).param("owners", recipients).update();
            this.jdbc.sql("""
                insert into pinpop.retention_notification_operator_receipts
                    (actor_id, key_digest, preview_id, batch_id, created_at, expires_at)
                values (:actor, :digest, :preview, :batch, :now, cast(:now as timestamptz) + interval '24 hours')
                """).param("actor", actor).param("digest", keyDigest).param("preview", preview)
                .param("batch", batch).param("now", time(now)).update();
        }
        catch (DuplicateKeyException ex) {
            throw new Failure(CONFLICT);
        }
        this.jdbc.sql("delete from pinpop.retention_notification_operator_previews where id = :preview")
            .param("preview", preview).update();
        return new Admission(new Receipt(batch, window.opensAt(), window.expiresAt()), recipients.size());
    }

    private List<UUID> recipients(UUID actor, Audience audience, LocalDate day, UUID preview) {
        var sql = eligible("select distinct d.owner_id " + DEVICE + UNUSED_DAY + """
            and (not :self or d.owner_id = :actor)
            and (:preview::uuid is null or exists (
                select 1 from pinpop.retention_notification_preview_recipients snapshot
                where snapshot.preview_id = :preview and snapshot.owner_id = d.owner_id))
            order by d.owner_id limit 501
            """);
        return sql.param("self", audience == Audience.SELF_TEST).param("actor", actor)
            .param("day", day).param("preview", preview, java.sql.Types.OTHER).query(UUID.class).list();
    }

    private static void checkCount(List<UUID> recipients) {
        if (recipients.isEmpty() || recipients.size() > OPERATOR_LIMIT) throw new Failure(RECIPIENT_COUNT);
    }

    private void requireOperator(UUID actor) {
        if (this.operators.lockAccounts(List.of(actor)).get(actor) != AccountState.ACTIVE
            || !this.operators.capabilities(actor).contains(Capability.ANNOUNCEMENT_MANAGE)) {
            throw new Failure(FORBIDDEN);
        }
    }

    private static final String COUNTS = """
        select count(*) total,
            count(*) filter (where d.status in ('PENDING', 'RETRY_PENDING')) as pending,
            count(*) filter (where d.status in ('CLAIMED', 'STARTED')) as in_progress,
            count(*) filter (where d.status = 'ACCEPTED') as accepted,
            count(*) filter (where d.status = 'SKIPPED') as skipped,
            count(*) filter (where d.status = 'FAILED') as failed,
            count(*) filter (where d.status = 'UNKNOWN') as unknown,
            count(*) filter (where d.status = 'EXPIRED') as expired
        from pinpop.retention_notification_deliveries d where d.%s = parent.id
        """;

    public List<Batch> batches(UUID actor) {
        requireOperator(actor);
        return this.jdbc.sql("""
            select parent.*, counts.* from (
                select id, audience, opens_at, expires_at, created_at, closed_at, recipient_count, deleted_count,
                    accepted_count, skipped_count, failed_count, unknown_count, expired_count
                from pinpop.retention_notification_operator_batches
                order by created_at desc, id desc limit 20
            ) parent left join lateral (
            """ + COUNTS.formatted("operator_batch_id") + """
            ) counts on parent.closed_at is null
            order by parent.created_at desc, parent.id desc
            """).query((rs, row) -> {
                Instant closed = instant(rs, "closed_at");
                int recipientCount = rs.getInt("recipient_count");
                return new Batch(uuid(rs, "id"), Audience.valueOf(rs.getString("audience")),
                    instant(rs, "opens_at"), instant(rs, "expires_at"), instant(rs, "created_at"), closed,
                    recipientCount, rs.getInt("pending"), rs.getInt("in_progress"),
                    count(rs, "accepted", closed), count(rs, "skipped", closed), count(rs, "failed", closed),
                    count(rs, "unknown", closed), count(rs, "expired", closed),
                    closed == null ? recipientCount - rs.getInt("total") : rs.getInt("deleted_count"));
            }).list();
    }

    private static int count(ResultSet rs, String name, Instant closed) throws SQLException {
        return rs.getInt(closed == null ? name : name + "_count");
    }

    public int snapshot(LocalDate friday, Instant now) {
        // The run and complete recipient set are committed together, including an empty weekly run.
        if (this.jdbc.sql("select exists(select 1 from pinpop.retention_notification_weekly_runs where kst_friday = :friday)")
            .param("friday", friday).query(Boolean.class).single()) return 0;
        return eligible("""
            with recipients as materialized (select distinct d.owner_id
            """ + DEVICE + """
            ), new_run as (
                insert into pinpop.retention_notification_weekly_runs (kst_friday, created_at, recipient_count)
                select :friday, :now, count(*) from recipients
                on conflict (kst_friday) do nothing returning id
            )
            insert into pinpop.retention_notification_deliveries (owner_id, weekly_run_id, available_at)
            select recipients.owner_id, new_run.id, :now from recipients cross join new_run
            """).param("friday", friday).param("now", time(now)).update();
    }

    public List<Claim> claim(Instant now, Instant enabledSince, Instant leaseEnd) {
        if (!leaseEnd.isAfter(now)) return List.of();
        var today = date(now);
        boolean weeklyOpen = eligibleWeeklyRun(now, enabledSince).isPresent();
        return this.jdbc.sql("""
            with due as (
                select d.id from pinpop.retention_notification_deliveries d
                left join pinpop.retention_notification_weekly_runs w on w.id = d.weekly_run_id
                left join pinpop.retention_notification_operator_batches b on b.id = d.operator_batch_id
                where d.status in ('PENDING', 'RETRY_PENDING') and d.available_at <= :now
                  and (d.status = 'PENDING' or d.attempt_window_ends_at > :now)
                  and ((:weekly_open and w.id is not null and w.closed_at is null
                        and w.kst_friday between cast(:today as date) - 2 and :today and w.opens_at >= :enabled)
                    or (b.id is not null and b.closed_at is null and b.opens_at <= :now
                        and b.expires_at > :now and b.opens_at >= :enabled))
                order by (d.weekly_run_id is null), d.available_at, d.id
                limit :limit for update of d skip locked
            )
            update pinpop.retention_notification_deliveries d
                set status = 'CLAIMED', claim_token = gen_random_uuid(), claim_until = :lease_end
            from due where d.id = due.id returning d.id, d.claim_token, d.weekly_run_id, d.available_at
            """).param("now", time(now)).param("today", today).param("enabled", time(enabledSince))
            .param("weekly_open", weeklyOpen).param("lease_end", time(leaseEnd)).param("limit", CLAIM_LIMIT).query((rs, row) ->
                new OrderedClaim(new Claim(uuid(rs, "id"), uuid(rs, "claim_token")),
                    uuid(rs, "weekly_run_id") == null, instant(rs, "available_at"))).list()
            .stream().sorted(java.util.Comparator.comparing(OrderedClaim::operator)
                .thenComparing(OrderedClaim::availableAt).thenComparing(claim -> claim.claim().id()))
            .map(OrderedClaim::claim).toList();
    }

    public Optional<Submission> begin(Claim claim, Instant enabledSince, Runnable limitLibraryLookup) {
        var owners = fenced("""
            select d.owner_id, b.actor_id from pinpop.retention_notification_deliveries d
            left join pinpop.retention_notification_operator_batches b on b.id = d.operator_batch_id
            where d.id = :id and d.claim_token = :fence and d.status = 'CLAIMED'
            """, claim).query((rs, row) -> new Owners(uuid(rs, "owner_id"), uuid(rs, "actor_id"))).optional();
        if (owners.isEmpty()) return Optional.empty();
        var subject = owners.get();
        List<UUID> requested = subject.actor() == null || subject.actor().equals(subject.owner())
            ? List.of(subject.owner()) : List.of(subject.owner(), subject.actor());
        var accounts = this.operators.lockAccounts(requested);
        var queued = fenced("""
            select d.owner_id, d.available_at, d.attempts, d.device_id, d.device_generation, d.attempt_window_ends_at,
                   d.started_at, w.kst_friday, b.id as batch_id, b.opens_at, b.expires_at, b.actor_id, b.title, b.body
            from pinpop.retention_notification_deliveries d
            left join pinpop.retention_notification_weekly_runs w on w.id = d.weekly_run_id and w.closed_at is null
            left join pinpop.retention_notification_operator_batches b on b.id = d.operator_batch_id and b.closed_at is null
            where d.id = :id and d.claim_token = :fence and d.status = 'CLAIMED'
              and d.claim_until > :now for update of d
            """, claim).param("now", time(now())).query(JdbcRetentionNotificationStore::queued).optional();
        if (queued.isEmpty()) return Optional.empty();
        var row = queued.get();
        Instant now = now();
        Instant windowEnd = windowEnd(row, now, enabledSince);
        if (windowEnd == null || row.attempts() > 0 && !now.isBefore(row.retryDeadline())) {
            if (row.friday() != null && now.isBefore(RetentionNotificationPolicy.time(row.friday().plusDays(2), 17))) release(claim, row, now);
            else expire(claim, now);
            return Optional.empty();
        }
        if (accounts.get(row.owner()) != AccountState.ACTIVE || (row.batchId() != null
                && (row.actor() == null || accounts.get(row.actor()) != AccountState.ACTIVE
                    || !this.operators.capabilities(row.actor()).contains(Capability.ANNOUNCEMENT_MANAGE)))) {
            closeClaim(claim, "SKIPPED", now);
            return Optional.empty();
        }
        if (row.attempts() == 0 && dailySlotUsed(row.owner(), date(now))) {
            if (row.friday() != null && date(now).isBefore(row.friday().plusDays(2))) {
                fenced("update pinpop.retention_notification_deliveries set status = 'PENDING', available_at = :next,"
                    + " claim_token = null, claim_until = null" + FENCED, claim)
                    .param("next", time(RetentionNotificationPolicy.time(date(now).plusDays(1), 11))).update();
            }
            else closeClaim(claim, "SKIPPED", now);
            return Optional.empty();
        }
        if (row.batchId() != null && row.attempts() == 0 && weeklyHasPriority(row.owner(), now, enabledSince)) {
            // Yield to an eligible weekly row already leased by another replica.
            fenced("""
                update pinpop.retention_notification_deliveries
                set status = 'PENDING', available_at = cast(:now as timestamptz) + interval '5 seconds',
                    claim_token = null, claim_until = null
                """ + FENCED, claim).param("now", time(now)).update();
            return Optional.empty();
        }
        var device = eligible("select d.* " + DEVICE + """
            and d.owner_id = :owner order by d.last_seen_at desc, d.id desc limit 1 for update of d
            """).param("owner", row.owner()).query(JdbcRetentionNotificationStore::device).optional();
        if (device.isEmpty() || row.attempts() > 0 && (!device.get().id().equals(row.device())
                || device.get().generation() != row.generation())) {
            closeClaim(claim, "SKIPPED", now);
            return Optional.empty();
        }
        return start(claim, row, device.get(), now, windowEnd, limitLibraryLookup);
    }

    private Optional<Submission> start(Claim claim, Queued row, Device device, Instant now, Instant windowEnd,
            Runnable limitLibraryLookup) {
        Optional<RetentionSavedPlace> card = Optional.empty();
        try {
            if (row.friday() != null) {
                limitLibraryLookup.run();
                card = this.cards.latest(row.owner());
            }
        }
        catch (RuntimeException failure) {
            throw new LibraryLookupFailure();
        }
        String title = row.friday() == null ? row.title() : "도토링크";
        String body = row.friday() == null ? row.body()
            : card.map(selected -> visitMessage(selected.publicDisplayName())).orElse("장소를 저장해봐요!");
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String locator = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        String token = decrypt(row.owner(), device);
        long clockObservedAt = System.nanoTime();
        Instant sendAt = now();
        if (!sendAt.isBefore(windowEnd) || !date(sendAt).equals(date(now))) {
            release(claim, row, sendAt);
            return Optional.empty();
        }
        Instant started = row.started() == null ? sendAt : row.started();
        int updated = fenced("""
            update pinpop.retention_notification_deliveries set status = 'STARTED',
                started_at = :started, last_attempt_at = :now, attempts = attempts + 1,
                attempt_window_ends_at = :end, claim_until = cast(:now as timestamptz) + interval '8 seconds',
                device_id = :device, device_generation = :generation, destination = :destination,
                card_id = :card, locator_digest = :digest, locator_expires_at = cast(:started as timestamptz) + interval '168 hours',
                opened_at = null
            """ + FENCED + " and claim_until > :now", claim)
            .param("started", time(started)).param("now", time(sendAt)).param("end", time(windowEnd))
            .param("device", device.id()).param("generation", device.generation())
            .param("destination", card.isPresent() ? "CARD_DETAIL" : "APP_HOME")
            .param("card", card.map(RetentionSavedPlace::cardId).orElse(null), java.sql.Types.OTHER)
            .param("digest", digest(random)).update();
        return updated == 1 ? Optional.of(new Submission(claim, UUID.randomUUID(), token, this.environment,
            this.bundle, title, body, locator, row.batchId() != null,
            Math.max(0, java.time.Duration.between(row.availableAt(), sendAt).toMillis()),
            clockObservedAt + java.time.Duration.between(sendAt, windowEnd).toNanos())) : Optional.empty();
    }

    private static Instant windowEnd(Queued row, Instant now, Instant enabledSince) {
        if (row.friday() != null && !RetentionNotificationPolicy.time(row.friday(), 15).isBefore(enabledSince)) {
            return weeklyWindow(row.friday(), now).map(Window::expiresAt).orElse(null);
        }
        return row.opens() != null && !row.opens().isBefore(enabledSince)
            && !now.isBefore(row.opens()) && now.isBefore(row.expires()) ? row.expires() : null;
    }

    private boolean weeklyHasPriority(UUID owner, Instant now, Instant enabledSince) {
        return eligibleWeeklyRun(now, enabledSince).map(friday -> this.jdbc.sql("""
            select exists (
                select 1 from pinpop.retention_notification_weekly_runs run
                join pinpop.retention_notification_deliveries d on d.weekly_run_id = run.id
                where run.kst_friday = :friday and run.closed_at is null and d.owner_id = :owner
                  and d.available_at <= :now and d.attempts = 0 and d.status in ('PENDING', 'CLAIMED'))
            """).param("friday", friday).param("owner", owner).param("now", time(now))
            .query(Boolean.class).single()).orElse(false);
    }

    private boolean dailySlotUsed(UUID owner, LocalDate day) {
        return this.jdbc.sql("""
            select exists (select 1 from pinpop.retention_notification_deliveries
                where owner_id = :owner and dispatch_kst_date = :day)
            """).param("owner", owner).param("day", day).query(Boolean.class).single();
    }

    private String decrypt(UUID owner, Device device) {
        byte[] token = this.cipher.decrypt(device.token(), ExtractionEnvelopeAad.deviceToken(owner, device.id(),
            device.installation(), device.installationGeneration(), device.generation(), this.environment, this.bundle));
        try {
            String value = new String(token, StandardCharsets.US_ASCII);
            if (value.length() % 2 != 0 || !value.matches("[0-9a-f]{2,512}")) {
                throw new IllegalStateException("invalid notification registration");
            }
            return value;
        }
        finally { Arrays.fill(token, (byte) 0); }
    }

    public boolean finish(Submission submission, Outcome outcome, Instant retryAfter) {
        var claim = submission.claim();
        Instant now = now();
        if (outcome == Outcome.RETRY) {
            Instant due = now.plusSeconds(60);
            if (retryAfter != null && retryAfter.isAfter(due)) due = retryAfter;
            int retried = fenced("""
                update pinpop.retention_notification_deliveries set status = 'RETRY_PENDING',
                    claim_token = null, claim_until = null, available_at = :due
                """ + FENCED + " and status = 'STARTED' and attempts = 1 and :due < attempt_window_ends_at", claim)
                .param("due", time(due)).update();
            if (retried == 1) return true;
        }
        if (outcome == Outcome.INVALID_DEVICE) {
            NativeExtractionCoordinationLocks.device(this.jdbc);
            var current = fenced("""
                select device_id, owner_id, device_generation from pinpop.retention_notification_deliveries
                """ + FENCED + " and status = 'STARTED'", claim)
                .query((rs, n) -> new Invalidation(uuid(rs, "device_id"), uuid(rs, "owner_id"),
                    rs.getLong("device_generation"))).optional();
            if (current.isPresent() && current.get().device() != null) {
                var device = current.get();
                JdbcExtractionPushDeliveryStore.invalidateRegistration(this.jdbc, device.device(),
                    device.owner(), device.generation(), now);
            }
        }
        return closeClaim(claim, switch (outcome) {
            case ACCEPTED -> "ACCEPTED";
            case UNKNOWN -> "UNKNOWN";
            default -> "FAILED";
        }, now) == 1;
    }

    private void release(Claim claim, Queued row, Instant now) {
        if (row.attempts() > 0) closeClaim(claim, "FAILED", now);
        else fenced("update pinpop.retention_notification_deliveries set status = 'PENDING', claim_token = null,"
            + " claim_until = null" + FENCED, claim).update();
    }

    public boolean failLookup(Claim claim) {
        return closeClaim(claim, "FAILED", now()) == 1;
    }

    public static final class LibraryLookupFailure extends RuntimeException {}

    private void expire(Claim claim, Instant now) {
        closeClaim(claim, "EXPIRED", now);
    }

    private int closeClaim(Claim claim, String status, Instant now) {
        return fenced("""
            update pinpop.retention_notification_deliveries set status = :status, finished_at = :now,
                claim_token = null, claim_until = null
            """ + FENCED, claim).param("status", status).param("now", time(now)).update();
    }

    private JdbcClient.StatementSpec fenced(String sql, Claim claim) {
        return this.jdbc.sql(sql).param("id", claim.id()).param("fence", claim.fence());
    }

    public List<StateChange> maintain(Instant now) {
        var reclaimed = this.jdbc.sql("""
            with stale as (
                select id from pinpop.retention_notification_deliveries
                where claim_until <= :now order by claim_until, id limit 48 for update skip locked
            )
            update pinpop.retention_notification_deliveries d set
                status = case when status = 'STARTED' then 'UNKNOWN'
                    when attempts = 0 then 'PENDING'
                    when attempt_window_ends_at > :now then 'RETRY_PENDING' else 'FAILED' end,
                finished_at = case when status = 'STARTED' or attempt_window_ends_at <= :now then cast(:now as timestamptz) end,
                claim_token = null, claim_until = null
            from stale where d.id = stale.id
            returning d.operator_batch_id is not null as operator, d.status
            """).param("now", time(now)).query((rs, row) ->
                new StateChange(rs.getBoolean("operator"), rs.getString("status"), "LEASE_EXPIRED")).list();
        var expired = this.jdbc.sql("""
            with expired as (
                select d.id, b.id is not null and b.actor_id is null as actor_deleted
                from pinpop.retention_notification_deliveries d
                left join pinpop.retention_notification_weekly_runs w on w.id = d.weekly_run_id
                left join pinpop.retention_notification_operator_batches b on b.id = d.operator_batch_id
                where d.status in ('PENDING', 'RETRY_PENDING') and
                    (coalesce(w.expires_at, b.expires_at) <= :now
                        or (d.status = 'RETRY_PENDING' and d.attempt_window_ends_at <= :now)
                        or (b.id is not null and b.actor_id is null))
                order by d.available_at, d.id limit 48 for update of d skip locked
            )
            update pinpop.retention_notification_deliveries d set
                status = case when expired.actor_deleted then 'SKIPPED' else 'EXPIRED' end, finished_at = :now
            from expired where d.id = expired.id
            returning d.operator_batch_id is not null as operator, d.status, expired.actor_deleted
            """).param("now", time(now)).query((rs, row) -> new StateChange(rs.getBoolean("operator"),
                rs.getString("status"), rs.getBoolean("actor_deleted") ? "ACTOR_DELETED" : "WINDOW_EXPIRED")).list();
        closeParents("weekly_runs", "weekly_run_id", now);
        closeParents("operator_batches", "operator_batch_id", now);
        purge(now);
        return java.util.stream.Stream.concat(reclaimed.stream(), expired.stream()).toList();
    }

    private void closeParents(String name, String key, Instant now) {
        String table = "pinpop.retention_notification_" + name;
        this.jdbc.sql("""
            with closed as (
                select parent.id, parent.recipient_count - counts.total deleted, counts.*
                from %s parent cross join lateral (%s) counts
                where parent.closed_at is null and counts.pending = 0 and counts.in_progress = 0
                order by parent.expires_at limit 12 for update of parent skip locked
            )
            update %s parent set closed_at = :now, deleted_count = closed.deleted,
                accepted_count = closed.accepted, skipped_count = closed.skipped, failed_count = closed.failed,
                unknown_count = closed.unknown, expired_count = closed.expired
                %s
            from closed where parent.id = closed.id
            """.formatted(table, COUNTS.formatted(key), table, name.equals("operator_batches") ? ", title = null, body = null" : ""))
            .param("now", time(now)).update();
    }

    private void purge(Instant now) {
        purgeWhere("operator_previews", "id", "expires_at", "expires_at <= :now", now);
        purgeWhere("operator_receipts", "batch_id", "expires_at", "expires_at <= :now", now);
        purgeWhere("deliveries", "id", "finished_at", """
            finished_at <= cast(:now as timestamptz) - interval '720 hours'
                and (exists (select 1 from pinpop.retention_notification_weekly_runs w
                    where w.id = weekly_run_id and w.closed_at is not null)
                 or exists (select 1 from pinpop.retention_notification_operator_batches b
                    where b.id = operator_batch_id and b.closed_at is not null))
            """, now);
        purgeWhere("operator_batches", "id", "closed_at", """
            closed_at <= cast(:now as timestamptz) - interval '720 hours' and not exists (
                select 1 from pinpop.retention_notification_deliveries d
                where d.operator_batch_id = pinpop.retention_notification_operator_batches.id)
            """, now);
    }

    private void purgeWhere(String tableName, String key, String sortTime, String predicate, Instant now) {
        String table = "pinpop.retention_notification_" + tableName;
        this.jdbc.sql(("delete from %s where %s in (select %s from %s where %s "
            + "order by %s, %s limit 32)").formatted(table, key, key, table, predicate, sortTime, key))
            .param("now", time(now)).update();
    }

    public static byte[] digest(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 unavailable", ex); }
    }

    private static Queued queued(ResultSet rs, int ignored) throws SQLException {
        return new Queued(uuid(rs, "owner_id"), instant(rs, "available_at"), rs.getInt("attempts"), uuid(rs, "device_id"),
            rs.getLong("device_generation"), instant(rs, "attempt_window_ends_at"), instant(rs, "started_at"),
            rs.getObject("kst_friday", LocalDate.class), uuid(rs, "batch_id"), instant(rs, "opens_at"),
            instant(rs, "expires_at"), uuid(rs, "actor_id"), rs.getString("title"), rs.getString("body"));
    }

    private static Device device(ResultSet rs, int ignored) throws SQLException {
        return new Device(uuid(rs, "id"), uuid(rs, "installation_id"), uuid(rs, "installation_generation"),
            rs.getLong("client_generation"), new ExtractionDataCipher.Envelope(
                rs.getString("token_key_id"), rs.getBytes("token_nonce"), rs.getBytes("token_ciphertext")));
    }

    private static Receipt receipt(ResultSet rs) throws SQLException {
        return new Receipt(uuid(rs, "id"), instant(rs, "opens_at"), instant(rs, "expires_at"));
    }

    private static Timestamp time(Instant value) { return Timestamp.from(value); }
    private static UUID uuid(ResultSet rs, String column) throws SQLException { return rs.getObject(column, UUID.class); }
    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    public record Admission(Receipt receipt, int queued) {}
    public record StateChange(boolean operator, String status, String reason) {}

    private record ResolvedRow(UUID id, Destination destination, UUID card, boolean operator) {}
    private record PriorReceipt(Receipt receipt, UUID preview, boolean sameKey) {}
    private record Draft(Audience audience, String title, String body, LocalDate day, Instant expires) {}
    private record OrderedClaim(Claim claim, boolean operator, Instant availableAt) {}
    private record Owners(UUID owner, UUID actor) {}
    private record Queued(UUID owner, Instant availableAt, int attempts, UUID device, long generation, Instant retryDeadline,
        Instant started, LocalDate friday, UUID batchId, Instant opens, Instant expires, UUID actor, String title, String body) {}
    private record Device(UUID id, UUID installation, UUID installationGeneration, long generation,
        ExtractionDataCipher.Envelope token) {}
    private record Invalidation(UUID device, UUID owner, long generation) {}
}
