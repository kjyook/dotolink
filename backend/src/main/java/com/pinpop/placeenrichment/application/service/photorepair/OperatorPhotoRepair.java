package com.pinpop.placeenrichment.application.service.photorepair;

import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.placeenrichment.application.port.in.photorepair.OperatorPhotoRepairUseCase;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorPhotoRepairStore;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorPhotoRepairStore.DescriptionState;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorPhotoRepairStore.StoredResult;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentAdmissionPort;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Root;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.LoggerFactory;

public final class OperatorPhotoRepair implements OperatorPhotoRepairUseCase {
    private static final Duration RETENTION = Duration.ofHours(24);
    private static final Set<OperatorAuthority.Capability> CAPABILITIES = Set.of(
            OperatorAuthority.Capability.SUPPORT_MANAGE, OperatorAuthority.Capability.ANNOUNCEMENT_MANAGE);
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(OperatorPhotoRepair.class);

    private final OperatorPhotoRepairStore store;
    private final SharedEnrichmentStore shared;
    private final SharedEnrichmentConfiguration config;
    private final ReadSharedPlaceInputUseCase input;
    private final NeutralEnrichmentAdmissionPort quota;
    private final NeutralEnrichmentTransactions transactions;
    private final OperatorAuthority authority;
    private final Set<UUID> allowlist;

    public OperatorPhotoRepair(OperatorPhotoRepairStore store, SharedEnrichmentStore shared, SharedEnrichmentConfiguration config,
            ReadSharedPlaceInputUseCase input, NeutralEnrichmentAdmissionPort quota,
            NeutralEnrichmentTransactions transactions, OperatorAuthority authority, Set<UUID> allowlist) {
        this.store = store;
        this.shared = shared;
        this.config = config;
        this.input = input;
        this.quota = quota;
        this.transactions = transactions;
        this.authority = authority;
        this.allowlist = Set.copyOf(allowlist);
    }

    @Override public Page list(UUID actor, UUID cursor) {
        if (!allowlist.contains(actor)) throw forbidden();
        return safely(() -> {
            // The read lease obtains the policy fence before the repeatable-read snapshot.
            try (var lease = shared.beginRead()) {
                return transactions.read(() -> {
                    authorize(actor, false);
                    var epoch = store.currentEpoch();
                    if (epoch.isEmpty() || !config.queryEnabled() || config.readPolicyMismatch())
                        return new Page(List.of(), null);
                    return listEligible(epoch.orElseThrow(), cursor);
                });
            }
        });
    }

    private Page listEligible(UUID epoch, UUID cursor) {
        var items = new ArrayList<Candidate>(PAGE_SIZE);
        var profiles = config.profiles();
        var now = store.clock();
        var roots = store.savedRoots(epoch, cursor, PAGE_SIZE + 1);
        int scanCount = Math.min(PAGE_SIZE, roots.size());
        for (var root : roots.subList(0, scanCount)) {
            if (store.descriptionState(root, profiles, now) != DescriptionState.PRESENT) continue;
            // The retained root tuple is query-only. Only a reusable Local observation supplies display labels.
            var label = input.cold(epoch, root.publicPlaceId())
                    .filter(place -> place.publicPlaceId().equals(root.publicPlaceId()));
            items.add(new Candidate(root.publicPlaceId(), label.map(ReadSharedPlaceInputUseCase.Input::name).orElse(null),
                    label.map(ReadSharedPlaceInputUseCase.Input::address).orElse(null), version(root)));
        }
        // Advance over examined roots even if the current policy hid every item in the window.
        UUID next = roots.size() > PAGE_SIZE ? roots.get(scanCount - 1).publicPlaceId() : null;
        return new Page(List.copyOf(items), next);
    }

    @Override public List<Result> submit(UUID actor, String key, List<Selection> selection) {
        if (!allowlist.contains(actor)) throw forbidden();
        var digest = sha256(selection.stream()
                .map(item -> item.publicPlaceId() + ":" + item.selectionVersion()).toList().toString());
        var results = safely(() -> transactions.write(() -> {
            authorize(actor, true);
            shared.lockAdmission(null);
            var now = store.clock();
            var issued = Instant.ofEpochMilli(Long.parseLong(key.substring(11, 24)));
            var expires = issued.plus(RETENTION);
            if (!expires.isAfter(now)) throw new Rejected(Failure.KEY_EXPIRED);
            if (issued.isAfter(now.plusSeconds(120))) throw new Rejected(Failure.INVALID_KEY);
            var previous = store.receipt(actor, key);
            if (previous.isPresent()) {
                var receipt = previous.orElseThrow();
                if (!receipt.digest().equals(digest)) throw new Rejected(Failure.KEY_CONFLICT);
                return receipt.results().stream().map(result -> new Result(result.publicPlaceId(),
                        result.status(), result.reason() == null ? null : Reason.valueOf(result.reason()),
                        result.retryAt())).toList();
            }

            if (!shared.scopedPhotoReady()) throw new Rejected(Failure.NOT_READY);
            var epoch = store.currentEpoch();
            var outcomes = new ArrayList<Result>(selection.size());
            for (var item : selection) outcomes.add(admit(epoch.orElse(null), item));
            store.record(actor, key, digest, now, expires, outcomes.stream()
                    .map(result -> new StoredResult(result.publicPlaceId(), result.status(),
                            result.reason() == null ? null : result.reason().name(), result.retryAt())).toList());
            return List.copyOf(outcomes);
        }));
        var skips = new EnumMap<Reason, Integer>(Reason.class);
        results.stream().map(Result::reason).filter(java.util.Objects::nonNull)
                .forEach(reason -> skips.merge(reason, 1, Integer::sum));
        LOG.info("operator photo repair size={} accepted={} skipped={}",
                results.size(), results.stream().filter(result -> result.reason() == null).count(), skips);
        return results;
    }

