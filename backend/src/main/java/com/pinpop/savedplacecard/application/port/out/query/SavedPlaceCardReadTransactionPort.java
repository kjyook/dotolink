package com.pinpop.savedplacecard.application.port.out.query;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.DetailRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRecord;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV2QueryRepository.DetailV2Record;

/** Starts the approved read transaction only around an actual repository operation. */
public interface SavedPlaceCardReadTransactionPort {

	Optional<DetailRecord> detail(Supplier<Optional<DetailRecord>> read);

	default Optional<DetailV2Record> detailV2(Supplier<Optional<DetailV2Record>> read) {
		throw new UnsupportedOperationException("detail v2 transaction is not configured");
	}

	List<ListRecord> list(Supplier<List<ListRecord>> read);

    default Optional<com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV3QueryRepository.DetailRecord> detailV3(
            Supplier<Optional<com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV3QueryRepository.DetailRecord>> read) {
        throw new UnsupportedOperationException("detail v3 transaction is not configured");
    }
}
