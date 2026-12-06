package com.pinpop.placeenrichment.live;

import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentJsonCodec;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class LiveConfigurationBudgetTest {
 static NeutralEnrichmentBudget budget(String revision,Instant expiry,Map<NeutralEnrichmentCall.Operation,BigDecimal> caps) {
  return new NeutralEnrichmentBudget("budget.v1",revision,expiry,BigDecimal.ONE,caps,"gemini-3.5-flash-lite",8192,"MINIMAL");
 }
 static EnumMap<NeutralEnrichmentCall.Operation,BigDecimal> caps() {
  var values=new EnumMap<NeutralEnrichmentCall.Operation,BigDecimal>(NeutralEnrichmentCall.Operation.class);
  for(var op:NeutralEnrichmentCall.Operation.values())if(op.paid())values.put(op,new BigDecimal("0.34"));return values;
 }
 @Test void executionPlanUsesSortedBudgetFieldsAndOperationKeys() {
  var value=budget("probe-only-no-provider",Instant.parse("2026-10-26T15:00:00Z"),caps());
  // Fixed independently computed SHA-256 of sorted root/cap keys, compact UTF-8 JSON, no newline.
  assertThat(LiveConfiguration.budgetDigest(value)).isEqualTo("98d4ae032fe00961511f87ba471e26725785b613d897e51ec1e645716eb116d1");
  var codec=new NeutralEnrichmentJsonCodec();
  assertThat(LiveConfiguration.budgetDigest(codec.readBudget(codec.writeBudget(value)))).isEqualTo(LiveConfiguration.budgetDigest(value));
 }
 @Test void changedOperationLimitPriceRevisionOrExpiryCannotReusePlanDigest() {
  var expiry=Instant.parse("2026-10-26T15:00:00Z");var baseline=budget("probe-only-no-provider",expiry,caps());
  String original=LiveConfiguration.budgetDigest(baseline);
  for(var op:NeutralEnrichmentCall.Operation.values())if(op.paid()) {
   var changed=caps();changed.put(op,new BigDecimal("0.35"));
   assertThat(LiveConfiguration.budgetDigest(budget("probe-only-no-provider",expiry,changed))).isNotEqualTo(original);
  }
  assertThat(LiveConfiguration.budgetDigest(budget("new-price-revision",expiry,caps()))).isNotEqualTo(original);
  assertThat(LiveConfiguration.budgetDigest(budget("probe-only-no-provider",expiry.plusSeconds(1),caps()))).isNotEqualTo(original);
 }
}
