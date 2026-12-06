package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;
import java.util.regex.Pattern;

/** Public display labels for shared places; never the full address. */
final class SharedPlaceLabels {
    private static final Pattern DISTRICT = Pattern.compile("[가-힣0-9]+(?:시|군|구)");
    private static final Pattern TRIM = Pattern.compile("^[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+|[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+$");

    private SharedPlaceLabels() {}

    /** Last non-blank provider category segment ({@code >} separated), else the library category label. */
    static String category(String providerCategoryRaw, String libraryCategory) {
        if (providerCategoryRaw != null) {
            var parts = providerCategoryRaw.split(">", -1);
            for (int i = parts.length - 1; i >= 0; i--) {
                String part = TRIM.matcher(parts[i]).replaceAll("");
                if (!part.isEmpty()) return part;
            }
        }
        return switch (libraryCategory == null ? "OTHER" : libraryCategory) {
            case "CAFE" -> "카페";
            case "FOOD" -> "맛집";
            case "EXHIBITION" -> "전시";
            case "POPUP" -> "팝업";
            default -> "기타";
        };
    }

    /** First two administrative units, e.g. "서울 마포구"; the province alone when no district follows (세종); else null. */
    static String region(String roadAddress, String lotAddress) {
        var province = SavedPlaceCardRegion.resolve(roadAddress, lotAddress);
        if (province.status() != SavedPlaceCardRegion.Status.AVAILABLE) return null;
        String address = roadAddress != null ? roadAddress : lotAddress;
        var tokens = address.strip().split("\\s+");
        if (tokens.length > 1 && DISTRICT.matcher(tokens[1]).matches()) return province.label() + " " + tokens[1];
        return province.label();
    }
}
