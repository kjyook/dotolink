package com.pinpop.placeidentity.application.port.in;
import java.time.Instant;
import java.util.*;
/** Public Local authority only. Query-use is separate from the immutable legacy rights codec. */
public interface ReadSharedPlaceInputUseCase {
    Optional<Input> cold(UUID epoch,UUID publicPlaceId);
    boolean current(UUID epoch,Input pinned);
    /** Bounded public projection; implementations may hydrate one batch in the caller's read snapshot. */
    default Map<UUID,Input> coldBatch(UUID epoch,List<UUID> ids){
        var result=new LinkedHashMap<UUID,Input>();for(var id:ids)cold(epoch,id).ifPresent(input->result.put(id,input));return result;
    }
    default Map<UUID,Boolean> currentBatch(UUID epoch,List<Input> pins){
        var result=new HashMap<UUID,Boolean>();for(var pin:pins)result.put(pin.publicPlaceId(),current(epoch,pin));return result;
    }
    default Optional<String> category(UUID epoch,UUID publicPlaceId){return Optional.empty();}
    interface QueryPolicy {Optional<QueryRights> pin(Instant usedAt);boolean current(QueryRights pin,Instant now);default boolean current(UUID epoch,Input input,Instant now){return current(input.queryRights(),now);}}
    record QueryRights(String policyDigest,Instant usedAt,Instant useUntil,Instant retentionUntil){
        public QueryRights {if(policyDigest==null||!policyDigest.matches("[0-9a-f]{64}")||usedAt==null||usedAt.getNano()!=0)throw new IllegalArgumentException("invalid shared input authority");}
        public boolean active(Instant now){return (useUntil==null||now.isBefore(useUntil))&&(retentionUntil==null||now.isBefore(retentionUntil));}
    }
    record Input(UUID publicPlaceId,String tupleDigest,String name,String address,String addressKind,NeutralPlaceContracts.RightsBinding rights,QueryRights queryRights){
        public Input(UUID id,String digest,String name,String address,String kind,NeutralPlaceContracts.RightsBinding rights){this(id,digest,name,address,kind,rights,null);}
        public Input withQueryRights(QueryRights binding){return new Input(publicPlaceId,tupleDigest,name,address,addressKind,rights,binding);}
        public Input {var tuple=new NaverPublicPlaceIdentity.Tuple(name,NaverPublicPlaceIdentity.AddressKind.valueOf(addressKind),address);
            if(!tuple.publicId().value().equals(publicPlaceId)||!tuple.digest().equals(tupleDigest)||!tuple.title().equals(name)||!tuple.fullAddress().equals(address)||rights.source()!=NeutralPlaceContracts.Source.NAVER_LOCAL)throw new IllegalArgumentException("invalid public input");}
        public boolean permitted(){return NaverServicePolicy.permits(rights)&&queryRights!=null&&rights.effectiveFieldAllowlist().containsAll(List.of("name","ROAD".equals(addressKind)?"roadAddress":"lotAddress"));}
        public Instant deadline(Instant maximum){if(queryRights==null)return Instant.EPOCH;Instant end=NaverServicePolicy.cap(rights,maximum);if(queryRights.useUntil()!=null&&queryRights.useUntil().isBefore(end))end=queryRights.useUntil();if(queryRights.retentionUntil()!=null&&queryRights.retentionUntil().isBefore(end))end=queryRights.retentionUntil();return end;}
        @Override public String toString(){return "SharedPublicInput[redacted]";}
    }
}
