package com.pinpop.placeresolution.application.port.in;

import java.math.BigDecimal;
import java.util.UUID;

public interface VerifyMapPlaceSelectionUseCase {
    Result verify(UUID owner,String proof,String resultId);
    sealed interface Result permits Selection, Rejected { }
    record Selection(String resultId,String providerPlaceId,String placeName,String categoryName,
                     String categoryGroupCode,String categoryGroupName,String phone,String addressName,String roadAddressName,
                     BigDecimal longitude,BigDecimal latitude,String placeUrl,int providerRank,long observedAt) implements Result {
        @Override public String toString(){return "MapPlaceSelection[redacted]";}
    }
    record Rejected(Reason reason) implements Result { }
    enum Reason { INVALID, EXPIRED, UNAVAILABLE }
}
