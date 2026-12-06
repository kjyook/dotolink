package com.pinpop.savedplacecard.application.port.in.query.imagesv1;
import java.util.*;
/** Base checks always precede optional query capability. ABSENT header delegates only an entirely legacy batch. */
public interface QueryNeutralPlaceImagesUseCase {
    Result query(PlaceImageBatch.Query query,boolean neutralContract);
    sealed interface Result permits Found,Rejected,Legacy {}
    record Found(UUID dataEpoch,List<PlaceImageBatch.Item> items) implements Result {public Found{items=List.copyOf(items);}}
    enum Rejected implements Result { NOT_FOUND,CONTRACT_REQUIRED,CONTRACT_RETIRED,EPOCH_CHANGED,RIGHTS_UNAVAILABLE,UNAVAILABLE }
    enum Legacy implements Result { INSTANCE }
}
