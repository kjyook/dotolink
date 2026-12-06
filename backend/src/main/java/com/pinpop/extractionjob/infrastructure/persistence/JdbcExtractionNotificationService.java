package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionNotificationUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.domain.ExtractionPurposeDigests;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

public final class JdbcExtractionNotificationService implements ExtractionNotificationUseCase {

	private final JdbcClient jdbc;
	private final TransactionTemplate transactions;
	private final ExtractionDigestKeys keys;
	private final ExtractionJobCursorCodec cursors;
	private final Clock clock;
	private final CheckNativeDeliverySessionUseCase sessions;
    private final boolean retentionAuthorized;
    private UUID epoch;
    private SocialSourceContract sourceContract = SocialSourceContract.LEGACY;
    /** A fresh request-scoped view; the template is never mutated. */
    public JdbcExtractionNotificationService forNaver(UUID dataEpoch) {
        return forNaver(dataEpoch, false);
    }
    public JdbcExtractionNotificationService forNaver(UUID dataEpoch, boolean includeTikTok) {
        return forNaver(dataEpoch, SocialSourceContract.tiktok(includeTikTok));
    }
    public JdbcExtractionNotificationService forNaver(UUID dataEpoch, SocialSourceContract contract) {
        var scoped = new JdbcExtractionNotificationService(jdbc, transactions, keys, cursors, clock, sessions, true);
        scoped.epoch = Objects.requireNonNull(dataEpoch);
        scoped.sourceContract = Objects.requireNonNull(contract);
        return scoped;
    }
    private String cursorContext() {
        return epoch == null ? null : "NAVER_V1:" + epoch + (sourceContract.wire() == null ? "" : ":" + sourceContract.wire());
    }
    private String profileSql(String alias, boolean exactEpoch) {
        String profile = epoch == null ? " and " + alias + ".result_profile<>'NAVER_V1'"
                : " and " + alias + ".result_profile='NAVER_V1'" + (exactEpoch ? " and " + alias + ".data_epoch=:epoch" : "");
        String platforms = switch (sourceContract) {
            case SOCIAL_V2 -> "'INSTAGRAM','TIKTOK','YOUTUBE'";
            case TIKTOK_V1 -> "'INSTAGRAM','TIKTOK'";
            default -> "'INSTAGRAM'";
        };
        return profile + " and coalesce(to_jsonb(" + alias + ")->>'source_platform', 'INSTAGRAM') in (" + platforms + ")";
    }


