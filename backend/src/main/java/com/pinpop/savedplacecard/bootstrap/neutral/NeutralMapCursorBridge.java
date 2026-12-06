package com.pinpop.savedplacecard.bootstrap.neutral;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewCursorPort;
import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy.KeysetPosition;
import com.pinpop.savedplacecard.infrastructure.query.mappreviewv2.*;
import java.util.UUID;
import java.time.Clock;
import java.util.function.Supplier;
/** Lazy existing map cursor keyring; no new key input and no readiness dependency on Kakao/enrichment. */
public final class NeutralMapCursorBridge implements SavedPlaceMapPreviewCursorPort {
    private final Supplier<String> keys,kid;private final Clock clock;
    public NeutralMapCursorBridge(Supplier<String> keys,Supplier<String> kid,Clock clock){this.keys=keys;this.kid=kid;this.clock=clock;}
    private SavedPlaceMapPreviewCursorPort delegate(){return new AesGcmSavedPlaceMapPreviewCursorAdapter(SavedPlaceMapPreviewCursorKeyring.parse(keys.get(),kid.get()),clock);}
    @Override public Verification verify(String token,UUID owner){throw new UnsupportedOperationException("neutral context required");}
    @Override public String issue(UUID owner,KeysetPosition position){throw new UnsupportedOperationException("neutral context required");}
    @Override public Verification verify(String token,UUID owner,boolean personal,boolean address,boolean maps,UUID epoch){return delegate().verify(token,owner,personal,address,maps,java.util.Objects.requireNonNull(epoch));}
    @Override public String issue(UUID owner,KeysetPosition position,boolean personal,boolean address,boolean maps,UUID epoch){return delegate().issue(owner,position,personal,address,maps,java.util.Objects.requireNonNull(epoch));}
    @Override public Verification verify(String token,UUID owner,boolean personal,boolean address,boolean maps,UUID epoch,String contract){return delegate().verify(token,owner,personal,address,maps,java.util.Objects.requireNonNull(epoch),contract);}
    @Override public String issue(UUID owner,KeysetPosition position,boolean personal,boolean address,boolean maps,UUID epoch,String contract){return delegate().issue(owner,position,personal,address,maps,java.util.Objects.requireNonNull(epoch),contract);}

}
