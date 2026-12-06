package com.pinpop.placeresolution.domain.bookmarkimport;

import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.AddressKind;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.Tuple;
import com.pinpop.placeresolution.domain.region.NaverBuildingAddress;
import java.util.Optional;
import java.util.regex.Pattern;

/** Only the fields authorized for a durable Bookmark observation. */
public record NaverBookmarkPlace(String sid, Tuple identity) {
    private static final Pattern SID = Pattern.compile("[1-9][0-9]{0,31}");

    public NaverBookmarkPlace {
        if (!validSid(sid) || identity == null
                || addressKind(identity.fullAddress()).filter(identity.addressKind()::equals).isEmpty()) {
            throw new IllegalArgumentException("invalid Naver bookmark place");
        }
    }

    public static boolean validSid(String sid) {
        return sid != null && SID.matcher(sid).matches();
    }

    public static Optional<NaverBookmarkPlace> from(BookmarkSource.Row row) {
        if (row.eligibility() != BookmarkSource.Eligibility.IMPORTABLE || !validSid(row.sid())) return Optional.empty();
        try {
            return addressKind(row.address()).map(kind -> new NaverBookmarkPlace(row.sid(),
                    new Tuple(row.name(), kind, row.address())));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    private static Optional<AddressKind> addressKind(String address) {
        if (!NaverBuildingAddress.addressOnly(address)) return Optional.empty();
        return NaverBuildingAddress.parse(address).map(parsed -> parsed.road() ? AddressKind.ROAD : AddressKind.LOT);
    }

    @Override public String toString() { return "NaverBookmarkPlace[redacted]"; }
}
