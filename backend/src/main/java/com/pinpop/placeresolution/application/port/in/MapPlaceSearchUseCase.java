package com.pinpop.placeresolution.application.port.in;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

public interface MapPlaceSearchUseCase {
    boolean available();
    Result search(Command command);
    record Command(UUID ownerId,String query,long deadlineNanos,BooleanSupplier cancelled) {
        @Override public String toString(){return "MapSearchCommand[redacted]";}
    }
    sealed interface Result permits Response, Rejected { }
    record Response(String schemaVersion,UUID searchId,String status,List<Item> results,String selectionProof,Instant expiresAt) implements Result {
        public Response {results=List.copyOf(results);}
        @Override public String toString(){return "MapSearchResponse[redacted]";}
    }
    sealed interface Item permits Place, Address { }
    record Place(String resultId,String kind,String providerPlaceId,String placeName,String categoryName,
                 String addressName,String roadAddressName,BigDecimal longitude,BigDecimal latitude,String placeUrl,UUID savedCardId) implements Item {
        @Override public String toString(){return "MapPlace[redacted]";}
    }
    record Address(String resultId,String kind,String displayName,String addressName,BigDecimal longitude,BigDecimal latitude) implements Item {
        @Override public String toString(){return "MapAddress[redacted]";}
    }
    record Rejected(Code code,int retryAfterSeconds,boolean userQuota) implements Result {
        public Rejected(Code code,int retryAfterSeconds){this(code,retryAfterSeconds,false);}
        public Rejected(Code code){this(code,code==Code.MAP_SEARCH_RATE_LIMITED?1:0);}
    }
    enum Code {
        MAP_SEARCH_REQUEST_INVALID(400,false),MAP_SEARCH_REQUEST_TOO_LARGE(413,false),MAP_SEARCH_UNSUPPORTED_MEDIA_TYPE(415,false),
        MAP_SEARCH_UNAVAILABLE(503,true),MAP_SEARCH_INTERNAL_ERROR(500,false),MAP_SEARCH_TIMED_OUT(504,true),
        MAP_SEARCH_PROVIDER_FAILED(502,true),MAP_SEARCH_RATE_LIMITED(429,true),MAP_SEARCH_RESULT_TOO_LARGE(502,false);
        private final int status;private final boolean retryable;
        Code(int status,boolean retryable){this.status=status;this.retryable=retryable;}
        public int status(){return status;} public boolean retryable(){return retryable;}
    }
}
