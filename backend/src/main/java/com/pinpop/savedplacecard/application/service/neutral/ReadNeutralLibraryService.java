package com.pinpop.savedplacecard.application.service.neutral;
import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceCardView;

import java.util.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels;
import com.pinpop.savedplacecard.domain.neutral.ArchiveVenueFilter;
import com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
/** No network, enrichment graph or per-row SQL. Counts and rows share one read snapshot. */
public final class ReadNeutralLibraryService implements ReadNeutralLibraryUseCase {
    private final NeutralPlaceTransactions transactions;private final NeutralLibraryRepository repository;private final NeutralLibraryCursors cursors;private final NeutralPlaceAccessUseCase access;private java.util.function.Predicate<String> enabled=reader->true;
    public ReadNeutralLibraryService(NeutralPlaceTransactions transactions,NeutralLibraryRepository repository,NeutralLibraryCursors cursors,NeutralPlaceAccessUseCase access){this.transactions=transactions;this.repository=repository;this.cursors=cursors;this.access=access;}
    public ReadNeutralLibraryService withReaderEnabled(java.util.function.Predicate<String> enabled){this.enabled=Objects.requireNonNull(enabled);return this;}
    private java.util.function.Supplier<com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.ReadLease> sharedReadLease=()->()->{};
    public ReadNeutralLibraryService withSharedReadLease(java.util.function.Supplier<com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.ReadLease> value){sharedReadLease=value;return this;}
    private java.util.function.Supplier<List<String>> sharedProfiles=()->{throw new IllegalStateException("shared library unavailable");};
    public ReadNeutralLibraryService withSharedProfiles(java.util.function.Supplier<List<String>> value){sharedProfiles=value;return this;}
    private com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase enrichment;
    public ReadNeutralLibraryService withEnrichment(com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase reader){enrichment=reader;return this;}
    @Override public boolean hasNaver(UUID owner,boolean maps,long deadline){return NeutralReadTransactions.read(transactions,deadline,()->repository.hasNaver(owner,maps));}
    @Override public Page read(Query input,long deadline){try(com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.ReadLease lease=input.sharedEnrichment()?sharedReadLease.get():()->{}){return NeutralReadTransactions.read(transactions,deadline,()->{
        if(!enabled.test(input.reader()))throw new IllegalStateException("neutral library unavailable");var state=access.state(input.owner());var normalized=input.q()==null?null:SavedPlaceLibrarySearchNormalizer.normalize(input.q());var search=normalized==null||normalized.isEmpty()?null:SavedPlaceLibrarySearchNormalizer.query(normalized);
        var venue = ArchiveVenueFilter.fromQuery(input.category());
        var storedCategory = venue == null
                ? SavedPlaceLibraryModels.Category.valueOf(input.category()) : SavedPlaceLibraryModels.Category.OTHER;
        var sourceContract = SocialSourceContract.valueOf(input.sourceContract().name());
        var query=new SavedPlaceLibraryModels.Query(input.owner(),search==null?null:search.normalized(),search==null?null:search.escapedLikeLiteral(),storedCategory,input.favoriteOnly(),SavedPlaceLibraryModels.Execution.valueOf(input.execution()),SavedPlaceLibraryModels.Sort.valueOf(input.sort()),input.limit(),input.cursor(),input.includeUserConfirmed(),input.includeMapSaved(),new NeutralPlaceReadContext(state.dataEpoch(),NeutralPlaceReadContext.Reader.valueOf(input.reader()),input.regionCode(),input.placeContract(),input.sharedEnrichment()?sharedProfiles.get():null,sourceContract,venue));
        var verified=input.cursor()==null?null:cursors.verify(query);if(input.cursor()!=null&&verified==null)throw new InvalidCursor();
        NeutralLibraryRepository.Scope scope;try{scope=repository.neutralCount(query,verified==null?null:verified.week(),verified==null?null:verified.position());}catch(NeutralLibraryRepository.InvalidAnchor invalid){throw new InvalidCursor();}
        if(scope.staleEpoch())throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
        if(scope.missingProjection())throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
        var authorized=scope.rights().isEmpty()?state:access.require(input.owner(),state.dataEpoch(),SaveNaverMapPlaceService.rights(scope.rights()),false);
        var count=scope.counts();if(verified!=null&&!count.week().equals(verified.week()))throw new IllegalStateException("neutral continuation changed");
        var rows=repository.neutralList(query,count.week(),verified==null?null:verified.position(),count.anchorName(),input.limit()+1);
        com.pinpop.savedplacecard.application.service.libraryux.SavedPlaceLibraryService.validateRows(query,verified==null?null:verified.position(),count.anchorName(),rows.stream().map(NeutralLibraryRepository.Row::metadata).toList());
        if (venue != null && rows.stream().anyMatch(row -> row.naver() == null
                || !state.dataEpoch().equals(row.naver().epoch())
                || !venue.matches(row.naver().observation().providerCategoryRaw()))) {
            throw new IllegalStateException("neutral page escaped venue filter");
        }
        if(rows.size()>input.limit()+1)throw new IllegalStateException("neutral page exceeded bounds");
        boolean more=rows.size()>input.limit();var visible=rows.stream().limit(input.limit()).toList();var seen=new HashSet<UUID>();
        var bindings=visible.stream().filter(row->row.naver()!=null).map(row->row.naver().ownerBindingId()).distinct().toList();
        var extra=input.sharedEnrichment()||enrichment==null||bindings.isEmpty()?Map.<UUID,List<String>>of():enrichment.keywords(input.owner(),state.dataEpoch(),bindings);
        var items=new ArrayList<Item>();for(var row:visible){var m=row.metadata();if(!seen.add(m.cardId())||!input.owner().equals(m.ownerId())||m.storageState()!=SavedPlaceLibraryModels.StorageState.ACTIVE)throw new IllegalStateException("neutral page scope mismatch");
            var region=m.region();var address=m.address();var category=m.category();var core=row.naver()==null?null:NeutralSavedPlaceCardView.from(ReadNeutralSavedPlaceService.project(row.naver(),authorized));
            var contributed=core==null?List.<String>of():extra.getOrDefault(row.naver().ownerBindingId(),List.of());
            var merged=com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryKeywordSelector.neutral(contributed,row.privateKeywords());
            var displayed=contributed.isEmpty()?m.displayKeywords():merged.stream().limit(3).toList();
            int keywordCount=contributed.isEmpty()?m.keywordCount():merged.size();
            items.add(new Item(m.cardId(),core==null?"USER_CONFIRMED":"NAVER",m.displayName(),new Region(region.status().name(),region.code()==null?null:region.code().name(),region.label(),region.reason()==null?null:region.reason().name()),new Address(address.kind(),address.displayLabel(),address.road(),address.lot()),new Category(category.displayLabel(),category.name(),null,null),instant(m.lastSavedAt()),m.thumbnail()==null?null:new Thumbnail(m.thumbnail().kind().name(),m.thumbnail().url()),m.libraryCategory().name(),core==null?m.displayCategoryLabel():core.displayCategoryLabel(),displayed,m.executionStatus().name(),m.visitCount(),instant(m.lastVisitedAt()),m.nextPlannedForDate()==null?null:m.nextPlannedForDate().toString(),m.favorite(),keywordCount,keywordCount>3,m.revision(),core,input.tiktok()&&row.sourcePlatform()!=null?new SourceSummary(row.sourcePlatform(),row.sourceUrl()):null));}
        String next=more?cursors.issue(query,count.week(),visible.getLast().metadata().cursorPosition()):null;
        return new Page(input.youtube() ? "saved-place-library.social.v2" : input.tiktok() ? "saved-place-library.tiktok.v1" : "saved-place-library.neutral.v2",state.dataEpoch(),new QueryView(input.category(),input.execution(),input.sort(),input.favoriteOnly(),"Asia/Seoul",count.week().start().toString(),count.week().endExclusive().toString(),input.regionCode()),new Library(count.activeTotal()),new Counts(count.counts().total(),count.counts().pending(),count.counts().thisWeek(),count.counts().visited()),items,new Pagination(input.limit(),next));
    });}}
    private static String instant(java.time.Instant time){return time==null?null:new java.time.format.DateTimeFormatterBuilder().appendInstant(6).toFormatter().format(time);}
}
