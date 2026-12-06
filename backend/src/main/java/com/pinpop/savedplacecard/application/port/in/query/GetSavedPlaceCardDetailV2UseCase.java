package com.pinpop.savedplacecard.application.port.in.query;

@FunctionalInterface
public interface GetSavedPlaceCardDetailV2UseCase {

	GetSavedPlaceCardDetailV2Result get(GetSavedPlaceCardDetailV2Query query);
}
