package com.pinpop.savedplacecard.application.port.in.query;
import com.pinpop.savedplacecard.application.port.in.NeutralSavedPlaceProjection;

import java.util.Optional;
import java.util.UUID;

/** Basic owner card data; separate family readers compose private metadata and transport headers. */
@FunctionalInterface
public interface ReadNeutralSavedPlaceUseCase {
    final class NotFound extends RuntimeException { }
    Optional<NeutralSavedPlaceProjection> read(UUID owner,UUID card,long deadlineNanos);
    default boolean supportsLegacyContract(UUID owner,UUID card,long deadlineNanos){return read(owner,card,deadlineNanos).filter(p->p.identityScheme()==NeutralSavedPlaceProjection.IdentityScheme.OWNER_PRIVATE_V1).isPresent();}
    default boolean containsTikTokOnly(UUID owner, UUID card, long deadlineNanos) { return false; }
    default boolean containsHiddenSourcesOnly(UUID owner, UUID card, long deadline, SavedPlaceSourceContract contract) {
        return false;
    }
    default boolean containsLegacy(UUID owner,UUID card,long deadlineNanos){throw new IllegalStateException("legacy profile authority unavailable");}
    default boolean contains(UUID owner,UUID card,long deadlineNanos){throw new IllegalStateException("neutral reader unavailable");}
    default boolean requireAccess(UUID owner,UUID card,long deadlineNanos){throw new IllegalStateException("neutral authority unavailable");}
    default java.util.List<String> keywords(UUID owner,UUID card,long deadlineNanos){throw new IllegalStateException("neutral keywords unavailable");}
    default java.util.List<String> sharedKeywords(UUID owner,UUID card,long deadlineNanos){throw new IllegalStateException("shared keywords unavailable");}
    default Optional<NeutralSavedPlaceEnrichedDetail> enrichedDetail(UUID owner,UUID card,long deadlineNanos){return detail(owner,card,deadlineNanos).map(value->new NeutralSavedPlaceEnrichedDetail("saved-place-detail.neutral.v3",value,null,null));}
    default Optional<NeutralSavedPlaceEnrichedDetail.WithSummaries> enrichedDetailWithSummaries(UUID owner,UUID card,long deadlineNanos){
        return enrichedDetail(owner,card,deadlineNanos).map(value->new NeutralSavedPlaceEnrichedDetail.WithSummaries(
            "saved-place-detail.neutral.v4",value.detail(),value.enrichment(),value.freshness(),java.util.Map.of()));
    }
    default Optional<NeutralSavedPlaceEnrichedDetail> enrichedDetail(UUID owner, UUID card, long deadline, boolean tiktok) {
        if (tiktok) throw new IllegalStateException("TikTok detail unavailable");
        return enrichedDetail(owner, card, deadline);
    }
    default Optional<NeutralSavedPlaceEnrichedDetail.WithSummaries> enrichedDetailWithSummaries(UUID owner, UUID card,
            long deadline, boolean tiktok) {
        if (tiktok) throw new IllegalStateException("TikTok detail unavailable");
        return enrichedDetailWithSummaries(owner, card, deadline);
    }
    default Optional<NeutralSavedPlaceDetail> detail(UUID owner, UUID card, long deadline, boolean tiktok) {
        if (tiktok) throw new IllegalStateException("TikTok detail unavailable");
        return detail(owner, card, deadline);
    }
    default Optional<NeutralSavedPlaceDetail> detail(UUID owner, UUID card, long deadline, SavedPlaceSourceContract contract) {
        return detail(owner, card, deadline, contract.includesTikTok());
    }
    default Optional<NeutralSavedPlaceEnrichedDetail> enrichedDetail(UUID owner, UUID card, long deadline, SavedPlaceSourceContract contract) {
        return enrichedDetail(owner, card, deadline, contract.includesTikTok());
    }
    default Optional<NeutralSavedPlaceEnrichedDetail.WithSummaries> enrichedDetailWithSummaries(
            UUID owner, UUID card, long deadline, SavedPlaceSourceContract contract) {
        return enrichedDetailWithSummaries(owner, card, deadline, contract.includesTikTok());
    }
    default Optional<NeutralSavedPlaceDetail> detail(UUID owner,UUID card,long deadlineNanos){throw new IllegalStateException("neutral detail unavailable");}
}
