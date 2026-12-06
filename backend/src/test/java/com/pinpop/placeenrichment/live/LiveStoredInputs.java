package com.pinpop.placeenrichment.live;

import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeidentity.application.service.NeutralEnrichmentInputService;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** Only stored name/address inputs and their existing base-rights metadata are seeded. No enrichment output. */
final class LiveStoredInputs {
    record Input(String name, String address) {
        Input { name = NaverPublicPlaceIdentity.normalize(name); address = NaverPublicPlaceIdentity.normalize(address); }
    }
    record Saved(Input input, UUID cardId, UUID bindingId, UUID observationId, UUID epoch) { }
    final UUID owner = UUID.randomUUID(), otherOwner = UUID.randomUUID();
    final NeutralPlaceAccessService access;
    final Map<NeutralPlaceAccessUseCase.Source, NeutralPlaceAccessService.Configuration> baseProfiles;
    final MapVisitPostgresFixture db;
    LiveStoredInputs(MapVisitPostgresFixture db, Map<NeutralPlaceAccessUseCase.Source, NeutralPlaceAccessService.Configuration> baseProfiles) {
        this.db = db; this.baseProfiles = Map.copyOf(baseProfiles);
        db.reset(owner, otherOwner);
        db.admin.sql("update pinpop.place_runtime_state set producer_enabled=true where singleton").update();
        access = new NeutralPlaceAccessService(new JdbcNeutralPlaceAuthorityStore(new JdbcTemplate(db.runtimeData)), () -> this.baseProfiles, () -> true, Clock.systemUTC());
    }
    Map<NeutralPlaceContracts.Source, NeutralEnrichmentInputService.Configuration> inputProfiles() {
        var result = new EnumMap<NeutralPlaceContracts.Source, NeutralEnrichmentInputService.Configuration>(NeutralPlaceContracts.Source.class);
        baseProfiles.forEach((key, value) -> result.put(NeutralPlaceContracts.Source.valueOf(key.name()), new NeutralEnrichmentInputService.Configuration(value.profile(), value.account(), value.app())));
        return Map.copyOf(result);
    }
    Saved save(Input input, ScheduleNeutralEnrichmentUseCase scheduler) {
        return db.tx.execute(status -> {
            var store = new JdbcNeutralPlacePersistenceStore(db.jdbc); store.lockOwner(owner);
            var state = access.state(owner); var epoch = state.dataEpoch(); var now = store.now();
            var binding = access.bind(owner, epoch, NeutralPlaceAccessUseCase.Source.NAVER_LOCAL, List.of("categoryPolicyVersion", "identityKey", "libraryCategory", "name", "observationDigest", "rewardKey", "roadAddress", "selectionBinding"));
            var right = new NeutralPlacePersistenceStore.Right(binding.source().name(), binding.rightsProfileId(), binding.rightsProfileDigest(), binding.effectiveFieldAllowlist(), binding.validUntil(), binding.retentionDeadline());
            var tuple = NaverPublicPlaceIdentity.fromProjection(input.name(), input.address(), null);
            // This is an existing user-supplied projection, not a claimed fresh Local API observation.
            var observation = new NeutralPlacePersistenceStore.Observation(input.name(), null, "OTHER", "saved-place-library-category.v2", input.address(), null,
                null, null, null, null, null, "NAVER_LOCAL", tuple.digest(), now, "NAVER_LOCAL");
            UUID identity = UUID.randomUUID(), card = UUID.randomUUID(), rights = UUID.randomUUID(), observed = UUID.randomUUID();
            store.rights(rights, owner, epoch, List.of(right), now); store.lockPublicPlaces(List.of(tuple));
            UUID shared = store.shareObservation(tuple, observation, right);
            store.mutate(new NeutralPlacePersistenceStore.Mutation(owner, epoch, identity, true, "CONFIRMED", UUID.randomUUID(), true,
                rights, observed, observation, List.of(), List.of(), null, UUID.randomUUID(), card, true, 0, "MAP_SEARCH", UUID.randomUUID(), 0,
                UUID.randomUUID().toString(), tuple.digest(), null, "NOT_CONSTRAINED", "NOT_CONSTRAINED", "NOT_CONSTRAINED", now, new NeutralPlacePersistenceStore.SharedBinding(tuple.publicId(), shared)));
            scheduler.schedule(new ScheduleNeutralEnrichmentUseCase.Request(owner, epoch, identity, observed, true, true));
            return new Saved(input, card, identity, observed, epoch);
        });
    }
    static Map<NeutralPlaceAccessUseCase.Source, NeutralPlaceAccessService.Configuration> offlineProfiles() {
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var profile = new PlaceRightsProfile(NeutralPlaceContracts.Source.NAVER_LOCAL, "offline-stored-input-v1", "offline", "local-preview",
            "synthetic-loopback-only", "a".repeat(64), EnumSet.allOf(NeutralPlaceContracts.Capability.class), NeutralPlaceContracts.PROJECTION_FIELDS.stream().sorted().toList(),
            now.minusSeconds(60), now.plusSeconds(3600), now.plusSeconds(7200), "delete-disposable-database", false, false);
        return Map.of(NeutralPlaceAccessUseCase.Source.NAVER_LOCAL, new NeutralPlaceAccessService.Configuration(profile, "offline", "local-preview"));
    }
}
