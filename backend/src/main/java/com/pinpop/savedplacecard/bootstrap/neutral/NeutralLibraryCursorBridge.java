package com.pinpop.savedplacecard.bootstrap.neutral;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralLibraryCursors;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.*;
import com.pinpop.savedplacecard.domain.query.libraryv2.*;
import com.pinpop.savedplacecard.infrastructure.libraryux.SavedPlaceLibraryCursorCodec;
import com.pinpop.savedplacecard.infrastructure.query.libraryv2.*;
import java.time.Clock;
import java.util.function.Supplier;
/** Existing query keyring and crypto, with route/epoch/category/filter-bound context. */
public final class NeutralLibraryCursorBridge implements NeutralLibraryCursors {
    private final Supplier<String> keys,kid;private final Clock clock;
    public NeutralLibraryCursorBridge(Supplier<String> keys,Supplier<String> kid,Clock clock){this.keys=keys;this.kid=kid;this.clock=clock;}
    private SavedPlaceLibraryCursorCodec ux(){return new SavedPlaceLibraryCursorCodec(keys.get(),kid.get(),clock);}
    private AesGcmSavedPlaceLibraryCursorAdapter cards(){return new AesGcmSavedPlaceLibraryCursorAdapter(SavedPlaceLibraryCursorKeyring.parse(keys.get(),kid.get()),clock);}
    private static boolean ux(Query q){return q.neutral().reader()==com.pinpop.savedplacecard.domain.neutral.NeutralPlaceReadContext.Reader.LIBRARY_UX;}
    private static SavedPlaceLibraryQueryPolicy.CursorContext context(Query q){return new SavedPlaceLibraryQueryPolicy.EffectiveQuery(q.ownerId(),q.normalizedQuery()==null?null:SavedPlaceLibrarySearchNormalizer.query(q.normalizedQuery()),SavedPlaceLibraryQueryPolicy.CategoryFilter.valueOf(q.category().name()),SavedPlaceLibraryQueryPolicy.ExecutionFilter.valueOf(q.execution().name()),q.limit(),q.includeUserConfirmed(),q.includeMapSaved(),q.neutral()).cursorContext();}
    @Override public Verified verify(Query q){if(ux(q)){var verified=ux().verify(q.cursor(),q);return verified==null?null:new Verified(verified.week(),verified.position());}
        var verified=cards().verify(q.cursor(),context(q));if(verified instanceof com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryCursorPort.Verification.Verified v)return new Verified(new Week(v.week().weekStart(),v.week().weekEndExclusive()),new CursorPosition(v.position().lastSavedAt(),v.position().cardId(),v.position().cardId()));return null;}
    @Override public String issue(Query q,Week week,CursorPosition p){return ux(q)?ux().issue(q,week,p):cards().issue(context(q),new SavedPlaceLibraryExecutionPolicy.WeekWindow(week.start(),week.endExclusive()),new SavedPlaceLibraryQueryPolicy.KeysetPosition(p.lastSavedAt(),p.cardId()));}
}