	public JdbcExtractionNotificationService(JdbcClient jdbc, TransactionTemplate transactions,
			ExtractionDigestKeys keys, ExtractionJobCursorCodec cursors, Clock clock,
			CheckNativeDeliverySessionUseCase sessions, boolean retentionAuthorized) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.keys = Objects.requireNonNull(keys, "keys");
		this.cursors = Objects.requireNonNull(cursors, "cursors");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.sessions = Objects.requireNonNull(sessions, "sessions");
		this.retentionAuthorized = retentionAuthorized;
	}

	@Override
	public Page list(UUID ownerId, int limit, String cursor) {
		if (ownerId == null || limit < 1 || limit > 50) return new Page(List.of(), null, Reason.REQUEST_INVALID);
		if (!retentionProjectionReady(ownerId)) {
			return new Page(List.of(), null, Reason.FEATURE_UNAVAILABLE);
		}
		ExtractionJobStore.Cursor after = null;
		try { if (cursor != null) after = this.cursors.decode(ownerId,cursor,cursorContext()); }
        catch(ExtractionJobCursorCodec.EpochExpired expired){return new Page(List.of(),null,Reason.PLACE_DATA_EPOCH_EXPIRED);}
		catch (IllegalArgumentException exception) { return new Page(List.of(), null, Reason.REQUEST_INVALID); }
		String cursorSql = after == null ? "" : " and (n.occurred_at, n.job_id) < (:after_at, :after_id)";
		JdbcClient.StatementSpec query = this.jdbc.sql(selectItems(cursorSql +
				" order by n.occurred_at desc, n.job_id desc limit :limit"))
				.param("owner", ownerId).param("epoch",epoch).param("limit", limit + 1);
		if (after != null) query = query.param("after_at", timestamp(after.createdAt()))
				.param("after_id", after.jobId());
		List<Item> all = query.query(this::item).list();
		List<Item> page = all.stream().limit(limit).toList();
		String next = all.size() > limit && !page.isEmpty() ? this.cursors.encode(ownerId,
				new ExtractionJobStore.Cursor(page.getLast().occurredAt(), page.getLast().jobId()),cursorContext()) : null;
		return new Page(page, next, null);
	}

	@Override
	public Summary summary(UUID ownerId) {
		if (ownerId == null) return new Summary(0, 0, 0, 0, null, Reason.REQUEST_INVALID);
		if (!retentionProjectionReady(ownerId)) {
			return new Summary(0, 0, 0, 0, null, Reason.FEATURE_UNAVAILABLE);
		}
		List<Item> items = this.jdbc.sql(selectItems(" order by n.occurred_at desc, n.job_id desc"))
				.param("owner", ownerId).param("epoch",epoch).query(this::item).list();
		long processing = items.stream().filter(item -> item.kind() == Kind.PROCESSING).count();
		long ready = items.stream().filter(item -> item.kind() == Kind.READY).count();
		long attention = items.stream().filter(item -> item.kind() == Kind.FAILED
				|| item.kind() == Kind.NO_CANDIDATE).count();
		long unread = items.stream().filter(Item::unread).count();
		Item highlight = items.stream().filter(item -> item.kind() == Kind.READY)
				.max(Comparator.comparing(Item::occurredAt).thenComparing(Item::jobId)).orElseGet(() ->
						items.stream().filter(item -> item.kind() == Kind.PROCESSING)
								.min(Comparator.comparing(Item::createdAt).thenComparing(Item::jobId))
								.orElseGet(() -> items.stream().filter(item -> item.kind() == Kind.FAILED
										|| item.kind() == Kind.NO_CANDIDATE)
										.max(Comparator.comparing(Item::occurredAt)
												.thenComparing(Item::jobId)).orElse(null)));
		return new Summary(processing, ready, attention, unread, highlight, null);
	}

	@Override
	public Resolution resolve(UUID ownerId, String resumeId) {
		if (ownerId == null || resumeId == null || !resumeId.matches("[A-Za-z0-9_-]{43}")) {
			return new Resolution(null, Reason.NOT_FOUND);
		}
		try {
			Instant now = this.clock.instant();
			for (String keyId : this.keys.keyIds().stream().sorted().toList()) {
				byte[] supplied = ExtractionPurposeDigests.hmac(this.keys.key(keyId),
						"pinpop.extraction-push.resume-digest.v1", resumeId);
				List<ResumeRow> matches = this.jdbc.sql("""
						select d.job_id, d.resume_digest_key_id, d.resume_digest, d.expires_at,
					       device.session_id, device.expires_at as device_expires_at
					from pinpop.extraction_job_push_deliveries d
					join pinpop.extraction_jobs j on j.id = d.job_id and j.owner_id = d.owner_id
					join pinpop.native_notification_devices device
					  on device.id = d.device_id and device.owner_id = d.owner_id
					  and device.client_generation = d.device_generation and device.status = 'ACTIVE'
						where d.owner_id = :owner and d.resume_digest_key_id = :key_id
						  and d.resume_digest = :digest
						"""+profileSql("j",false)).param("owner", ownerId).param("epoch",epoch).param("key_id", keyId)
						.param("digest", supplied).query((result, number) -> new ResumeRow(
								result.getObject("job_id", UUID.class), result.getString("resume_digest_key_id"),
								result.getBytes("resume_digest"), instant(result, "expires_at"),
								result.getObject("session_id", UUID.class),
								instant(result, "device_expires_at"))).list();
				if (matches.size() != 1) continue;
				ResumeRow row = matches.getFirst();
				if (!ExtractionJobRequestDigests.constantTimeEquals(row.digest(), supplied)) continue;
				if (!now.isBefore(row.deviceExpiresAt())
						|| this.sessions.check(ownerId, row.sessionId())
								!= CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE) {
					continue;
				}
				return now.isBefore(row.expiresAt())
						? new Resolution(row.jobId(), null) : new Resolution(null, Reason.EXPIRED);
			}
			return new Resolution(null, Reason.NOT_FOUND);
		}
		catch (RuntimeException exception) { return new Resolution(null, Reason.FEATURE_UNAVAILABLE); }
	}

	@Override
	public Reason markRead(UUID ownerId, UUID jobId, long notificationRevision) {
        return markRead(ownerId,jobId,notificationRevision,()->Reason.OK);
    }
    Reason markRead(UUID ownerId,UUID jobId,long notificationRevision,java.util.function.Supplier<Reason> authorize) {
		if (ownerId == null || jobId == null || notificationRevision < 1 || notificationRevision > 3) {
			return Reason.REQUEST_INVALID;
		}
		if (!retentionProjectionReady(ownerId)) return Reason.FEATURE_UNAVAILABLE;
		try {
			return this.transactions.execute(status -> {
                Reason permitted=authorize.get();if(permitted!=Reason.OK)return permitted;
				Integer current = this.jdbc.sql("""
						select notification_revision from pinpop.extraction_job_notifications
						where job_id = :job and owner_id = :owner and exists(select 1 from pinpop.extraction_jobs j where j.id=job_id and j.owner_id=:owner""" + profileSql("j",true) + """
                        ) for update
						""").param("job", jobId).param("owner", ownerId).param("epoch",epoch).query(Integer.class).optional().orElse(null);
				if (current == null) return Reason.NOT_FOUND;
				if (notificationRevision > current) return Reason.REQUEST_INVALID;
				this.jdbc.sql("""
						update pinpop.extraction_job_notifications
						set read_revision = greatest(read_revision, :revision)
						where job_id = :job and owner_id = :owner
						""").param("revision", notificationRevision).param("job", jobId)
						.param("owner", ownerId).param("epoch",epoch).update();
				return Reason.OK;
			});
		}
		catch (RuntimeException exception) { return Reason.FEATURE_UNAVAILABLE; }
	}

	private String selectItems(String tail) {
		return """
				select n.job_id, n.notification_revision,
				 case when j.expires_at <= transaction_timestamp() then 'EXPIRED'
				      when j.retention_revoked_at is not null then 'FAILED' else n.kind end as effective_kind,
				 n.created_at, n.occurred_at, n.expires_at,
				 case when j.expires_at <= transaction_timestamp() then false
				      else n.read_revision < n.notification_revision end as unread
				from pinpop.extraction_job_notifications n
				join pinpop.extraction_jobs j on j.id = n.job_id and j.owner_id = n.owner_id
				where n.owner_id = :owner and j.dismissed_at is null
				  and j.tombstone_expires_at > transaction_timestamp()
				""" + profileSql("j",true) + tail;
	}

	private boolean retentionProjectionReady(UUID ownerId) {
		if (this.retentionAuthorized) return true;
		return this.jdbc.sql("""
				select count(*) from pinpop.extraction_jobs
				where owner_id = :owner and result_profile<>'NAVER_V1' and retention_revoked_at is null
				  and status in ('QUEUED', 'PROCESSING', 'READY')
				  and expires_at > transaction_timestamp()
				  and tombstone_expires_at > transaction_timestamp()
				""").param("owner", ownerId).param("epoch",epoch).query(Long.class).single() == 0L;
	}

	private Item item(ResultSet result, int number) throws SQLException {
		return new Item(result.getObject("job_id", UUID.class),
				result.getLong("notification_revision"), Kind.valueOf(result.getString("effective_kind")),
				instant(result, "created_at"), instant(result, "occurred_at"),
				instant(result, "expires_at"), result.getBoolean("unread"));
	}

	private static Instant instant(ResultSet row, String column) throws SQLException {
		return row.getObject(column, OffsetDateTime.class).toInstant();
	}
	private static OffsetDateTime timestamp(Instant value) { return value.atOffset(ZoneOffset.UTC); }
	private record ResumeRow(UUID jobId, String keyId, byte[] digest, Instant expiresAt,
			UUID sessionId, Instant deviceExpiresAt) {}
}
