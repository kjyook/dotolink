package com.pinpop.savedplacecard.application.port.out.query.imagesv1;

import java.util.function.Supplier;

public interface PlaceImageReadTransaction {
    <T> T read(Supplier<T> action);
}
