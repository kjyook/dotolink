package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;

public interface NaverMapPlaceSearchUseCase {
    boolean available();
    Result search(Command command);
    default Result searchBookmark(Command command, BooleanSupplier authorized, ToIntFunction<NaverPlaceObservation.Content> addressRank) { return new Rejected(Code.SEARCH_UNAVAILABLE); }
    interface BookmarkSaveProof {
        String unwrapForImport(String proof);
        default void lockRevision() {}
    }
    record Command(UUID owner,String query,long deadlineNanos,BooleanSupplier cancelled){@Override public String toString(){return "NaverMapSearchCommand[redacted]";}}
    sealed interface Item permits NaverPlaceCandidate,AddressFocus { }
    record AddressFocus(String kind,String resultId,String displayName,String address,NaverPlaceCandidate.Coordinate coordinate,NaverPlaceCandidate.MapAction mapAction,UUID dataEpoch) implements Item {
        public AddressFocus{if(!"ADDRESS".equals(kind)||coordinate==null||coordinate.kind()!=NaverPlaceCandidate.CoordinateKind.ADDRESS_GEOCODE)throw new IllegalArgumentException("invalid address focus");}
        @Override public String toString(){return "NaverAddressFocus[redacted]";}
    }
    sealed interface Result permits Response,Rejected,ProviderRejected { }
    record Response(String schemaVersion,String profile,UUID dataEpoch,UUID searchId,String status,List<Item> results,String selectionProof,Instant expiresAt) implements Result {
        public Response{results=List.copyOf(results);}
        @Override public String toString(){return "NaverMapSearchResponse[redacted]";}
    }
    enum Code { REQUEST_INVALID,SEARCH_UNAVAILABLE,SEARCH_CONCURRENCY_LIMITED,SEARCH_TIMED_OUT,SEARCH_PROOF_TOO_LARGE }
    record Rejected(Code code,int retryAfterSeconds,boolean userQuota)implements Result{public Rejected(Code code,int retryAfterSeconds){this(code,retryAfterSeconds,false);} public Rejected(Code code){this(code,0);}}
    record ProviderRejected(NaverProviderProblem problem)implements Result { }
}
