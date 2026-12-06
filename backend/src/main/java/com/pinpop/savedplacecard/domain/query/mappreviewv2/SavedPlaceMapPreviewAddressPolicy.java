package com.pinpop.savedplacecard.domain.query.mappreviewv2;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;

/** Selects stored original text; normalization only determines absence. */
public final class SavedPlaceMapPreviewAddressPolicy {
    private SavedPlaceMapPreviewAddressPolicy() { }

    public static String select(boolean userConfirmed, String road, String lot, String confirmed) {
        if (userConfirmed) return present(confirmed) ? confirmed : null;
        if (present(road)) return road;
        return present(lot) ? lot : null;
    }

    private static boolean present(String value) {
        return value != null && !SavedPlaceLibrarySearchNormalizer.normalize(value).isEmpty();
    }
}
