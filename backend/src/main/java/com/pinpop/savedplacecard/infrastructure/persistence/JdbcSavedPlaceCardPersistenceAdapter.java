package com.pinpop.savedplacecard.infrastructure.persistence;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceFailure;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceFailure.Kind;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistencePort;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult.Item;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceResult.Outcome;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardV3ReplayVerifierPort;
import com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests;
import com.pinpop.savedplacecard.domain.SavedPlaceCardBatch;
import com.pinpop.savedplacecard.domain.SourceInformationComparison;
import com.pinpop.savedplacecard.domain.SourceInformationChoice;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds;
import com.pinpop.savedplacecard.domain.SavedPlaceCardPersistenceIds.SelectionIds;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Plain JDBC adapter; callers must invoke it inside the bootstrap-owned transaction. */
public final class JdbcSavedPlaceCardPersistenceAdapter
		implements SavedPlaceCardPersistencePort {

	private static final long MAX_SAFE_REVISION = 9_007_199_254_740_991L;

	private static final String RESPONSE_SCHEMA_VERSION = "saved-place-card-batch.v1";

	private final JdbcClient jdbc;
    private final java.util.function.BooleanSupplier myHomeEnabled;

	public JdbcSavedPlaceCardPersistenceAdapter(JdbcClient jdbc) {
		this(jdbc, () -> false);
    }
    public JdbcSavedPlaceCardPersistenceAdapter(JdbcClient jdbc, java.util.function.BooleanSupplier myHomeEnabled) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.myHomeEnabled = Objects.requireNonNull(myHomeEnabled, "myHomeEnabled");
	}
    /** Enabled composition calls before extraction authority can take its owner SHARE lock. */
    public void prepareMyHomeSourceOwner(UUID owner) {
        if (!myHomeEnabled.getAsBoolean()) return;
        lockOwner(owner, true);
    }

	@Override
	public SavedPlaceCardPersistenceResult save(
			SavedPlaceCardBatch batch, SavedPlaceCardPersistenceIds ids) {
		return save(batch, ids, null);
	}

	@Override
	public SavedPlaceCardPersistenceResult save(
			SavedPlaceCardBatch batch, SavedPlaceCardPersistenceIds ids,
			SavedPlaceCardV3ReplayVerifierPort.Binding replayBinding) {
		validateIdentifiers(batch, ids, replayBinding);
		boolean libraryUserStateAvailable = successfulV9();
		Instant databaseNow = this.jdbc.sql("select transaction_timestamp()")
				.query((rows, rowNumber) -> instant(rows, 1))
				.single();
        boolean selectionAvailable = JdbcSourceInformationRepository.schemaAvailable(jdbc);
        lockOwner(batch.ownerId(), selectionAvailable);
        // Serialize same-owner saves before checking absent cards. A committed replay wins over stale choices.
        boolean committed = this.jdbc.sql("select exists (select 1 from pinpop.saved_place_card_batch_requests where user_id = :owner and idempotency_digest = :digest)")
                .param("owner", batch.ownerId()).param("digest", batch.idempotencyDigest()).query(Boolean.class).single();
        if (committed) {
            Admission existing = admitRequest(batch, ids.requestId(), databaseNow, replayBinding);
            if (existing.firstExecution()) throw failure(Kind.INVARIANT);
            return new SavedPlaceCardPersistenceResult(SavedPlaceCardPersistenceResult.Admission.REPLAY, replay(batch, existing.requestId()));
        }
        if (batch.selections().stream().anyMatch(s -> "MANUAL_USER_SELECTED".equals(s.sourceOrigin()) && s.sourceContextReference() != null)
                && !ManualSourceContextCatalog.ready(jdbc))
            throw new org.springframework.dao.DataAccessResourceFailureException("manual source context unavailable");
        Map<Integer, SourceInformationComparison> comparisons = new HashMap<>();
        if (selectionAvailable) {
            for (var comparison : new JdbcSourceInformationRepository(jdbc).compare(batch, true)) {
                if (batch.userConfirmedRoute() && !comparison.accepts(batch.sourceInformationChoices().get(comparison.ordinal())))
                    throw failure(Kind.SOURCE_INFORMATION_STALE);
                comparisons.put(comparison.ordinal(), comparison);
            }
        } else if (!batch.sourceInformationChoices().isEmpty()) throw failure(Kind.INVARIANT);
        Admission admission = admitRequest(batch, ids.requestId(), databaseNow, replayBinding);
		if (!admission.firstExecution()) {
			return new SavedPlaceCardPersistenceResult(
					SavedPlaceCardPersistenceResult.Admission.REPLAY,
					replay(batch, admission.requestId()));
		}
		List<Item> allAlreadySaved = batch.selections().stream().anyMatch(item -> item.userConfirmed() != null)
                ? null : findAllAlreadySaved(batch, libraryUserStateAvailable);
		if (allAlreadySaved != null) {
			insertResults(admission.requestId(), batch.ownerId(), allAlreadySaved);
			return new SavedPlaceCardPersistenceResult(
					SavedPlaceCardPersistenceResult.Admission.FIRST_EXECUTION,
					allAlreadySaved);
		}

		List<SavedPlaceCardBatch.Selection> lockOrder = batch.selections().stream()
                .filter(item -> item.userConfirmed() == null)
				.sorted(Comparator.comparing(SavedPlaceCardBatch.Selection::provider)
						.thenComparing(SavedPlaceCardBatch.Selection::providerPlaceId))
				.toList();
		Map<Integer, SelectionIds> identifiers = selectionIdentifiers(ids);
		for (SavedPlaceCardBatch.Selection selection : lockOrder) {
			SelectionIds selectionIds = identifiers.get(selection.ordinal());
			insertProviderPlace(selection, selectionIds, databaseNow);
		}
		Map<Integer, ProviderPlace> providerPlaces = new HashMap<>();
		for (SavedPlaceCardBatch.Selection selection : lockOrder) {
			providerPlaces.put(selection.ordinal(), lockProviderPlace(selection));
		}

		Map<Integer, UUID> snapshots = new HashMap<>();
		for (SavedPlaceCardBatch.Selection selection : lockOrder) {
			ProviderPlace place = providerPlaces.get(selection.ordinal());
			UUID snapshotId = ingestSnapshot(
					selection, identifiers.get(selection.ordinal()).providerSnapshotId(),
					place, databaseNow);
			snapshots.put(selection.ordinal(), snapshotId);
		}

		UUID sourceId = insertOrFindSource(batch, ids.sourceId());
		Map<Integer, Item> items = new HashMap<>();
		for (SavedPlaceCardBatch.Selection selection : lockOrder) {
			Item item = saveCard(
					batch.ownerId(), sourceId, selection, providerPlaces.get(selection.ordinal()),
					snapshots.get(selection.ordinal()), identifiers.get(selection.ordinal()).cardId(),
					batch.sourceContextReference(), databaseNow, libraryUserStateAvailable,
                    comparisons.get(selection.ordinal()), batch.sourceInformationChoices().get(selection.ordinal()));
			items.put(selection.ordinal(), item);
		}
        for (var selection : batch.selections().stream().filter(item -> item.userConfirmed() != null)
                .sorted(Comparator.comparing(item -> item.userConfirmed().draftId())).toList()) {
            items.put(selection.ordinal(), savePrivateCard(batch.ownerId(), sourceId, selection,
                    identifiers.get(selection.ordinal()).cardId(), databaseNow));
        }
		List<Item> orderedItems = batch.selections().stream()
				.map(selection -> items.get(selection.ordinal()))
				.toList();
		insertResults(admission.requestId(), batch.ownerId(), orderedItems);
		return new SavedPlaceCardPersistenceResult(
				SavedPlaceCardPersistenceResult.Admission.FIRST_EXECUTION,
				orderedItems);
	}

	/**
	 * Preserves the accepted all-ALREADY_SAVED zero-mutation fast path. A missing source,
	 * provider, card or link means this is not that case and normal persistence continues.
	 */
	private List<Item> findAllAlreadySaved(
			SavedPlaceCardBatch batch, boolean libraryUserStateAvailable) {
		Optional<UUID> sourceId = this.jdbc.sql("""
				select id from pinpop.user_sources
				where user_id = :user_id and platform = :platform
				  and normalized_url = :normalized_url
				""")
				.param("user_id", batch.ownerId())
				.param("platform", batch.source().platform())
				.param("normalized_url", batch.source().normalizedUrl())
				.query(UUID.class)
				.optional();
		if (sourceId.isEmpty()) {
			return null;
		}
		List<Item> items = new java.util.ArrayList<>();
		for (SavedPlaceCardBatch.Selection selection : batch.selections()) {
			String storageProjection = libraryUserStateAvailable
					? ", card.storage_state\n" : ", 'ACTIVE' as storage_state\n";
			Optional<ExistingCard> existing = this.jdbc.sql("""
					select card.id, card.provider_place_fk, card.revision
					""" + storageProjection + """
					from pinpop.provider_places place
					join pinpop.user_place_cards card
					  on card.provider_place_fk = place.id and card.user_id = :user_id
					join pinpop.user_place_card_sources link
					  on link.card_id = card.id and link.source_id = :source_id
					where place.provider = :provider
					  and place.provider_place_id = :provider_place_id
					""")
					.param("user_id", batch.ownerId())
					.param("source_id", sourceId.get())
					.param("provider", selection.provider())
					.param("provider_place_id", selection.providerPlaceId())
					.query((rows, rowNumber) -> new ExistingCard(
							rows.getObject("id", UUID.class),
							rows.getObject("provider_place_fk", UUID.class),
							rows.getLong("revision"), rows.getString("storage_state")))
					.optional();
			if (existing.isEmpty() || !"ACTIVE".equals(existing.get().storageState())) {
				return null;
			}
			ExistingCard card = existing.get();
			items.add(new Item(selection.ordinal(), card.id(), card.providerPlaceId(),
					Outcome.ALREADY_SAVED, card.revision()));
		}
		return List.copyOf(items);
	}

	private Admission admitRequest(SavedPlaceCardBatch batch, UUID requestId, Instant now,
			SavedPlaceCardV3ReplayVerifierPort.Binding replayBinding) {
		if (replayBinding == null) {
			return admitLegacyRequest(batch, requestId, now);
		}
		int inserted = this.jdbc.sql("""
				insert into pinpop.saved_place_card_batch_requests (
				  id, user_id, idempotency_digest, request_fingerprint,
				  created_at, completed_at, response_schema_version,
				  v3_replay_key_id, v3_replay_verifier
				) values (
				  :id, :user_id, :idempotency_digest, :request_fingerprint,
				  :created_at, :completed_at, :schema_version, :v3_key, :v3_verifier
				)
				on conflict (user_id, idempotency_digest) do nothing
				""")
				.param("id", requestId)
				.param("user_id", batch.ownerId())
				.param("idempotency_digest", batch.idempotencyDigest())
				.param("request_fingerprint", batch.requestFingerprint())
				.param("created_at", timestamp(now))
				.param("completed_at", timestamp(now))
				.param("schema_version", RESPONSE_SCHEMA_VERSION)
				.param("v3_key", replayBinding == null ? null : replayBinding.keyId())
				.param("v3_verifier", replayBinding == null ? null : replayBinding.verifier())
				.update();
		if (inserted == 1) {
			return new Admission(requestId, true);
		}
		ExistingRequest existing = this.jdbc.sql("""
				select id, request_fingerprint, completed_at,
				       v3_replay_key_id, v3_replay_verifier
				from pinpop.saved_place_card_batch_requests
				where user_id = :user_id and idempotency_digest = :idempotency_digest
				""")
				.param("user_id", batch.ownerId())
				.param("idempotency_digest", batch.idempotencyDigest())
				.query((rows, rowNumber) -> new ExistingRequest(
						rows.getObject("id", UUID.class),
						rows.getBytes("request_fingerprint"),
						instant(rows, "completed_at"), rows.getString("v3_replay_key_id"),
						rows.getBytes("v3_replay_verifier")))
				.optional()
				.orElseThrow(() -> failure(Kind.INVARIANT));
		if (existing.replayKeyId() != null
				&& (replayBinding == null
						|| !existing.replayKeyId().equals(replayBinding.keyId())
						|| !java.security.MessageDigest.isEqual(
								existing.replayVerifier(), replayBinding.verifier()))) {
			throw failure(Kind.IDEMPOTENCY_CONFLICT);
		}
		if (!Arrays.equals(existing.fingerprint(), batch.requestFingerprint())) {
			throw failure(Kind.IDEMPOTENCY_CONFLICT);
		}
		if (existing.completedAt() == null) {
			throw failure(Kind.INVARIANT);
		}
		return new Admission(existing.id(), false);
	}

	private Admission admitLegacyRequest(
			SavedPlaceCardBatch batch, UUID requestId, Instant now) {
		int inserted = this.jdbc.sql("""
				insert into pinpop.saved_place_card_batch_requests (
				  id, user_id, idempotency_digest, request_fingerprint,
				  created_at, completed_at, response_schema_version
				) values (
				  :id, :user_id, :idempotency_digest, :request_fingerprint,
				  :created_at, :completed_at, :schema_version
				)
				on conflict (user_id, idempotency_digest) do nothing
				""")
				.param("id", requestId)
				.param("user_id", batch.ownerId())
				.param("idempotency_digest", batch.idempotencyDigest())
				.param("request_fingerprint", batch.requestFingerprint())
				.param("created_at", timestamp(now))
				.param("completed_at", timestamp(now))
				.param("schema_version", RESPONSE_SCHEMA_VERSION)
				.update();
		if (inserted == 1) return new Admission(requestId, true);
		ExistingRequest existing = this.jdbc.sql("""
				select id, request_fingerprint, completed_at
				from pinpop.saved_place_card_batch_requests
				where user_id = :user_id and idempotency_digest = :idempotency_digest
				""")
				.param("user_id", batch.ownerId())
				.param("idempotency_digest", batch.idempotencyDigest())
				.query((rows, rowNumber) -> new ExistingRequest(
						rows.getObject("id", UUID.class),
						rows.getBytes("request_fingerprint"),
						instant(rows, "completed_at"), null, null))
				.optional()
				.orElseThrow(() -> failure(Kind.INVARIANT));
		if (!Arrays.equals(existing.fingerprint(), batch.requestFingerprint())) {
			throw failure(Kind.IDEMPOTENCY_CONFLICT);
		}
		if (existing.completedAt() == null) throw failure(Kind.INVARIANT);
		return new Admission(existing.id(), false);
	}

	private List<Item> replay(
			SavedPlaceCardBatch batch, UUID requestId) {
		List<Item> items = this.jdbc.sql("""
				select result.item_ordinal, result.card_id, card.provider_place_fk,
				       result.outcome, result.revision
				from pinpop.saved_place_card_batch_results result
				join pinpop.user_place_cards card on card.id = result.card_id
				where result.request_id = :request_id and result.user_id = :user_id
				order by item_ordinal
				""")
				.param("request_id", requestId)
				.param("user_id", batch.ownerId())
				.query((rows, rowNumber) -> new Item(
						rows.getInt("item_ordinal"), rows.getObject("card_id", UUID.class),
						rows.getObject("provider_place_fk", UUID.class),
						Outcome.valueOf(rows.getString("outcome")), rows.getLong("revision")))
				.list();
		if (items.size() != batch.selections().size()) {
			throw failure(Kind.INVARIANT);
		}
		for (int ordinal = 0; ordinal < items.size(); ordinal++) {
			if (items.get(ordinal).selectionIndex() != ordinal) {
				throw failure(Kind.INVARIANT);
			}
		}
		return List.copyOf(items);
	}

	private void lockOwner(UUID ownerId, boolean serializeChoices) {
		boolean present = this.jdbc.sql("""
				select id from pinpop.auth_users where id = :user_id
				""" + (myHomeEnabled.getAsBoolean() ? " for no key update" : serializeChoices ? " for update" : " for share"))
				.param("user_id", ownerId)
				.query(UUID.class)
				.optional()
				.isPresent();
		if (!present) {
			throw failure(Kind.OWNER_MISSING);
		}
	}

	private void insertProviderPlace(
			SavedPlaceCardBatch.Selection selection,
			SelectionIds ids,
			Instant now) {
		this.jdbc.sql("""
				insert into pinpop.provider_places (
				  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
				) values (
				  :id, :provider, :provider_place_id, :snapshot_id, :created_at, :updated_at
				)
				on conflict (provider, provider_place_id) do nothing
				""")
				.param("id", ids.providerPlaceId())
				.param("provider", selection.provider())
				.param("provider_place_id", selection.providerPlaceId())
				.param("snapshot_id", ids.providerSnapshotId())
				.param("created_at", timestamp(now))
				.param("updated_at", timestamp(now))
				.update();
	}

	private ProviderPlace lockProviderPlace(SavedPlaceCardBatch.Selection selection) {
		return this.jdbc.sql("""
				select id, current_snapshot_id
				from pinpop.provider_places
				where provider = :provider and provider_place_id = :provider_place_id
				for update
				""")
				.param("provider", selection.provider())
				.param("provider_place_id", selection.providerPlaceId())
				.query((rows, rowNumber) -> new ProviderPlace(
						rows.getObject("id", UUID.class),
						rows.getObject("current_snapshot_id", UUID.class)))
				.optional()
				.orElseThrow(() -> failure(Kind.INVARIANT));
	}

	private UUID ingestSnapshot(
			SavedPlaceCardBatch.Selection selection,
			UUID proposedSnapshotId,
			ProviderPlace place,
			Instant now) {
		this.jdbc.sql("""
				insert into pinpop.provider_place_snapshots (
				  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
				  observation_digest, recorded_at, place_name, category_name,
				  category_group_code, category_group_name, phone, address_name,
				  road_address_name, longitude, latitude, place_url
				) values (
				  :id, :provider_place_fk, :provider_observed_at, :handoff_snapshot_revision,
				  :observation_digest, :recorded_at, :place_name, :category_name,
				  :category_group_code, :category_group_name, :phone, :address_name,
				  :road_address_name, :longitude, :latitude, :place_url
				)
				on conflict (
				  provider_place_fk, provider_observed_at,
				  handoff_snapshot_revision, observation_digest
				) do nothing
				""")
				.param("id", proposedSnapshotId)
				.param("provider_place_fk", place.id())
				.param("provider_observed_at", timestamp(selection.providerObservedAt()))
				.param("handoff_snapshot_revision", selection.handoffSnapshotRevision())
				.param("observation_digest", selection.observationDigest())
				.param("recorded_at", timestamp(now))
				.param("place_name", selection.placeName())
				.param("category_name", selection.categoryName())
				.param("category_group_code", selection.categoryGroupCode())
				.param("category_group_name", selection.categoryGroupName())
				.param("phone", selection.phone())
				.param("address_name", selection.addressName())
				.param("road_address_name", selection.roadAddressName())
				.param("longitude", selection.longitude())
				.param("latitude", selection.latitude())
				.param("place_url", selection.placeUrl())
				.update();

		Snapshot incoming = findExactSnapshot(place.id(), selection);
		if (!incoming.matches(selection)) {
			throw failure(Kind.INVARIANT);
		}
		Snapshot current = findSnapshot(place.id(), place.currentSnapshotId());
		if (compareTuple(incoming, current) > 0) {
			int updated = this.jdbc.sql("""
					update pinpop.provider_places
					set current_snapshot_id = :snapshot_id,
					    updated_at = greatest(updated_at, :updated_at)
					where id = :provider_place_id
					""")
					.param("snapshot_id", incoming.id())
					.param("updated_at", timestamp(now))
					.param("provider_place_id", place.id())
					.update();
			if (updated != 1) {
				throw failure(Kind.INVARIANT);
			}
		}
		return incoming.id();
	}

	private Snapshot findExactSnapshot(UUID providerPlaceId,
			SavedPlaceCardBatch.Selection selection) {
		return this.jdbc.sql(snapshotSelect("""
				where provider_place_fk = :provider_place_fk
				  and provider_observed_at = :provider_observed_at
				  and handoff_snapshot_revision = :handoff_snapshot_revision
				  and observation_digest = :observation_digest
				"""))
				.param("provider_place_fk", providerPlaceId)
				.param("provider_observed_at", timestamp(selection.providerObservedAt()))
				.param("handoff_snapshot_revision", selection.handoffSnapshotRevision())
				.param("observation_digest", selection.observationDigest())
				.query((rows, rowNumber) -> snapshot(rows))
				.optional()
				.orElseThrow(() -> failure(Kind.INVARIANT));
	}

	private Snapshot findSnapshot(UUID providerPlaceId, UUID snapshotId) {
		return this.jdbc.sql(snapshotSelect("""
				where provider_place_fk = :provider_place_fk and id = :snapshot_id
				"""))
				.param("provider_place_fk", providerPlaceId)
				.param("snapshot_id", snapshotId)
				.query((rows, rowNumber) -> snapshot(rows))
				.optional()
				.orElseThrow(() -> failure(Kind.INVARIANT));
	}

	private UUID insertOrFindSource(SavedPlaceCardBatch batch, UUID proposedSourceId) {
		SavedPlaceCardBatch.Source source = batch.source();
		SavedPlaceCardBatch.Preview preview = source.preview();
		this.jdbc.sql("""
				insert into pinpop.user_sources (
				  id, user_id, platform, normalized_url, resolved_content_type,
				  preview_url, preview_observed_at, retention_class
				) values (
				  :id, :user_id, :platform, :normalized_url, :resolved_content_type,
				  :preview_url, :preview_observed_at, :retention_class
				)
				on conflict (user_id, platform, normalized_url) do nothing
				""")
				.param("id", proposedSourceId)
				.param("user_id", batch.ownerId())
				.param("platform", source.platform())
				.param("normalized_url", source.normalizedUrl())
				.param("resolved_content_type", source.resolvedContentType())
				.param("preview_url", preview == null ? null : preview.url())
				.param("preview_observed_at",
						preview == null ? null : timestamp(preview.observedAt()))
				.param("retention_class", preview == null ? null : preview.retentionClass())
				.update();
		return this.jdbc.sql("""
				select id from pinpop.user_sources
				where user_id = :user_id and platform = :platform
				  and normalized_url = :normalized_url
				""")
				.param("user_id", batch.ownerId())
				.param("platform", source.platform())
				.param("normalized_url", source.normalizedUrl())
				.query(UUID.class)
				.optional()
				.orElseThrow(() -> failure(Kind.INVARIANT));
	}

	private Item saveCard(
			UUID ownerId,
			UUID sourceId,
			SavedPlaceCardBatch.Selection selection,
			ProviderPlace place,
			UUID snapshotId,
			UUID proposedCardId,
			SavedPlaceCardBatch.SourceContextReference sourceContextReference,
			Instant now,
			boolean libraryUserStateAvailable, SourceInformationComparison comparison, SourceInformationChoice choice) {
		int inserted = this.jdbc.sql("""
				insert into pinpop.user_place_cards (
				  id, user_id, provider_place_fk, storage_state, representative_source_id,
				  saved_at, last_saved_at, updated_at, revision
				) values (
				  :id, :user_id, :provider_place_fk, 'ACTIVE', :representative_source_id,
				  :saved_at, :last_saved_at, :updated_at, 1
				)
				on conflict (user_id, provider_place_fk) do nothing
				""")
				.param("id", proposedCardId)
				.param("user_id", ownerId)
				.param("provider_place_fk", place.id())
				.param("representative_source_id", sourceId)
				.param("saved_at", timestamp(now))
				.param("last_saved_at", timestamp(now))
				.param("updated_at", timestamp(now))
				.update();
		String storageProjection = libraryUserStateAvailable
				? ", storage_state\n" : ", 'ACTIVE' as storage_state\n";
		Card card = this.jdbc.sql("""
				select id, representative_source_id, revision
				""" + storageProjection + """
				from pinpop.user_place_cards
				where user_id = :user_id and provider_place_fk = :provider_place_fk
				for update
				""")
				.param("user_id", ownerId)
				.param("provider_place_fk", place.id())
				.query((rows, rowNumber) -> new Card(
						rows.getObject("id", UUID.class),
						rows.getObject("representative_source_id", UUID.class),
						rows.getLong("revision"), rows.getString("storage_state")))
				.optional()
				.orElseThrow(() -> failure(Kind.INVARIANT));
		if (inserted == 1) {
			if (!card.id().equals(proposedCardId)
					|| !card.representativeSourceId().equals(sourceId)
					|| card.revision() != 1) {
				throw failure(Kind.INVARIANT);
			}
			insertLink(card.id(), sourceId, ownerId, place.id(), snapshotId,
					selection, sourceContextReference, now);
            selectInformationSource(card.id(), sourceId, comparison, choice);
			return new Item(
					selection.ordinal(), card.id(), place.id(), Outcome.CREATED, 1,
                    "KAKAO".equals(selection.provider()), "KAKAO".equals(selection.provider()) ? now : null);
		}
		if ("REMOVED".equals(card.storageState())) {
			if (!libraryUserStateAvailable || card.revision() >= MAX_SAFE_REVISION) {
				throw failure(card.revision() >= MAX_SAFE_REVISION
						? Kind.REVISION_LIMIT : Kind.INVARIANT);
			}
			boolean linked = linkExists(card.id(), sourceId);
			if (!linked) {
				insertLink(card.id(), sourceId, ownerId, place.id(), snapshotId,
						selection, sourceContextReference, now);
            selectInformationSource(card.id(), sourceId, comparison, choice);
			}
			long nextRevision = card.revision() + 1;
			int restored = this.jdbc.sql("""
					update pinpop.user_place_cards
					set storage_state = 'ACTIVE', is_favorite = false, removed_at = null,
					    last_saved_at = greatest(last_saved_at, :last_saved_at),
					    updated_at = greatest(updated_at, :updated_at), revision = :revision
					where id = :card_id and user_id = :user_id
					  and revision = :previous_revision and storage_state = 'REMOVED'
					""")
					.param("last_saved_at", timestamp(now))
					.param("updated_at", timestamp(now))
					.param("revision", nextRevision)
					.param("card_id", card.id())
					.param("user_id", ownerId)
					.param("previous_revision", card.revision())
					.update();
			if (restored != 1) {
				throw failure(Kind.INVARIANT);
			}
			return new Item(selection.ordinal(), card.id(), place.id(),
					Outcome.CREATED, nextRevision);
		}
		if (!"ACTIVE".equals(card.storageState())) {
			throw failure(Kind.INVARIANT);
		}
		boolean linked = linkExists(card.id(), sourceId);
		if (linked) {
			return new Item(
					selection.ordinal(), card.id(), place.id(),
					Outcome.ALREADY_SAVED, card.revision());
		}
		if (card.revision() >= MAX_SAFE_REVISION) {
			throw failure(Kind.REVISION_LIMIT);
		}
		insertLink(card.id(), sourceId, ownerId, place.id(), snapshotId,
				selection, sourceContextReference, now);
            selectInformationSource(card.id(), sourceId, comparison, choice);
		long nextRevision = card.revision() + 1;
		int updated = this.jdbc.sql("""
				update pinpop.user_place_cards
				set last_saved_at = greatest(last_saved_at, :last_saved_at),
				    updated_at = greatest(updated_at, :updated_at),
				    revision = :revision
				where id = :card_id and user_id = :user_id and revision = :previous_revision
				""")
				.param("last_saved_at", timestamp(now))
				.param("updated_at", timestamp(now))
				.param("revision", nextRevision)
				.param("card_id", card.id())
				.param("user_id", ownerId)
				.param("previous_revision", card.revision())
				.update();
		if (updated != 1) {
			throw failure(Kind.INVARIANT);
		}
		return new Item(
				selection.ordinal(), card.id(), place.id(),
				Outcome.SOURCE_ATTACHED, nextRevision);
	}

    private void selectInformationSource(UUID cardId, UUID incomingSourceId,
            SourceInformationComparison comparison, SourceInformationChoice choice) {
        if (comparison == null) return;
        UUID selected = comparison.selectedSourceId(incomingSourceId, choice);
        if (selected == null) return;
        int updated = jdbc.sql("""
            update pinpop.user_place_cards set selected_source_information_source_id = :source
            where id = :card and selected_source_information_source_id is distinct from :source
            """).param("card", cardId).param("source", selected).update();
        if (updated > 1) throw failure(Kind.INVARIANT);
    }

    /** Reuses the exact legacy personal-card semantics inside a caller-owned neutral mixed transaction. */
    public Item savePrivate(UUID owner,UUID source,com.pinpop.savedplacecard.domain.UserConfirmedPlace place,Instant now){
        return savePrivateCard(owner,source,SavedPlaceCardBatch.Selection.userConfirmed(0,place),UUID.randomUUID(),now);
    }
    private Item savePrivateCard(UUID ownerId, UUID sourceId, SavedPlaceCardBatch.Selection selection,
            UUID proposedCardId, Instant now) {
        var value = selection.userConfirmed();
        int inserted = this.jdbc.sql("""
            insert into pinpop.user_place_cards (id, user_id, place_origin, provider_place_fk,
                storage_state, representative_source_id, saved_at, last_saved_at, updated_at, revision,
                user_confirmed_draft_id, user_confirmed_name, user_confirmed_address,
                user_confirmed_longitude, user_confirmed_latitude, user_confirmed_note, user_confirmed_at)
            values (:id, :owner, 'USER_CONFIRMED', null, 'ACTIVE', :source, :now, :now, :now, 1,
                :draft, :name, :address, :longitude, :latitude, :note, :now)
            on conflict (user_id, user_confirmed_draft_id) do nothing
            """).param("id", proposedCardId).param("owner", ownerId).param("source", sourceId)
            .param("now", timestamp(now)).param("draft", value.draftId()).param("name", value.name())
            .param("address", value.address()).param("longitude", value.longitude())
            .param("latitude", value.latitude()).param("note", value.note()).update();
        var existing = this.jdbc.sql("""
            select id, representative_source_id, revision, storage_state, user_confirmed_draft_id,
                user_confirmed_name, user_confirmed_address, user_confirmed_longitude,
                user_confirmed_latitude, user_confirmed_note
            from pinpop.user_place_cards where user_id = :owner and user_confirmed_draft_id = :draft for update
            """).param("owner", ownerId).param("draft", value.draftId()).query((row, ordinal) ->
                new PrivateCard(new Card(row.getObject("id", UUID.class), row.getObject("representative_source_id", UUID.class),
                    row.getLong("revision"), row.getString("storage_state")),
                    new com.pinpop.savedplacecard.domain.UserConfirmedPlace(row.getObject("user_confirmed_draft_id", UUID.class),
                        row.getString("user_confirmed_name"), row.getString("user_confirmed_address"),
                        row.getString("user_confirmed_longitude"), row.getString("user_confirmed_latitude"), row.getString("user_confirmed_note"))))
            .optional().orElseThrow(() -> failure(Kind.INVARIANT));
        Card card = existing.card();
        if (!existing.place().equals(value) || !card.representativeSourceId().equals(sourceId)) throw failure(Kind.DRAFT_CONFLICT);
        if (inserted == 1) {
            this.jdbc.sql("""
                insert into pinpop.user_place_card_sources (card_id, source_id, user_id, place_origin,
                    provider_place_fk, provider_snapshot_id, linked_at, ai_annotation)
                values (:card, :source, :owner, 'USER_CONFIRMED', null, null, :now,
                    '{"schemaVersion":"saved-place-card-source-annotation.v3","origin":"USER_CONFIRMED"}'::jsonb)
                """).param("card", card.id()).param("source", sourceId).param("owner", ownerId).param("now", timestamp(now)).update();
            return new Item(selection.ordinal(), card.id(), null, Outcome.CREATED, card.revision());
        }
        if (!linkExists(card.id(), sourceId)) throw failure(Kind.INVARIANT);
        if ("REMOVED".equals(card.storageState())) {
            if (card.revision() >= MAX_SAFE_REVISION) throw failure(Kind.REVISION_LIMIT);
            int restored = this.jdbc.sql("""
                update pinpop.user_place_cards set storage_state = 'ACTIVE', is_favorite = false, removed_at = null,
                    last_saved_at = greatest(last_saved_at, :now), updated_at = greatest(updated_at, :now), revision = revision + 1
                where id = :card and user_id = :owner and revision = :revision and storage_state = 'REMOVED'
                """).param("now", timestamp(now)).param("card", card.id()).param("owner", ownerId).param("revision", card.revision()).update();
            if (restored != 1) throw failure(Kind.INVARIANT);
            return new Item(selection.ordinal(), card.id(), null, Outcome.CREATED, card.revision() + 1);
        }
        if (!"ACTIVE".equals(card.storageState())) throw failure(Kind.INVARIANT);
        return new Item(selection.ordinal(), card.id(), null, Outcome.ALREADY_SAVED, card.revision());
    }
    private record PrivateCard(Card card, com.pinpop.savedplacecard.domain.UserConfirmedPlace place) { }

	private boolean linkExists(UUID cardId, UUID sourceId) {
		return this.jdbc.sql("""
				select exists (
				  select 1 from pinpop.user_place_card_sources
				  where card_id = :card_id and source_id = :source_id
				)
				""")
				.param("card_id", cardId)
				.param("source_id", sourceId)
				.query(Boolean.class)
				.single();
	}

	private boolean successfulV9() {
		boolean historyAvailable = this.jdbc.sql(
				"select to_regclass('public.flyway_schema_history') is not null")
				.query(Boolean.class).single();
		if (!historyAvailable) return false;
		return this.jdbc.sql("""
				select count(*) filter (where version = '9' and success) as successful,
				       count(*) filter (where not success) as retained_failures
				from public.flyway_schema_history
				""").query((rows, number) -> {
					if (rows.getLong("retained_failures") != 0) {
						throw failure(Kind.INVARIANT);
					}
					return rows.getLong("successful") > 0;
				}).single();
	}

	private void insertLink(
			UUID cardId,
			UUID sourceId,
			UUID ownerId,
			UUID providerPlaceId,
			UUID snapshotId,
			SavedPlaceCardBatch.Selection selection,
			SavedPlaceCardBatch.SourceContextReference sourceContextReference,
			Instant now) {
        sourceContextReference = selection.sourceOrigin() == null
                ? sourceContextReference : selection.sourceContextReference();
        boolean manual = "MANUAL_USER_SELECTED".equals(selection.sourceOrigin());
        boolean v2 = sourceContextReference != null;
		int inserted = this.jdbc.sql("""
				insert into pinpop.user_place_card_sources (
				  card_id, source_id, user_id, provider_place_fk, provider_snapshot_id,
				  linked_at, ai_annotation, source_context_snapshot_id,
				  source_place_context_id
				) values (
				  :card_id, :source_id, :user_id, :provider_place_fk, :provider_snapshot_id,
				  :linked_at,
				  case when :manual then jsonb_build_object(
                    'schemaVersion', 'saved-place-card-source-annotation.v2', 'origin', 'USER_SELECTED'
                  ) when :v2 then null else jsonb_build_object(
				    'schemaVersion', 'saved-place-card-source-annotation.v1',
				    'captionPlaceName', cast(:caption_place_name as text)
				  ) end,
				  :source_context_snapshot_id, :source_place_context_id
				)
				""")
				.param("card_id", cardId)
				.param("source_id", sourceId)
				.param("user_id", ownerId)
				.param("provider_place_fk", providerPlaceId)
				.param("provider_snapshot_id", snapshotId)
				.param("linked_at", timestamp(now))
				.param("v2", v2)
                .param("manual", manual)
				.param("caption_place_name", selection.captionPlaceName())
				.param("source_context_snapshot_id",
						v2 ? sourceContextReference.snapshotId() : null)
				.param("source_place_context_id", v2 ? selection.placeContextId() : null)
				.update();
		if (inserted != 1) {
			throw failure(Kind.INVARIANT);
		}
	}

	private void insertResults(UUID requestId, UUID ownerId, List<Item> items) {
		for (Item item : items) {
			int inserted = this.jdbc.sql("""
					insert into pinpop.saved_place_card_batch_results (
					  request_id, item_ordinal, user_id, card_id, outcome, revision
					) values (
					  :request_id, :item_ordinal, :user_id, :card_id, :outcome, :revision
					)
					""")
					.param("request_id", requestId)
					.param("item_ordinal", item.selectionIndex())
					.param("user_id", ownerId)
					.param("card_id", item.cardId())
					.param("outcome", item.outcome().name())
					.param("revision", item.revision())
					.update();
			if (inserted != 1) {
				throw failure(Kind.INVARIANT);
			}
		}
	}

	private static int compareTuple(Snapshot left, Snapshot right) {
		int time = left.observedAt().compareTo(right.observedAt());
		if (time != 0) {
			return time;
		}
		int revision = Integer.compare(left.revision(), right.revision());
		return revision != 0 ? revision
				: CanonicalSavedPlaceDigests.compareUnsigned(left.digest(), right.digest());
	}

	private static Snapshot snapshot(ResultSet rows) throws SQLException {
		return new Snapshot(
				rows.getObject("id", UUID.class), instant(rows, "provider_observed_at"),
				rows.getInt("handoff_snapshot_revision"), rows.getBytes("observation_digest"),
				rows.getString("place_name"), rows.getString("category_name"),
				rows.getString("category_group_code"), rows.getString("category_group_name"),
				rows.getString("phone"), rows.getString("address_name"),
				rows.getString("road_address_name"), rows.getBigDecimal("longitude"),
				rows.getBigDecimal("latitude"), rows.getString("place_url"));
	}

	private static String snapshotSelect(String tail) {
		return """
				select id, provider_observed_at, handoff_snapshot_revision,
				       observation_digest, place_name, category_name, category_group_code,
				       category_group_name, phone, address_name, road_address_name,
				       longitude, latitude, place_url
				from pinpop.provider_place_snapshots
				""" + tail;
	}

	private static void validateIdentifiers(
			SavedPlaceCardBatch batch, SavedPlaceCardPersistenceIds ids, SavedPlaceCardV3ReplayVerifierPort.Binding binding) {
		Objects.requireNonNull(batch, "batch");
		Objects.requireNonNull(ids, "ids");
		byte[] expectedFingerprint = batch.mapAuthority()!=null
            ? com.pinpop.savedplacecard.domain.MapPlaceVisitDigests.mapSaveHashedProof(batch.ownerId(),batch.mapAuthority().resultId(),batch.mapAuthority().proofDigest())
            : batch.userConfirmedRoute() ? (binding == null ? null : binding.verifier())
                : batch.selections().getFirst().sourceOrigin() != null
                ? CanonicalSavedPlaceDigests.batchFingerprintV4(batch.source(), batch.selections())
                : batch.sourceContextReference() == null
				? CanonicalSavedPlaceDigests.batchFingerprint(batch.source(), batch.selections())
				: CanonicalSavedPlaceDigests.batchFingerprintV2(
						batch.source(), batch.selections(), batch.sourceContextReference());
		if (!Arrays.equals(batch.requestFingerprint(), expectedFingerprint)) {
			throw failure(Kind.INVARIANT);
		}
		boolean[] batchOrdinals = new boolean[batch.selections().size()];
		Map<String, Boolean> providerIdentities = new HashMap<>();
		for (SavedPlaceCardBatch.Selection selection : batch.selections()) {
			if (selection.ordinal() < 0 || selection.ordinal() >= batchOrdinals.length
					|| batchOrdinals[selection.ordinal()]
					|| providerIdentities.putIfAbsent(
							selection.userConfirmed() == null ? selection.provider() + '\u0000' + selection.providerPlaceId()
                                    : "USER_CONFIRMED:" + selection.userConfirmed().draftId(),
							Boolean.TRUE) != null) {
				throw failure(Kind.INVARIANT);
			}
			batchOrdinals[selection.ordinal()] = true;
			if (selection.userConfirmed() == null && !Arrays.equals(selection.observationDigest(),
					CanonicalSavedPlaceDigests.observation(selection))) {
				throw failure(Kind.INVARIANT);
			}
		}
		if (ids.selections().size() != batch.selections().size()) {
			throw failure(Kind.INVARIANT);
		}
		boolean[] seen = new boolean[batch.selections().size()];
		for (SelectionIds selection : ids.selections()) {
			if (selection.ordinal() < 0 || selection.ordinal() >= seen.length
					|| seen[selection.ordinal()]) {
				throw failure(Kind.INVARIANT);
			}
			seen[selection.ordinal()] = true;
		}
	}

	private static Map<Integer, SelectionIds> selectionIdentifiers(
			SavedPlaceCardPersistenceIds ids) {
		Map<Integer, SelectionIds> byOrdinal = new HashMap<>();
		for (SelectionIds selection : ids.selections()) {
			byOrdinal.put(selection.ordinal(), selection);
		}
		return byOrdinal;
	}

	private static Instant instant(ResultSet rows, String column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static Instant instant(ResultSet rows, int column) throws SQLException {
		OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value == null ? null : value.atOffset(ZoneOffset.UTC);
	}

	private static SavedPlaceCardPersistenceFailure failure(Kind kind) {
		return new SavedPlaceCardPersistenceFailure(kind);
	}

	private record Admission(UUID requestId, boolean firstExecution) {
	}

	private record ExistingRequest(UUID id, byte[] fingerprint, Instant completedAt,
			String replayKeyId, byte[] replayVerifier) {
	}

	private record ProviderPlace(UUID id, UUID currentSnapshotId) {
	}

	private record Card(
			UUID id, UUID representativeSourceId, long revision, String storageState) {
	}

	private record ExistingCard(
			UUID id, UUID providerPlaceId, long revision, String storageState) {
	}

	private record Snapshot(
			UUID id,
			Instant observedAt,
			int revision,
			byte[] digest,
			String placeName,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			String phone,
			String addressName,
			String roadAddressName,
			BigDecimal longitude,
			BigDecimal latitude,
			String placeUrl) {

		private boolean matches(SavedPlaceCardBatch.Selection selection) {
			return this.observedAt.equals(selection.providerObservedAt())
					&& this.revision == selection.handoffSnapshotRevision()
					&& Arrays.equals(this.digest, selection.observationDigest())
					&& this.placeName.equals(selection.placeName())
					&& Objects.equals(this.categoryName, selection.categoryName())
					&& Objects.equals(this.categoryGroupCode, selection.categoryGroupCode())
					&& Objects.equals(this.categoryGroupName, selection.categoryGroupName())
					&& Objects.equals(this.phone, selection.phone())
					&& Objects.equals(this.addressName, selection.addressName())
					&& Objects.equals(this.roadAddressName, selection.roadAddressName())
					&& this.longitude.compareTo(selection.longitude()) == 0
					&& this.latitude.compareTo(selection.latitude()) == 0
					&& this.placeUrl.equals(selection.placeUrl());
		}
	}
}
