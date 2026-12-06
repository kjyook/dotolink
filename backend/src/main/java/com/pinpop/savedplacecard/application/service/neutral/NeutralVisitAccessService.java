package com.pinpop.savedplacecard.application.service.neutral;
import com.pinpop.savedplacecard.application.port.in.visit.*;
import com.pinpop.savedplacecard.application.port.in.NeutralSavedPlaceProjection;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import java.time.Instant;
import java.util.*;
import static com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Reason.*;
/** Own saved-card authority, reused by the existing visit transaction and legacy plan paths. */
public final class NeutralVisitAccessService implements NeutralVisitAccessUseCase {
    private final NeutralPlacePersistenceStore store;private final NeutralPlaceAccessUseCase access;
    public NeutralVisitAccessService(NeutralPlacePersistenceStore store,NeutralPlaceAccessUseCase access){this.store=Objects.requireNonNull(store);this.access=Objects.requireNonNull(access);}
    @Override public Access access(UUID owner,UUID card,boolean negotiated){
        return access(owner,card,negotiated?"neutral-v1":null);
    }
    @Override public Access access(UUID owner,UUID card,String contract){
        if(!"neutral-v1".equals(contract)&&!"neutral-v2".equals(contract))throw new Failure(PLACE_CONTRACT_REQUIRED);
        return guarded(()->{var locator=store.locator(owner,card).orElseThrow(()->new Failure(NOT_FOUND));var epoch=locator.epoch();if(!epoch.equals(access.state(owner).dataEpoch()))throw new Failure(PLACE_DATA_EPOCH_EXPIRED);
            var value=store.cardById(owner,card).orElseThrow(()->new Failure(PLACE_CAPABILITY_UNAVAILABLE));if("neutral-v1".equals(contract)&&value.identityScheme()!=null)throw new Failure(PLACE_CONTRACT_REQUIRED);var state=access.require(owner,epoch,SaveNaverMapPlaceService.rights(NeutralCardRights.all(store,owner,value)),false);var p=ReadNeutralSavedPlaceService.project(value,state);
            return new Access(epoch,value.ownerBindingId(),p.rewardGroupId(),p.observation().coordinate()==null?null:p.observation().coordinate().lat().doubleValue(),p.observation().coordinate()==null?null:p.observation().coordinate().lng().doubleValue(),p.visitAvailability()==NeutralSavedPlaceProjection.RewardEligibility.ELIGIBLE,contract);});
    }
    @Override public UUID retain(UUID owner,UUID card,UUID epoch,Instant now){return guarded(()->{var value=store.cardById(owner,card).orElseThrow(()->new Failure(PLACE_CAPABILITY_UNAVAILABLE));var rights=NeutralCardRights.all(store,owner,value);access.require(owner,epoch,SaveNaverMapPlaceService.rights(rights),false);UUID id=UUID.randomUUID();store.rights(id,owner,epoch,rights,now);return id;});}
    @Override public void requireRetained(UUID owner,UUID epoch,UUID rights){guarded(()->{if(rights==null)throw new Failure(PLACE_CAPABILITY_UNAVAILABLE);var bindings=store.rights(owner,epoch,rights);if(bindings.isEmpty())throw new Failure(PLACE_CAPABILITY_UNAVAILABLE);access.require(owner,epoch,SaveNaverMapPlaceService.rights(bindings),false);return true;});}
    private static <T>T guarded(java.util.function.Supplier<T> work){try{return work.get();}catch(Failure denied){throw denied;}catch(NeutralPlaceAccessUseCase.Rejected denied){throw new Failure(denied.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?PLACE_DATA_EPOCH_EXPIRED:PLACE_CAPABILITY_UNAVAILABLE);}catch(RuntimeException unavailable){throw new Failure(PLACE_CAPABILITY_UNAVAILABLE);}}
}
