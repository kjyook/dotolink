package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase;
import com.pinpop.placeresolution.application.port.in.NaverCandidateAuthorityUseCase;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate;
import com.pinpop.placeresolution.application.port.in.NaverPlaceObservation;
import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.application.port.out.sharing.SharedPlaceStore;
import com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Community place sharing on top of the neutral save path. A place is shown to another member only while its current
 * shared NAVER_LOCAL observation passes the shared-projection rights gate; otherwise it is a tombstone. Saving rebuilds
 * the map-save selection from that observation (no client proof) and reuses the same writer, receipt and My Home SAVE event.
 */
public final class SharedPlaceService implements SharedPlaceUseCase {
    static final String RECEIPT_SCHEMA = "map-save.v3";
    static final String FINGERPRINT_DOMAIN = "pinpop.community-shared-save.v1";
    private static final String UUID_V4 = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final NaverPlaceCandidate.FloorUnitMatch UNCONSTRAINED =
        new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED, NaverPlaceCandidate.Match.NOT_CONSTRAINED);
    private static final Duration IMAGE_RECHECK = Duration.ofSeconds(2);
    static final int PHOTO_BATCH = 50;
    /** A saturated or unavailable photo read lease is retried for at most this long (and never past the caller's deadline). */
    static final long PHOTO_LEASE_WAIT_NANOS = 250_000_000L;
    private static final long PHOTO_LEASE_BACKOFF_MILLIS = 25;

    private final NeutralPlaceTransactions transactions;
    private final NeutralPlacePersistenceStore store;
    private final SharedPlaceStore places;
    private final NeutralPlaceAccessUseCase access;
    private final NaverCandidateAuthorityUseCase identities;
    private final RecordMyHomeActivityUseCase activities;
    private final ScheduleNeutralEnrichmentUseCase enrichment;
    private final ReadSharedEnrichmentUseCase photos;
    private final ReadSharedImageObjectUseCase objects;
    private final BooleanSupplier writesEnabled;

    public SharedPlaceService(NeutralPlaceTransactions transactions, NeutralPlacePersistenceStore store, SharedPlaceStore places,
            NeutralPlaceAccessUseCase access, NaverCandidateAuthorityUseCase identities, RecordMyHomeActivityUseCase activities,
            ScheduleNeutralEnrichmentUseCase enrichment, ReadSharedEnrichmentUseCase photos, ReadSharedImageObjectUseCase objects,
            BooleanSupplier writesEnabled) {
        this.transactions = transactions; this.store = store; this.places = places; this.access = access; this.identities = identities;
        this.activities = activities; this.enrichment = enrichment; this.photos = photos; this.objects = objects; this.writesEnabled = writesEnabled;
    }

    @Override public AttachablePage attachable(UUID owner, String cursor, long deadlineNanos) { return attachable(owner, cursor, deadlineNanos, () -> { }); }

    @Override public AttachablePage attachable(UUID owner, String cursor, long deadlineNanos, Runnable photoSkipped) {
        var after = SharedPlaceCursor.decode(cursor);
        return guarded(() -> withPhotos(deadlineNanos, photoSkipped, photosReadable -> transactions.read(deadlineNanos, () -> {
            UUID epoch = access.state(owner).dataEpoch();
            Instant now = store.now();
            var rows = places.activeCards(owner, epoch, after == null ? null : after.savedAt(), after == null ? null : after.cardId(), ATTACHABLE_PAGE + 1);
            var page = rows.subList(0, Math.min(rows.size(), ATTACHABLE_PAGE));
            var shareable = shareable(owner, epoch, now, page);
            var thumbnails = photosReadable ? thumbnails(epoch, shareable.values()) : Set.<UUID>of();
            var items = page.stream().map(card -> attachable(card, shareable.get(card.cardId()), thumbnails)).toList();
            String next = rows.size() > ATTACHABLE_PAGE ? SharedPlaceCursor.encode(page.getLast().lastSavedAt(), page.getLast().cardId()) : null;
            return new AttachablePage(items, next);
        })));
    }

    @Override public Optional<Attachable> attachableCard(UUID owner, UUID cardId, long deadlineNanos) {
        return attachableCard(owner, cardId, deadlineNanos, () -> { });
    }

    @Override public Optional<Attachable> attachableCard(UUID owner, UUID cardId, long deadlineNanos, Runnable photoSkipped) {
        if (cardId == null) throw rejected(Code.REQUEST_INVALID);
        return guarded(() -> withPhotos(deadlineNanos, photoSkipped, photosReadable -> transactions.read(deadlineNanos, () -> {
            UUID epoch = access.state(owner).dataEpoch();
            Instant now = store.now();
            return places.activeCard(owner, epoch, cardId).map(card -> {
                var shareable = shareable(owner, epoch, now, List.of(card));
                return attachable(card, shareable.get(cardId), photosReadable ? thumbnails(epoch, shareable.values()) : Set.<UUID>of());
            });
        })));
    }

    @Override public List<PlaceRef> resolveForAttachment(UUID owner, List<UUID> cardIds, long deadlineNanos) {
        if (cardIds.isEmpty() || cardIds.stream().anyMatch(java.util.Objects::isNull) || new HashSet<>(cardIds).size() != cardIds.size()) throw rejected(Code.REQUEST_INVALID);
        return guarded(() -> transactions.read(deadlineNanos, () -> {
            UUID epoch = access.state(owner).dataEpoch();
            Instant now = store.now();
            var refs = new ArrayList<PlaceRef>(cardIds.size());
            for (UUID cardId : cardIds) {
                var card = places.activeCard(owner, epoch, cardId).orElseThrow(() -> rejected(Code.NOT_SHAREABLE));
                if (card.publicPlaceId() == null || shared(owner, epoch, card.publicPlaceId(), now).isEmpty()) throw rejected(Code.NOT_SHAREABLE);
                refs.add(new PlaceRef(card.publicPlaceId()));
            }
            return List.copyOf(refs);
        }));
    }

    @Override public Map<PlaceRef, Projection> project(UUID viewer, Collection<PlaceRef> refs, long deadlineNanos) {
        return project(viewer, refs, deadlineNanos, () -> { });
    }

    @Override public Map<PlaceRef, Projection> project(UUID viewer, Collection<PlaceRef> refs, long deadlineNanos, Runnable photoSkipped) {
        if (refs.isEmpty()) return Map.of();
        return guarded(() -> withPhotos(deadlineNanos, photoSkipped, photosReadable -> transactions.read(deadlineNanos, () -> {
            UUID epoch = access.state(viewer).dataEpoch();
            Instant now = store.now();
            var visible = new LinkedHashMap<PlaceRef, NeutralPlacePersistenceStore.SharedObservation>();
            for (var ref : new java.util.LinkedHashSet<>(refs)) shared(viewer, epoch, ref.placeId(), now).ifPresent(found -> visible.put(ref, found));
            var thumbnails = photosReadable ? thumbnails(epoch, visible.keySet().stream().map(PlaceRef::placeId).toList()) : Set.<UUID>of();
            var result = new LinkedHashMap<PlaceRef, Projection>();
            for (var ref : refs) {
                var found = visible.get(ref);
                result.put(ref, found == null ? Projection.TOMBSTONE : new Projection(true, found.observation().name(),
                    SharedPlaceLabels.category(found.observation().providerCategoryRaw(), found.observation().libraryCategory()),
                    SharedPlaceLabels.region(found.observation().roadAddress(), found.observation().lotAddress()), thumbnails.contains(ref.placeId())));
            }
            return Map.copyOf(result);
        })));
    }

    @Override public Set<PlaceRef> savedRefs(UUID viewer, Collection<PlaceRef> refs, long deadlineNanos) {
        if (refs.isEmpty()) return Set.of();
        return guarded(() -> transactions.read(deadlineNanos, () -> {
            UUID epoch = access.state(viewer).dataEpoch();
            var held = places.heldPublicIds(viewer, epoch, refs.stream().map(PlaceRef::placeId).collect(Collectors.toSet()));
            return refs.stream().filter(ref -> held.contains(ref.placeId())).collect(Collectors.toUnmodifiableSet());
        }));
    }

    @Override public Saved saveShared(UUID viewer, PlaceRef ref, String idempotencyKey, long deadlineNanos) {
        if (viewer == null || ref == null || idempotencyKey == null || !idempotencyKey.matches(UUID_V4)) throw rejected(Code.REQUEST_INVALID);
        byte[] key = CanonicalSavedPlaceDigests.idempotency(idempotencyKey);
        byte[] fingerprint = hash(CanonicalSavedPlaceDigests.framedBytes(List.of(FINGERPRINT_DOMAIN, viewer.toString(), ref.placeId().toString())));
        return guarded(() -> transactions.write(deadlineNanos, () -> {
            store.lockOwner(viewer);
            activities.prepareOwner(viewer);
            var state = access.state(viewer);
            UUID epoch = state.dataEpoch();
            var previous = store.receipt(viewer, key);
            if (previous.isPresent()) return replay(previous.get(), epoch, fingerprint);
            Instant now = store.now();
            var held = places.activeCardForPublicId(viewer, epoch, ref.placeId());
            if (held.isPresent()) return alreadySaved(viewer, epoch, ref, held.get(), key, fingerprint, now);
            var current = shared(viewer, epoch, ref.placeId(), now).orElseThrow(() -> rejected(Code.PLACE_UNAVAILABLE));
            if (!writesEnabled.getAsBoolean()) throw rejected(Code.UNAVAILABLE);
            var selected = selection(viewer, epoch, current, fingerprint, deadlineNanos);
            var bindings = selected.observation().rightsBindings();
            state = access.require(viewer, epoch, bindings, true);
            var writer = new NeutralPlaceSelectionWriter(store, identities, access);
            var plan = writer.prepare(viewer, epoch, selected, deadlineNanos);
            writer.lock(List.of(plan));
            var written = writer.write(viewer, epoch, selected, plan, "MAP_SEARCH", UUID.randomUUID(), 0, null, null, now);
            enrichment.schedule(new ScheduleNeutralEnrichmentUseCase.Request(viewer, epoch, written.ownerBindingId(), written.observationId(),
                written.rootEligible(), written.newlyAdoptedObservation()));
            var item = new NeutralPlacePersistenceStore.Item(0, written.cardId(), written.outcome(), written.revision());
            store.receipt(UUID.randomUUID(), viewer, epoch, key, fingerprint, written.rightsId(), RECEIPT_SCHEMA, List.of(item), now);
            if (written.rewardGroupId() != null) activities.recordNeutral(new RecordMyHomeActivityUseCase.NeutralActivity(viewer,
                RecordMyHomeActivityUseCase.Kind.SAVE, written.rewardGroupId(), written.cardId(), now, written.newRewardGroup(),
                written.confirmed() && !state.rightsPurged()));
            access.require(viewer, epoch, bindings, true);
            return new Saved(written.cardId(), created(written.outcome()));
        }));
    }

    @Override public Optional<Image> representativeImage(UUID viewer, PlaceRef ref, long deadlineNanos) {
        if (!objects.ready()) return Optional.empty();
        var grant = guarded(() -> photo(viewer, ref, deadlineNanos));
        if (grant.isEmpty()) return Optional.empty();
        long remaining = deadlineNanos - System.nanoTime() - IMAGE_RECHECK.toNanos();
        if (remaining <= 0) throw rejected(Code.UNAVAILABLE);
        byte[] bytes = objects.read(grant.get().id(), grant.get().objectVersion(), Duration.ofNanos(remaining));
        var again = guarded(() -> photo(viewer, ref, System.nanoTime() + IMAGE_RECHECK.toNanos()));
        if (again.isEmpty() || !again.get().equals(grant.get())) return Optional.empty();
        return Optional.of(new Image(bytes, grant.get().displayUntil()));
    }

    private Optional<ReadSharedEnrichmentUseCase.Image> photo(UUID viewer, PlaceRef ref, long deadlineNanos) {
        return withPhotos(deadlineNanos, () -> { throw rejected(Code.UNAVAILABLE); }, photosReadable -> transactions.read(deadlineNanos, () -> {
            UUID epoch = access.state(viewer).dataEpoch();
            Instant now = store.now();
            if (shared(viewer, epoch, ref.placeId(), now).isEmpty()) return Optional.<ReadSharedEnrichmentUseCase.Image>empty();
            var content = photos.read(epoch, List.of(ref.placeId())).contents().get(ref.placeId());
            if (content == null) return Optional.<ReadSharedEnrichmentUseCase.Image>empty();
            return content.images().stream().filter(image -> image.displayUntil() == null || now.isBefore(image.displayUntil())).findFirst();
        }));
    }

    /** An already-held place still records its terminal result so a retry with the same key replays it. */
    private Saved alreadySaved(UUID viewer, UUID epoch, PlaceRef ref, UUID cardId, byte[] key, byte[] fingerprint, Instant now) {
        var current = shared(viewer, epoch, ref.placeId(), now);
        var card = store.cardById(viewer, cardId);
        if (current.isPresent() && card.isPresent()) {
            UUID rightsId = UUID.randomUUID();
            store.rights(rightsId, viewer, epoch, List.of(current.get().right()), now);
            var item = new NeutralPlacePersistenceStore.Item(0, cardId, "ALREADY_SAVED", card.get().revision());
            store.receipt(UUID.randomUUID(), viewer, epoch, key, fingerprint, rightsId, RECEIPT_SCHEMA, List.of(item), now);
        }
        return new Saved(cardId, false);
    }

    private Saved replay(NeutralPlacePersistenceStore.Receipt receipt, UUID epoch, byte[] fingerprint) {
        if (!epoch.equals(receipt.epoch()) || !"NAVER_V1".equals(receipt.profile())) throw rejected(Code.PLACE_UNAVAILABLE);
        if (!MessageDigest.isEqual(fingerprint, receipt.fingerprint()) || !RECEIPT_SCHEMA.equals(receipt.schema())) throw rejected(Code.IDEMPOTENCY_CONFLICT);
        if (receipt.items().size() != 1) throw rejected(Code.UNAVAILABLE);
        var item = receipt.items().getFirst();
        return new Saved(item.cardId(), created(item.outcome()));
    }

    /** The map-save selection the writer expects, rebuilt from the current shared observation instead of a client proof. */
    private NaverSelectionProofUseCase.Selected selection(UUID viewer, UUID epoch, NeutralPlacePersistenceStore.SharedObservation current,
            byte[] fingerprint, long deadlineNanos) {
        var stored = current.observation();
        NaverPlaceObservation observation;
        try {
            observation = new NaverPlaceObservation(NeutralSharedPlaceSnapshots.content(stored).localCore(), stored.observationDigest(), stored.observedAt());
        } catch (RuntimeException outdated) { throw rejected(Code.PLACE_UNAVAILABLE); }
        var decision = identities.inspect(viewer, epoch, observation, UNCONSTRAINED, deadlineNanos);
        if (decision.identitySelection() == NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW) throw rejected(Code.PLACE_UNAVAILABLE);
        var bindings = SaveNaverMapPlaceService.rights(List.of(current.right()));
        String candidate = "community:" + current.observationId();
        var observed = new NaverSelectionProofUseCase.Observed(candidate, null, observation, NaverPlaceCandidate.Match.MATCHED, UNCONSTRAINED,
            decision.identitySelection(), decision.exactPlaceId(), decision.exactCardId(), decision.exactRevision(),
            decision.identityOptionsSnapshotDigest(), bindings);
        return new NaverSelectionProofUseCase.Selected(observed, null, HexFormat.of().formatHex(hash(fingerprint)));
    }

    /** Live shared-projection gate: the place's current NAVER_LOCAL right is active and still permits shared reuse. */
    private Optional<NeutralPlacePersistenceStore.SharedObservation> shared(UUID viewer, UUID epoch, UUID publicId, Instant now) {
        NaverPublicPlaceIdentity.PublicPlaceId id;
        try { id = new NaverPublicPlaceIdentity.PublicPlaceId(publicId); } catch (RuntimeException invalid) { return Optional.empty(); }
        var current = store.currentPublicObservation(id);
        if (current.isEmpty() || !current.get().right().identityBinding().activeAt(now)) return Optional.empty();
        try {
            access.requireShared(viewer, epoch, SaveNaverMapPlaceService.rights(List.of(current.get().right())).getFirst(), false);
            return current;
        } catch (NeutralPlaceAccessUseCase.Rejected | NeutralPlacePersistenceStore.RightsUnavailable denied) { return Optional.empty(); }
    }

    private Map<UUID, UUID> shareable(UUID owner, UUID epoch, Instant now, List<SharedPlaceStore.Card> cards) {
        var result = new LinkedHashMap<UUID, UUID>();
        for (var card : cards)
            if (card.publicPlaceId() != null && shared(owner, epoch, card.publicPlaceId(), now).isPresent()) result.put(card.cardId(), card.publicPlaceId());
        return result;
    }

    /** Shared-enrichment reads accept at most {@link #PHOTO_BATCH} places, so a feed page is read in chunks. */
    private Set<UUID> thumbnails(UUID epoch, Collection<UUID> publicIds) {
        if (publicIds.isEmpty()) return Set.of();
        var ids = List.copyOf(new java.util.LinkedHashSet<>(publicIds));
        var result = new HashSet<UUID>();
        for (int from = 0; from < ids.size(); from += PHOTO_BATCH) {
            try {
                photos.read(epoch, ids.subList(from, Math.min(ids.size(), from + PHOTO_BATCH))).contents().forEach((id, content) -> {
                    if (!content.images().isEmpty()) result.add(id);
                });
            } catch (RuntimeException unavailable) { /* this chunk shows no photo */ }
        }
        return Set.copyOf(result);
    }

    private static Attachable attachable(SharedPlaceStore.Card card, UUID publicId, Set<UUID> thumbnails) {
        Reason reason = publicId != null ? null : switch (card.origin()) {
            case "USER_CONFIRMED" -> Reason.USER_CONFIRMED;
            case "KAKAO" -> Reason.LEGACY_PROVIDER;
            default -> Reason.OWNER_PRIVATE;
        };
        return new Attachable(card.cardId(), card.name(), SharedPlaceLabels.category(card.providerCategoryRaw(), card.libraryCategory()),
            SharedPlaceLabels.region(card.roadAddress(), card.lotAddress()), publicId != null && thumbnails.contains(publicId), publicId != null, reason);
    }

    /**
     * Runs {@code work} under a shared photo read lease. When no lease is obtained within {@link #PHOTO_LEASE_WAIT_NANOS}
     * (saturated, policy apply in progress, connection unavailable), {@code skipped} runs and {@code work} runs without photos;
     * every other rights decision stays the same.
     */
    private <T> T withPhotos(long deadlineNanos, Runnable skipped, java.util.function.Function<Boolean, T> work) {
        var lease = lease(deadlineNanos);
        if (lease == null) {
            skipped.run();
            return work.apply(false);
        }
        try (lease) { return work.apply(true); }
    }

    private ReadSharedEnrichmentUseCase.ReadLease lease(long deadlineNanos) {
        long until = Math.min(System.nanoTime() + PHOTO_LEASE_WAIT_NANOS, deadlineNanos);
        while (true) {
            try { return photos.beginRead(); }
            catch (RuntimeException unavailable) {
                long remainingMillis = (until - System.nanoTime()) / 1_000_000L;
                if (remainingMillis <= 0) return null;
                try { Thread.sleep(Math.min(PHOTO_LEASE_BACKOFF_MILLIS, remainingMillis)); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return null; }
            }
        }
    }

    private static boolean created(String outcome) { return "CREATED".equals(outcome); }

    private static <T> T guarded(java.util.function.Supplier<T> work) {
        try { return work.get(); }
        catch (Rejected rejected) { throw rejected; }
        catch (com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Rejected rejected) {
            throw rejected(rejected.code() == com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.IDEMPOTENCY_CONFLICT
                ? Code.IDEMPOTENCY_CONFLICT : Code.PLACE_UNAVAILABLE);
        }
        catch (NeutralPlaceAccessUseCase.Rejected | NeutralPlacePersistenceStore.RightsUnavailable | NaverCandidateAuthorityUseCase.Rejected denied) {
            throw rejected(Code.PLACE_UNAVAILABLE);
        }
        catch (NeutralPlacePersistenceStore.Rejected rejected) {
            throw rejected(rejected.code() == NeutralPlacePersistenceStore.Code.IDEMPOTENCY_CONFLICT ? Code.IDEMPOTENCY_CONFLICT : Code.PLACE_UNAVAILABLE);
        }
        catch (RuntimeException unavailable) { throw rejected(Code.UNAVAILABLE); }
    }

    private static byte[] hash(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static Rejected rejected(Code code) { return new Rejected(code); }
}