    private Result admit(UUID epoch, Selection item) {
        var id = item.publicPlaceId();
        if (epoch == null) return skipped(id, Reason.STALE_SELECTION, null);
        shared.lockPlaceAfterAdmission(id);
        var current = shared.root(epoch, id, true);
        if (current.isEmpty() || !store.hasActiveCard(epoch, id))
            return skipped(id, Reason.STALE_SELECTION, null);
        var root = current.orElseThrow();
        var now = store.clock();
        var profiles = config.profiles();
        if (!version(root).equals(item.selectionVersion()))
            return skipped(id, Reason.STALE_SELECTION, null);
        var description = store.descriptionState(root, profiles, now);
        if (description == DescriptionState.HAS_PHOTOS) return skipped(id, Reason.PHOTO_PRESENT, null);
        if (!input.current(epoch, root.input())) return skipped(id, Reason.SOURCE_NOT_ALLOWED, null);
        if (description != DescriptionState.PRESENT) return skipped(id, Reason.STALE_SELECTION, null);
        if (shared.active(id).isPresent()) return skipped(id, Reason.ALREADY_RUNNING, null);
        var retry = shared.photoRetryAfter(root).filter(now::isBefore);
        if (retry.isPresent()) return skipped(id, Reason.COOLDOWN, retry.orElseThrow());
        if (!config.admissionEnabled())
            return skipped(id, Reason.ADMISSION_DISABLED, null);
        if (!profiles.stream().anyMatch(profile -> canCollectPhotos(profile, now)))
            return skipped(id, Reason.SOURCE_NOT_ALLOWED, null);
        if (!shared.photoWorkerReady() || !shared.maintenanceHealthy())
            return skipped(id, Reason.WORKER_UNAVAILABLE, null);
        var budget = config.budget().filter(value -> now.isBefore(value.validUntil()));
        if (budget.isEmpty()) return skipped(id, Reason.BUDGET_UNAVAILABLE, null);
        if (!shared.readyCapacity() || !shared.operatorReadyCapacity() || shared.operatorOutstanding() >= 20
                || !quota.globalCapacityAvailable(now)) return skipped(id, Reason.GLOBAL_CAPACITY, null);
        shared.scheduleOperator(root, profiles, budget.orElseThrow(), SharedEnrichmentStore.OperatorJob.LEGACY_PHOTO);
        return new Result(id, "ACCEPTED", null, null);
    }

    private static boolean canCollectPhotos(SharedEnrichmentSourceProfile profile, Instant now) {
        return profile.source() == EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML
                && profile.collects(false, now) && profile.collects(true, now)
                && profile.permits(List.of("name", "address"), false, now)
                && profile.permitsQuery(List.of("name", "address"), now)
                && profile.permits(EnrichmentSourceProfile.Capability.FETCH_IMAGE, List.of("photoCandidates"), now);
    }

    private void authorize(UUID actor, boolean lock) {
        boolean active = lock
                ? authority.lockAccounts(List.of(actor)).get(actor) == OperatorAuthority.AccountState.ACTIVE
                : store.activeAccount(actor);
        if (!active || authority.capabilities(actor).stream().noneMatch(CAPABILITIES::contains)) throw forbidden();
        if (!store.schemaReady() || !shared.photoReady()) throw new Rejected(Failure.NOT_READY);
    }

    private static <T> T safely(Supplier<T> action) {
        try {
            return action.get();
        } catch (Rejected rejected) {
            throw rejected;
        } catch (RuntimeException unavailable) {
            throw new Rejected(Failure.UNAVAILABLE);
        }
    }

    private static Result skipped(UUID id, Reason reason, Instant retryAt) {
        return new Result(id, "SKIPPED", reason, retryAt);
    }

    private static Rejected forbidden() { return new Rejected(Failure.FORBIDDEN); }

    private static String version(Root root) {
        return sha256(root.epoch() + ":" + root.incarnation() + ":" + root.snapshot());
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
