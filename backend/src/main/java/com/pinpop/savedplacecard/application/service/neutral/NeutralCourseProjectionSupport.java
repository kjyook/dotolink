package com.pinpop.savedplacecard.application.service.neutral;
import java.util.*;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceCardView;
import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase.Failure;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
/** Provider-independent course projection stays behind its existing narrow input port. Shared authority lives here. */
public final class NeutralCourseProjectionSupport {
    private final NeutralPlaceAccessUseCase access;
    private final NeutralPlacePersistenceStore store;
    public NeutralCourseProjectionSupport(NeutralPlaceAccessUseCase access,NeutralPlacePersistenceStore store){this.access=Objects.requireNonNull(access);this.store=Objects.requireNonNull(store);}
    public static com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase.Source source(
            String platform, String url, String preview) {
        var source = new com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase.SourceSummary(platform, url);
        if ("TIKTOK".equals(platform) && preview != null
                && !com.pinpop.placeresolution.application.port.in.TikTokSelectionSource.validPreview(preview))
            throw new IllegalArgumentException("invalid TikTok preview");
        return new com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase.Source(source.platform(), source.url());
    }
    public UUID retain(UUID owner,UUID epoch,List<NeutralPlacePersistenceStore.Card> cards,java.time.Instant now){
        if(cards.isEmpty())return null;authorize(owner,epoch,cards);if(store==null)throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);
        var groups=new LinkedHashMap<RightKey,TreeSet<String>>();for(var card:cards)for(var right:NeutralCardRights.all(store,owner,card))groups.computeIfAbsent(new RightKey(right.source(),right.rightsProfileId(),right.rightsProfileDigest(),right.validUntil(),right.retentionDeadline()),ignored->new TreeSet<>()).addAll(right.effectiveFieldAllowlist());
        var rights=groups.entrySet().stream().map(entry->{var k=entry.getKey();return new NeutralPlacePersistenceStore.Right(k.source(),k.id(),k.digest(),List.copyOf(entry.getValue()),k.valid(),k.retention());}).toList();
        UUID id=UUID.randomUUID();store.rights(id,owner,epoch,rights,now);return id;
    }
    public void requireRetained(UUID owner,UUID epoch,UUID rightsId){
        if(store==null||rightsId==null)throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);
        try{var rights=store.rights(owner,epoch,rightsId);if(rights.isEmpty()||rights.size()>3)throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);access.require(owner,epoch,rights.stream().map(right->new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(right.source()),right.rightsProfileId(),right.rightsProfileDigest(),right.effectiveFieldAllowlist(),right.validUntil(),right.retentionDeadline())).toList(),false);}
        catch(NeutralPlaceAccessUseCase.Rejected denied){throw new Failure(denied.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Failure.Kind.PLACE_DATA_EPOCH_EXPIRED:Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}
        catch(Failure denied){throw denied;}catch(RuntimeException unavailable){throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}
    }
    public UUID dataEpoch(UUID owner){try{return access.state(owner).dataEpoch();}catch(RuntimeException unavailable){throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}}
    public Map<UUID,NeutralSavedPlaceCardView> authorize(UUID owner,UUID epoch,List<NeutralPlacePersistenceStore.Card> cards){
        try{
            if(cards.size()>500)throw new Failure(Failure.Kind.INTERNAL,null);var state=access.state(owner);if(!state.dataEpoch().equals(epoch))throw new Failure(Failure.Kind.PLACE_DATA_EPOCH_EXPIRED,null);
            var groups=new LinkedHashMap<RightKey,TreeSet<String>>();
            for(var card:cards){if(!epoch.equals(card.epoch())||card.rights().isEmpty())throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);
                for(var right:NeutralCardRights.all(store,owner,card)){groups.computeIfAbsent(new RightKey(right.source(),right.rightsProfileId(),right.rightsProfileDigest(),right.validUntil(),right.retentionDeadline()),ignored->new TreeSet<>()).addAll(right.effectiveFieldAllowlist());if(groups.size()>3)throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}}
            if(!groups.isEmpty()){var bindings=groups.entrySet().stream().map(entry->{var k=entry.getKey();return new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(k.source()),k.id(),k.digest(),List.copyOf(entry.getValue()),k.valid(),k.retention());}).toList();state=access.require(owner,epoch,bindings,false);}
            var result=new LinkedHashMap<UUID,NeutralSavedPlaceCardView>();for(var card:cards)if(result.put(card.cardId(),NeutralSavedPlaceCardView.from(ReadNeutralSavedPlaceService.project(card,state)))!=null)throw new Failure(Failure.Kind.INTERNAL,null);return Map.copyOf(result);
        }catch(Failure denied){throw denied;}catch(NeutralPlaceAccessUseCase.Rejected denied){throw new Failure(denied.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Failure.Kind.PLACE_DATA_EPOCH_EXPIRED:Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}catch(RuntimeException unavailable){throw new Failure(Failure.Kind.PLACE_CAPABILITY_UNAVAILABLE,null);}
    }
    private record RightKey(String source,String id,String digest,java.time.Instant valid,java.time.Instant retention){ }
}
