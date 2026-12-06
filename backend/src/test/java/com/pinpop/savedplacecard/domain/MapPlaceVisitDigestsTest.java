package com.pinpop.savedplacecard.domain;
import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
class MapPlaceVisitDigestsTest {
  private static final UUID OWNER=UUID.fromString("19000000-0000-4000-8000-000000000001");
  private static final UUID CARD=UUID.fromString("19000000-0000-4000-8000-000000000006");
  private static final String CAPTURED_AT="2026-10-05T14:59:59.999Z";
  @Test void rejectsCompactExponentsThatExpandPastTheRequestBound() {
    var tiny=new BigDecimal("1e-2048");
    assertThatIllegalArgumentException().isThrownBy(()->MapPlaceVisitDigests.locationVisit(OWNER,CARD,tiny,BigDecimal.ZERO,BigDecimal.ONE,CAPTURED_AT));
    assertThatIllegalArgumentException().isThrownBy(()->MapPlaceVisitDigests.locationVisit(OWNER,CARD,BigDecimal.ZERO,tiny,BigDecimal.ONE,CAPTURED_AT));
    assertThatIllegalArgumentException().isThrownBy(()->MapPlaceVisitDigests.locationVisit(OWNER,CARD,BigDecimal.ZERO,BigDecimal.ZERO,tiny,CAPTURED_AT));
  }
  @Test void rejectsExtremeScaleWithoutMaterializingIt() {
    for (String number : new String[]{"1e-999999999", "1e-2147483647", "1e-1023", "-1e-1022"}) {
      var tiny=new BigDecimal(number);
      assertThatIllegalArgumentException().isThrownBy(()->MapPlaceVisitDigests.locationVisit(OWNER,CARD,tiny,BigDecimal.ZERO,BigDecimal.ONE,CAPTURED_AT));
    }
  }
  @Test void preservesBoundedPlainDecimalsAndCanonicalZero() {
    assertThat(MapPlaceVisitDigests.locationVisit(OWNER,CARD,new BigDecimal("1e-1022"),BigDecimal.ZERO,BigDecimal.ONE,CAPTURED_AT)).hasSize(32);
    assertThat(MapPlaceVisitDigests.locationVisit(OWNER,CARD,new BigDecimal("-1e-1021"),BigDecimal.ZERO,new BigDecimal("1.7976931348623157e308"),CAPTURED_AT)).hasSize(32);
    assertThat(MapPlaceVisitDigests.locationVisit(OWNER,CARD,new BigDecimal("0e-2147483647"),BigDecimal.ZERO,BigDecimal.ONE,CAPTURED_AT)).isEqualTo(MapPlaceVisitDigests.locationVisit(OWNER,CARD,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ONE,CAPTURED_AT));
  }
  @Test void frozenCrossLanguageGoldenDigest() throws Exception {
    var f=JsonMapper.builder().build().readTree(getClass().getResourceAsStream("/saved-place-card-query/map-visit-digest-golden.json"));
    var owner=UUID.fromString(f.get("ownerId").stringValue()); var card=UUID.fromString(f.get("cardId").stringValue());
    assertThat(HexFormat.of().formatHex(MapPlaceVisitDigests.mapSave(owner,f.get("resultId").stringValue(),f.get("proof").stringValue()))).isEqualTo(f.get("mapSaveSha256").stringValue());
    assertThat(HexFormat.of().formatHex(MapPlaceVisitDigests.locationVisit(owner,card,new BigDecimal("-0.0"),new BigDecimal("127.5000"),new BigDecimal("1e-7"),"2026-10-05T14:59:59.999Z"))).isEqualTo(f.get("visitSha256").stringValue());
    assertThat(MapPlaceVisitDigests.locationVisit(owner,card,BigDecimal.ZERO,new BigDecimal("127.5"),new BigDecimal("0.0000001"),"2026-10-05T14:59:59.999Z")).isEqualTo(MapPlaceVisitDigests.locationVisit(owner,card,new BigDecimal("-0.0"),new BigDecimal("127.5000"),new BigDecimal("1e-7"),"2026-10-05T14:59:59.999Z"));
  }
}
