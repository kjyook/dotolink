package com.pinpop.savedplacecard.application.service.query;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV3UseCase;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV3;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDetailV3QueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardReadTransactionPort;

public final class SavedPlaceCardDetailV3QueryService implements GetSavedPlaceCardDetailV3UseCase {
    private final SavedPlaceCardDetailV3QueryRepository repository;
    private final SavedPlaceCardReadTransactionPort reads;
    public SavedPlaceCardDetailV3QueryService(SavedPlaceCardDetailV3QueryRepository repository, SavedPlaceCardReadTransactionPort reads) {
        this.repository = Objects.requireNonNull(repository); this.reads = Objects.requireNonNull(reads);
    }
    @Override public Optional<SavedPlaceCardDetailV3> get(UUID ownerId, UUID cardId) { return get(ownerId, cardId, false); }
    @Override public Optional<SavedPlaceCardDetailV3> get(UUID ownerId, UUID cardId, boolean includeMapSaved) {
        Objects.requireNonNull(ownerId); Objects.requireNonNull(cardId);
        return reads.detailV3(() -> repository.find(ownerId, cardId, includeMapSaved)).map(diagnosticInput -> SavedPlaceCardDetailV3QueryService.project(diagnosticInput));
    }
    private static SavedPlaceCardDetailV3 project(SavedPlaceCardDetailV3QueryRepository.DetailRecord record) {
        if (record instanceof SavedPlaceCardDetailV3QueryRepository.Kakao kakao) { {
            var info = kakao.sourceInformation();
            return new SavedPlaceCardDetailV3.Kakao(SavedPlaceCardDetailV2QueryService.project(kakao.detail()), info == null ? null :
                new SavedPlaceCardDetailV3.Information(info.sourceUrl(),info.summary(),info.displayTexts()));
        } } else { }
        var privateRecord = (SavedPlaceCardDetailV3QueryRepository.Personal) record;
        var card = privateRecord.card(); var place = privateRecord.place();
        return new SavedPlaceCardDetailV3.Personal(new com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Card(card.id(),
            com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.Relationship.OWNED,
            com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail.StorageState.ACTIVE,
            card.savedAt(),card.lastSavedAt(),card.updatedAt(),card.revision()),privateRecord.sourceUrl(),
            new SavedPlaceCardDetailV3.Place(place.name(),place.address(),place.longitude(),place.latitude(),place.note()),privateRecord.confirmedAt());
    }
}
