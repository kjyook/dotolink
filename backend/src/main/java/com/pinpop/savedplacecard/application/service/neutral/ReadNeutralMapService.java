package com.pinpop.savedplacecard.application.service.neutral;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralMapUseCase;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceCardView;
import java.util.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewCursorPort;
import com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
/** Stored coordinates only. Missing coordinate rows are filtered before paging, never geocoded on read. */
public final class ReadNeutralMapService implements ReadNeutralMapUseCase {
    private final NeutralPlaceTransactions transactions;private final NeutralLibraryRepository repository;private final SavedPlaceMapPreviewCursorPort cursors;private final NeutralPlaceAccessUseCase access;
    public ReadNeutralMapService(NeutralPlaceTransactions transactions,NeutralLibraryRepository repository,SavedPlaceMapPreviewCursorPort cursors,NeutralPlaceAccessUseCase access){this.transactions=transactions;this.repository=repository;this.cursors=cursors;this.access=access;}
    @Override public boolean hasNaver(UUID owner,boolean maps,long deadline){return NeutralReadTransactions.read(transactions,deadline,()->repository.hasNaver(owner,maps));}
    @Override public Page read(Query input,long deadline){return NeutralReadTransactions.read(transactions,deadline,()->{
        var state=access.state(input.owner());SavedPlaceMapPreviewQueryPolicy.KeysetPosition after=null;
        if(input.cursor()!=null){var verified=cursors.verify(input.cursor(),input.owner(),input.includeUserConfirmed(),input.includeAddress(),input.includeMapSaved(),state.dataEpoch(),input.placeContract());if(!(verified instanceof SavedPlaceMapPreviewCursorPort.Verification.Verified value))throw new InvalidCursor();after=value.position();}
        var q=new SavedPlaceLibraryModels.Query(input.owner(),null,null,SavedPlaceLibraryModels.Category.ALL,false,SavedPlaceLibraryModels.Execution.ALL,SavedPlaceLibraryModels.Sort.RECENT,50,input.cursor(),input.includeUserConfirmed(),input.includeMapSaved(),new NeutralPlaceReadContext(state.dataEpoch(),NeutralPlaceReadContext.Reader.MAP_PREVIEW,null,input.placeContract()));
        var position=after==null?null:new SavedPlaceLibraryModels.CursorPosition(after.lastSavedAt(),after.cardId(),after.cardId());var scope=repository.neutralCount(q,null,null);
        if(scope.staleEpoch())throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);if(scope.missingProjection())throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
        var authorized=scope.rights().isEmpty()?state:access.require(input.owner(),state.dataEpoch(),SaveNaverMapPlaceService.rights(scope.rights()),false);
        var rows=repository.neutralList(q,scope.counts().week(),position,null,101);if(rows.size()>101)throw new IllegalStateException("map row cap");var items=new ArrayList<Item>();var seen=new HashSet<UUID>();var previous=after;
        for(var row:rows.stream().limit(100).toList()){var m=row.metadata();if(!input.owner().equals(m.ownerId())||!seen.add(m.cardId())||m.storageState()!=SavedPlaceLibraryModels.StorageState.ACTIVE||row.longitude()==null||row.latitude()==null)throw new IllegalStateException("neutral map scope mismatch");var current=new SavedPlaceMapPreviewQueryPolicy.KeysetPosition(m.lastSavedAt(),m.cardId());if(previous!=null&&!SavedPlaceMapPreviewQueryPolicy.follows(previous,current))throw new IllegalStateException("map keyset mismatch");previous=current;
            var core=row.naver()==null?null:NeutralSavedPlaceCardView.from(ReadNeutralSavedPlaceService.project(row.naver(),authorized));String lng=decimal(row.longitude()),lat=decimal(row.latitude()),label=core==null?m.displayCategoryLabel():core.displayCategoryLabel();
            // Reuse established global coordinate/text bounds for personal cards as well.
            new com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.SavedPlaceMapPreviewPage.Item(m.cardId(),m.displayName(),lng,lat,com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.SavedPlaceMapPreviewPage.LibraryCategory.valueOf(m.libraryCategory().name()),label,m.displayKeywords(),input.includeAddress()?m.address().displayLabel():null);
            items.add(new Item(m.cardId(),core==null?"USER_CONFIRMED":"NAVER",m.displayName(),lng,lat,m.libraryCategory().name(),label,m.displayKeywords(),input.includeAddress()?m.address().displayLabel():null,core==null?null:core.providerCategoryRaw(),core==null?new NeutralSavedPlaceProjection.Category(null,null,null):core.category(),core));}
        String next=rows.size()>100?cursors.issue(input.owner(),previous,input.includeUserConfirmed(),input.includeAddress(),input.includeMapSaved(),state.dataEpoch(),input.placeContract()):null;
        return new Page("saved-place-map.neutral.v2",state.dataEpoch(),items,new Pagination(100,next));
    });}
    private static String decimal(java.math.BigDecimal value){return value.setScale(15,java.math.RoundingMode.UNNECESSARY).toPlainString();}
}
