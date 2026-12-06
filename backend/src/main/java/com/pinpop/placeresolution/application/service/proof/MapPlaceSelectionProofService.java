package com.pinpop.placeresolution.application.service.proof;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import com.pinpop.placeresolution.application.port.in.VerifyMapPlaceSelectionUseCase;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceObservation;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupContract;

/** A separate AEAD purpose over immutable observations, without search terms or owner overlay. */
public final class MapPlaceSelectionProofService implements VerifyMapPlaceSelectionUseCase {
    public static final String PURPOSE="MAP_PLACE_SELECTION_V1";
    private final PlaceSaveProofKeyring keys;private final PlaceSaveProofWireCodec wire;private final Clock clock;
    public MapPlaceSelectionProofService(PlaceSaveProofKeyring keys,Clock clock,SecureRandom random){this.keys=keys;this.clock=clock;this.wire=new PlaceSaveProofWireCodec(random);}
    public boolean available(){return keys.enabled();}
    public Issued issue(UUID owner,UUID search,List<Selection> observations){
        if(!available()) throw new IllegalStateException("map proof unavailable");
        long now=clock.instant().getEpochSecond();
        var claims=new Claims(1,PURPOSE,owner,search,now,now+600,observations);validate(claims);
        int header="ppsp1".length()+keys.activeKid().length()+16+3;
        byte[] bytes=RecoveryJson.encode(claims,((32768-header)*3/4)-16);
        try{
            String token=wire.encryptForPurpose(keys.activeKid(),keys.activeKey(),bytes,PURPOSE);
            if(token.length()>32768) throw new RecoveryJson.TooLarge();
            return new Issued(token,claims.expiresAt());
        }catch(GeneralSecurityException failed){throw new IllegalStateException("map proof unavailable");}
        finally{Arrays.fill(bytes,(byte)0);}
    }
    public Result verify(UUID owner,String proof,String resultId){
        if(!available()) return new Rejected(Reason.UNAVAILABLE);
        if(owner==null||proof==null||proof.length()>32768||resultId==null) return new Rejected(Reason.INVALID);
        byte[] bytes=null;
        try{
            var parsed=PlaceSaveProofWireCodec.parse(proof);var key=keys.key(parsed.kid());
            if(key==null) return new Rejected(Reason.INVALID);
            bytes=PlaceSaveProofWireCodec.decryptForPurpose(parsed,key,PURPOSE);
            var root=RecoveryJson.parse(bytes);if(!root.isObject()||root.size()!=7) return new Rejected(Reason.INVALID);
            var claims=RecoveryJson.convert(root,Claims.class);validate(claims);
            long now=clock.instant().getEpochSecond();
            if(!owner.equals(claims.ownerId())||claims.issuedAt()>now+30) return new Rejected(Reason.INVALID);
            if(now>=claims.expiresAt()) return new Rejected(Reason.EXPIRED);
            return claims.observations().stream().filter(item->resultId.equals(item.resultId())).findFirst().<Result>map(item->item)
                .orElseGet(()->new Rejected(Reason.INVALID));
        }catch(GeneralSecurityException|PlaceSaveProofWireCodec.InvalidWireException|RuntimeException invalid){return new Rejected(Reason.INVALID);}
        finally{if(bytes!=null) Arrays.fill(bytes,(byte)0);}
    }
    private static void validate(Claims claims){
        if(claims.v()!=1||!PURPOSE.equals(claims.purpose())||claims.ownerId()==null||claims.searchId()==null||claims.issuedAt()<0
            ||claims.expiresAt()-claims.issuedAt()!=600||claims.observations()==null||claims.observations().isEmpty()||claims.observations().size()>5) throw invalid();
        var ids=new java.util.HashSet<String>();
        for(var item:claims.observations()){
            if(item==null||!item.providerPlaceId().matches("[1-9][0-9]{0,31}")||!ids.add(item.providerPlaceId())
                ||!item.resultId().equals("map:"+claims.searchId()+":place:"+item.providerPlaceId())||item.observedAt()<0||item.observedAt()>claims.issuedAt()
                ||!item.placeUrl().equals("https://place.map.kakao.com/"+item.providerPlaceId())) throw invalid();
            new PlaceObservation("KAKAO",item.providerPlaceId(),item.placeName(),item.categoryName(),item.categoryGroupCode(),item.categoryGroupName(),
                item.phone(),item.addressName(),item.roadAddressName(),item.longitude(),item.latitude(),java.net.URI.create(item.placeUrl()),item.providerRank());
            bound(item.placeName(),1024);bound(item.categoryName(),1024);bound(item.categoryGroupCode(),64);bound(item.categoryGroupName(),256);
            bound(item.phone(),256);bound(item.addressName(),1024);bound(item.roadAddressName(),1024);bound(item.placeUrl(),256);
            for(var coordinate:List.of(item.longitude(),item.latitude())) {
                if(coordinate.precision()>64||coordinate.signum()!=0&&coordinate.stripTrailingZeros().scale()>15)throw invalid();
                coordinate.setScale(15,java.math.RoundingMode.UNNECESSARY);
            }
        }
    }
    private static void bound(String value,int cap){
        if(value==null)return;
        PlaceLookupContract.requireWellFormedUnicode(value,"map provider text");
        if(value.isBlank()||value.codePoints().anyMatch(Character::isISOControl))throw invalid();
        if(PlaceLookupContract.utf8Length(value)>cap)throw new RecoveryJson.TooLarge();
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid map selection proof");}
    public record Issued(String token,long expiresAt){@Override public String toString(){return "MapProof[redacted]";}}
    public record Claims(int v,String purpose,UUID ownerId,UUID searchId,long issuedAt,long expiresAt,List<Selection> observations){
        public Claims{observations=List.copyOf(observations);}
        @Override public String toString(){return "MapProofClaims[redacted]";}
    }
}
