package com.pinpop.placeresolution.application.port.in;

/** Last observed coarse checkpoint; never a provider count, percentage or completion signal. */
@FunctionalInterface
public interface PlaceResolutionProgressObserver {
    PlaceResolutionProgressObserver NONE = stage -> { };

    void observed(Stage stage);

    enum Stage { COLLECTING_SOURCE, ORGANIZING_PLACES, CHECKING_LOCATIONS }
}
