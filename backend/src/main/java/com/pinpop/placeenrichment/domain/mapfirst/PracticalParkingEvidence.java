package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.regex.Pattern;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.FieldStatus;

/** Explicit availability/conditions only. An instruction to ask the venue is not an answer. */
public final class PracticalParkingEvidence {
    private PracticalParkingEvidence() { }
    private static final Pattern UNCERTAIN = Pattern.compile("미확인|미정|알 수 없|문의|확인.{0,8}필요|(?:정보|안내).{0,8}없|(?:가능|불가|무료|유료|주차|이용)\\s*여부");
    private static final Pattern ASSERTION = Pattern.compile("불가|불가능|가능|무료|유료|주차장.{0,64}(?:이용|제공|지원)|주차\\s*(?:은|는|가|이)?\\s*(?:없음|없습니다|안됨)");
    private static final Pattern LOCATION = Pattern.compile("주차(?:\\s*위치)?\\s*[:：]\\s*[^.\\n]{0,64}(?:주차장|(?:지하|지상)\\s*\\d+\\s*층|(?:건물|매장)\\s*(?:앞|뒤|옆))");
    public static FieldStatus status(String value) {
        String text = NaverDirectIdentity.normalize(value);
        if (!Pattern.compile("주차|발렛|parking").matcher(text).find()) return FieldStatus.UNKNOWN;
        String asserted = text.replaceAll("(?:가능|불가|무료|유료)\\s*여부|가능(?:한지|할지)|(?:정보|안내).{0,8}없(?:음|습니다)?", "");
        if (!ASSERTION.matcher(asserted).find() && !LOCATION.matcher(asserted).find()) return FieldStatus.UNKNOWN;
        return UNCERTAIN.matcher(text).find() ? FieldStatus.PARTIAL : FieldStatus.PRESENT;
    }
}
