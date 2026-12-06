package com.pinpop.placeenrichment.live;

import java.math.BigDecimal;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

/** Ledger primitive fixtures have no execution authority and never start Docker or providers. */
class LiveRunLedgerTest {
 @TempDir Path root;
 LiveRunPlan plan;
 @BeforeEach void prepare()throws Exception {
  LiveRunPlanTest.fixtureTemporaryRoot();
  var json=LiveRunPlanTest.example();String id="ledger-"+UUID.randomUUID();json.put("executionId",id);json.put("output","/private/tmp/pinpop-live-response-"+id);
  plan=LiveRunPlanTest.plan(json);Path record=root.resolve(plan.recordPath());Files.createDirectories(record.getParent());Files.writeString(record,"unit fixture only; not an Approved execution");
  LiveRunPlan.command(root,List.of("git","init","--initial-branch=test"));
  LiveRunPlan.command(root,List.of("git","-c","user.name=Fixture","-c","user.email=fixture@example.test","commit","--allow-empty","-m","Initial fixture"));
 }
 @AfterEach void remove()throws Exception {
  if(plan!=null&&Files.exists(plan.output))try(var files=Files.walk(plan.output)){for(Path file:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(file);}
 }
 @Test void exclusiveLeaseAndFirstDeadlineSurviveSequentialAttempts()throws Exception {
  Map<String,Object> first;Path output;
  try(var ledger=LiveRunLedger.open(plan,root)) {
   output=ledger.beginAttempt();first=ledger.summary();assertThatThrownBy(()->LiveRunLedger.open(plan,root)).isInstanceOf(Exception.class);
   ledger.finishAttempt(output);
  }
  try(var resumed=LiveRunLedger.open(plan,root)) {
   assertThat(resumed.summary().get("firstStartedAt")).isEqualTo(first.get("firstStartedAt"));assertThat(resumed.summary().get("deadline")).isEqualTo(first.get("deadline"));assertThat(resumed.summary().get("attempts")).isEqualTo(1);
   assertThat(resumed.beginAttempt().getFileName().toString()).isEqualTo("attempt-0002");
  }
 }
 @Test void conservativeCostAndCallReservationIsNeverResetByReopen()throws Exception {
  String key=plan.inputs.getFirst().id();UUID job=UUID.randomUUID();
  try(var ledger=LiveRunLedger.open(plan,root)) {
   ledger.beginAttempt();ledger.bind(key,job);
   assertThat(ledger.reserve(key,"PROVIDER","TAVILY_SEARCH",new BigDecimal("0.02"),new BigDecimal("0.05"),job.toString())).isTrue();
   assertThat(ledger.reserve(key,"PROVIDER","TAVILY_EXTRACT_BASIC",new BigDecimal("0.02"),new BigDecimal("0.05"),job.toString())).isTrue();
  }
  try(var ledger=LiveRunLedger.open(plan,root)) {
   ledger.beginAttempt();assertThat(ledger.reserve(key,"PROVIDER","MODEL_WEB",new BigDecimal("0.02"),new BigDecimal("0.05"),job.toString())).isFalse();assertThat((List<?>)ledger.summary().get("reservations")).hasSize(2);
  }
 }
 @Test void inputCumulativeSixteenAndGlobalImagesEightyRemainSpent()throws Exception {
  String key=plan.inputs.getFirst().id();UUID job=UUID.randomUUID();
  try(var ledger=LiveRunLedger.open(plan,root)) {
   ledger.beginAttempt();ledger.bind(key,job);
   for(int i=0;i<16;i++)assertThat(ledger.reserve(key,"PROVIDER","NAVER_DIRECT_HTTP",BigDecimal.ZERO,BigDecimal.ONE,job.toString())).isTrue();
   for(int i=0;i<80;i++)ledger.reserveImage();
  }
  try(var ledger=LiveRunLedger.open(plan,root)) {
   ledger.beginAttempt();ledger.bind(key,UUID.randomUUID());assertThat(ledger.reserve(key,"PROVIDER","NAVER_DIRECT_HTTP",BigDecimal.ZERO,BigDecimal.ONE,job.toString())).isFalse();assertThatThrownBy(ledger::reserveImage).isInstanceOf(com.pinpop.placeimage.application.port.out.ImageFailure.class);
  }
 }
 @Test void changedOrMissingJournalAndExtendedDeadlineAreNeverReset()throws Exception {
  try(var ledger=LiveRunLedger.open(plan,root)){ledger.beginAttempt();}
  Path file=plan.output.resolve("ledger.json");byte[] original=Files.readAllBytes(file);var changed=(tools.jackson.databind.node.ObjectNode)LiveRunPlan.JSON.readTree(original);changed.put("deadline","2027-01-01T00:00:00Z");Files.write(file,LiveRunPlan.JSON.writeValueAsBytes(changed));
  assertThatThrownBy(()->LiveRunLedger.open(plan,root)).isInstanceOf(IllegalArgumentException.class);
  Files.delete(file);assertThatThrownBy(()->LiveRunLedger.open(plan,root)).isInstanceOf(IllegalArgumentException.class);
 }
 @Test void receiptBoundVerifiedRejectionsAreCompletedWithoutPaidRepetition()throws Exception {
  String ready=plan.inputs.get(0).id(),failed=plan.inputs.get(1).id();Path output;
  try(var ledger=LiveRunLedger.open(plan,root)) {
   output=ledger.beginAttempt();Files.writeString(output.resolve("receipt.json"),LiveRunPlan.JSON.writeValueAsString(Map.of("result","PASS","cases",List.of(Map.of("case",ready,"verification","PASS","jobStatus","READY"),Map.of("case",failed,"verification","PASS","jobStatus","FAILED")))));ledger.finishAttempt(output);
  }
  try(var ledger=LiveRunLedger.open(plan,root)){assertThat(ledger.completedCases()).containsExactlyInAnyOrder(ready,failed);}
  Files.writeString(output.resolve("receipt.json"),"{}");try(var ledger=LiveRunLedger.open(plan,root)){assertThatThrownBy(ledger::completedCases).isInstanceOf(IllegalArgumentException.class);}
 }
 @Test void aFinalizedFailedAttemptKeepsCollectedRowsAndTheirUnfinishedProof()throws Exception {
  String ready=plan.inputs.get(0).id(),rejected=plan.inputs.get(1).id(),failed=plan.inputs.get(2).id(),pending=plan.inputs.get(3).id();
  Map<String,Object> first;
  try(var ledger=LiveRunLedger.open(plan,root)) {
   Path output=ledger.beginAttempt();UUID job=UUID.randomUUID();ledger.bind(ready,job);
   ledger.reserve(ready,"PROVIDER","NAVER_DIRECT_HTTP",BigDecimal.ZERO,BigDecimal.ONE,job.toString());first=ledger.summary();
   Files.writeString(output.resolve("receipt.json"),LiveRunPlan.JSON.writeValueAsString(Map.of("result","FAILED","nativePreview","FAILED","cases",List.of(
    Map.of("case",ready,"verification","PASS","jobStatus","READY"),Map.of("case",rejected,"verification","PASS","jobStatus","FAILED"),
    Map.of("case",failed,"verification","FAILED"),Map.of("case",pending,"verification","NOT_ATTEMPTED")))));
   ledger.finishAttempt(output);
  }
  try(var resumed=LiveRunLedger.open(plan,root)) {
   var recovery=resumed.completedEvidence();assertThat(recovery.collected()).containsExactlyInAnyOrder(ready,rejected);assertThat(recovery.verified()).isEmpty();
   assertThat(recovery.gaps()).containsExactlyInAnyOrder(ready,rejected);
   assertThat(resumed.summary().get("deadline")).isEqualTo(first.get("deadline"));assertThat((List<?>)resumed.summary().get("reservations")).hasSize(1);
   resumed.beginAttempt();assertThat((List<?>)resumed.summary().get("reservations")).hasSize(1);
  }
 }
 @Test void verifiedNewRowsRemainVerifiedEvenWhenEarlierGapsKeepGlobalFailure()throws Exception {
  String key=plan.inputs.getFirst().id();
  try(var ledger=LiveRunLedger.open(plan,root)) {
   Path output=ledger.beginAttempt();Files.writeString(output.resolve("receipt.json"),LiveRunPlan.JSON.writeValueAsString(Map.of("result","FAILED","attemptVerification","PASS","nativePreview","PASS","cases",List.of(Map.of("case",key,"verification","PASS")))));ledger.finishAttempt(output);
  }
  try(var resumed=LiveRunLedger.open(plan,root)){assertThat(resumed.completedEvidence().verified()).containsExactly(key);}
 }
 @Test void unfinalizedAndUnconfirmedReceiptsCannotRecoverCollectedRows()throws Exception {
  try(var ledger=LiveRunLedger.open(plan,root)) {
   Path output=ledger.beginAttempt();Files.writeString(output.resolve("receipt.json"),LiveRunPlan.JSON.writeValueAsString(Map.of("result","FAILED","cases",List.of(Map.of("case",plan.inputs.getFirst().id(),"verification","PASS")))));
   assertThat(ledger.completedCases()).isEmpty();ledger.finishAttempt(output);
  }
  Path file=plan.output.resolve("ledger.json");var state=(tools.jackson.databind.node.ObjectNode)LiveRunPlan.JSON.readTree(Files.readAllBytes(file));
  ((tools.jackson.databind.node.ObjectNode)state.path("attempts").get(0)).put("cleanup","UNCONFIRMED");Files.write(file,LiveRunPlan.JSON.writeValueAsBytes(state));
  assertThatThrownBy(()->LiveRunLedger.open(plan,root)).isInstanceOf(IllegalStateException.class);
 }
 @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
 void sealedFinalizationCrashRecoversBeforeOrAfterReceiptReplacement(boolean replaced)throws Exception {
  String key=plan.inputs.getFirst().id();Path output;Map<String,Object> first;
  try(var ledger=LiveRunLedger.open(plan,root)) {
   output=ledger.beginAttempt();UUID job=UUID.randomUUID();ledger.bind(key,job);
   ledger.reserve(key,"PROVIDER","TAVILY_SEARCH",new BigDecimal("0.02"),BigDecimal.ONE,job.toString());first=ledger.summary();
   Files.writeString(output.resolve("receipt.json"),LiveRunPlan.JSON.writeValueAsString(Map.of("result","PASS_PENDING_FINALIZATION","cases",List.of(Map.of("case",key,"verification","PASS")))));ledger.finishAttempt(output);
  }
  markFinalizing();byte[] finalized=Files.readAllBytes(output.resolve("receipt.json"));
  if(!replaced){var pending=(tools.jackson.databind.node.ObjectNode)LiveRunPlan.RECEIPTS.readTree(finalized);pending.put("result","PASS_PENDING_FINALIZATION");pending.remove("executionCleanup");Files.write(output.resolve("receipt.json"),LiveRunPlan.RECEIPTS.writeValueAsBytes(pending));}
  for(int i=0;i<2;i++)try(var resumed=LiveRunLedger.open(plan,root)) {
   assertThat(resumed.completedEvidence().verified()).containsExactly(key);assertThat(resumed.summary().get("attempts")).isEqualTo(1);
   assertThat(resumed.summary().get("deadline")).isEqualTo(first.get("deadline"));assertThat((List<?>)resumed.summary().get("reservations")).hasSize(1);
   assertThat(Files.readAllBytes(output.resolve("receipt.json"))).isEqualTo(finalized);
  }
 }
 @Test void sealedFailedReceiptRecoversCollectionWithoutClaimingNativeProof()throws Exception {
  String key=plan.inputs.getFirst().id();
  try(var ledger=LiveRunLedger.open(plan,root)) {
   Path output=ledger.beginAttempt();Files.writeString(output.resolve("receipt.json"),LiveRunPlan.JSON.writeValueAsString(Map.of("result","FAILED","nativePreview","FAILED","cases",List.of(Map.of("case",key,"verification","PASS")))));ledger.finishAttempt(output);
  }
  markFinalizing();try(var resumed=LiveRunLedger.open(plan,root)){assertThat(resumed.completedEvidence().collected()).containsExactly(key);assertThat(resumed.completedEvidence().gaps()).containsExactly(key);}
 }
 @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"missingHash","wrongHash","missingReceipt","malformed","changedCase","unconfirmed","failedStatus"})
 void unsealedOrUncertainFinalizationBlocksBeforeAnotherAttempt(String damage)throws Exception {
  Path output;
  try(var ledger=LiveRunLedger.open(plan,root)){output=ledger.beginAttempt();Files.writeString(output.resolve("receipt.json"),"{\"result\":\"PASS_PENDING_FINALIZATION\",\"cases\":[]}");ledger.finishAttempt(output);}
  markFinalizing();Path file=plan.output.resolve("ledger.json");var state=(tools.jackson.databind.node.ObjectNode)LiveRunPlan.JSON.readTree(Files.readAllBytes(file));var item=(tools.jackson.databind.node.ObjectNode)state.path("attempts").get(0);
  switch(damage){
   case "missingHash"->item.remove("receiptSha256");case "wrongHash"->item.put("receiptSha256","0".repeat(64));
   case "missingReceipt"->Files.delete(output.resolve("receipt.json"));case "malformed"->Files.writeString(output.resolve("receipt.json"),"{");
   case "changedCase"->Files.writeString(output.resolve("receipt.json"),"{\"result\":\"PASS\",\"executionCleanup\":\"CLOSED\",\"cases\":[{\"case\":\"unexpected\"}]}");
   case "unconfirmed"->Files.writeString(output.resolve("receipt.json"),"{\"result\":\"PASS\",\"executionCleanup\":\"UNCONFIRMED\",\"cases\":[]}");
   case "failedStatus"->{item.put("status","FINALIZATION_FAILED");item.put("cleanup","CLOSED");}
  }
  Files.write(file,LiveRunPlan.JSON.writeValueAsBytes(state));byte[] before=Files.readAllBytes(file);
  assertThatThrownBy(()->LiveRunLedger.open(plan,root)).isInstanceOf(Exception.class);assertThat(Files.readAllBytes(file)).isEqualTo(before);assertThat(Files.exists(plan.output.resolve("attempt-0002"))).isFalse();
 }
 private void markFinalizing()throws Exception {
  Path file=plan.output.resolve("ledger.json");var state=(tools.jackson.databind.node.ObjectNode)LiveRunPlan.JSON.readTree(Files.readAllBytes(file));((tools.jackson.databind.node.ObjectNode)state.path("attempts").get(0)).put("status","FINALIZING");Files.write(file,LiveRunPlan.JSON.writeValueAsBytes(state));
 }
 @Test void finalPersistenceFailureCannotLeaveAPassReceipt()throws Exception {
  try(var ledger=LiveRunLedger.open(plan,root)) {
   Path output=ledger.beginAttempt();Files.writeString(output.resolve("receipt.json"),"{\"result\":\"PASS_PENDING_FINALIZATION\",\"cases\":[]}");
   Files.delete(plan.output.resolve("ledger.json"));Files.createDirectory(plan.output.resolve("ledger.json"));
   assertThatThrownBy(()->ledger.finishAttempt(output)).isInstanceOf(Exception.class);
   assertThat(LiveRunPlan.RECEIPTS.readTree(Files.readAllBytes(output.resolve("receipt.json"))).path("result").asString()).isEqualTo("FAILED");
  }
 }
 @Test void unconfirmedCrashDoesNotClaimDockerCleanupProvesOsExit()throws Exception {
  try(var ledger=LiveRunLedger.open(plan,root)){ledger.beginAttempt();}
  Path file=plan.output.resolve("ledger.json");var state=(tools.jackson.databind.node.ObjectNode)LiveRunPlan.JSON.readTree(Files.readAllBytes(file));((tools.jackson.databind.node.ObjectNode)state.path("attempts").get(0)).put("cleanup","UNCONFIRMED");Files.write(file,LiveRunPlan.JSON.writeValueAsBytes(state));byte[] original=Files.readAllBytes(file);
  assertThatThrownBy(()->LiveRunLedger.open(plan,root)).isInstanceOf(IllegalStateException.class).hasMessageContaining("UNCONFIRMED");assertThat(Files.readAllBytes(file)).isEqualTo(original);
 }
 @Test void runtimeCleanupFailureRemainsUnconfirmedWithoutTouchingDocker()throws Exception {
  try(var ledger=LiveRunLedger.open(plan,root)) {
   Path output=ledger.beginAttempt();var attemptField=LiveRunLedger.class.getDeclaredField("attempt");attemptField.setAccessible(true);((Map<String,Object>)attemptField.get(ledger)).put("session",UUID.randomUUID().toString());
   Files.writeString(output.resolve("receipt.json"),"{\"result\":\"FAILED\",\"cleanup\":\"UNCONFIRMED\",\"cases\":[]}");
   assertThatThrownBy(()->ledger.finishAttempt(output)).isInstanceOf(IllegalArgumentException.class);
   var receipt=LiveRunPlan.RECEIPTS.readTree(Files.readAllBytes(output.resolve("receipt.json")));assertThat(receipt.path("executionCleanup").asString()).isEqualTo("UNCONFIRMED");
   var state=LiveRunPlan.JSON.readTree(Files.readAllBytes(plan.output.resolve("ledger.json")));assertThat(state.path("attempts").get(0).path("cleanup").asString()).isEqualTo("UNCONFIRMED");
  }
 }
 @Test void explicitOperationalCleanupConfirmationKeepsTheFirstDeadline()throws Exception {
  Map<String,Object> first;Path output;
  try(var ledger=LiveRunLedger.open(plan,root)){output=ledger.beginAttempt();first=ledger.summary();}
  Path file=plan.output.resolve("ledger.json");var state=(tools.jackson.databind.node.ObjectNode)LiveRunPlan.JSON.readTree(Files.readAllBytes(file));((tools.jackson.databind.node.ObjectNode)state.path("attempts").get(0)).put("cleanup","UNCONFIRMED");Files.write(file,LiveRunPlan.JSON.writeValueAsBytes(state));
  var proof=Map.of("attempt","attempt-0001","planSha256",plan.sha256,"ledgerSha256",LiveRunPlan.digest(Files.readAllBytes(file)),"confirmedBy","unit-fixture-only","confirmedAt",Instant.now().toString(),"statement","OWNED_OS_CHILDREN_AND_TLS_FILES_REMOVED");Files.writeString(output.resolve("cleanup-confirmation.json"),LiveRunPlan.JSON.writeValueAsString(proof));
  try(var resumed=LiveRunLedger.open(plan,root)){assertThat(resumed.summary().get("deadline")).isEqualTo(first.get("deadline"));assertThat(resumed.beginAttempt().getFileName().toString()).isEqualTo("attempt-0002");}
 }
 @Test void executionBudgetDenialStopsBeforeTheProductionReservation()throws Exception {
  var delegate=org.mockito.Mockito.mock(com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort.class);
  var job=org.mockito.Mockito.mock(com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentJob.class);
  var pins=org.mockito.Mockito.mock(com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentPins.class);
  UUID id=UUID.randomUUID(),token=UUID.randomUUID();String key=plan.inputs.getFirst().id();
  var original=LiveResponseRunner.offlineSettings().budget().orElseThrow();var budget=new com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentBudget(original.schemaVersion(),original.priceRevision(),original.validUntil(),new BigDecimal("0.02"),original.maxDispatchUsd(),original.model(),original.outputTokenCeiling(),original.thinkingLevel());
  org.mockito.Mockito.when(delegate.find(id,false)).thenReturn(Optional.of(job));org.mockito.Mockito.when(job.pins()).thenReturn(pins);org.mockito.Mockito.when(pins.budget()).thenReturn(budget);
  var operation=com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.MODEL_WEB;
  org.mockito.Mockito.when(delegate.reserveCall(id,1L,token,operation,List.of())).thenReturn(new com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort.Reservation(com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort.ReservationStatus.FENCE_LOST,null));
  try(var ledger=LiveRunLedger.open(plan,root)) {
   ledger.beginAttempt();ledger.bind(key,id);var guarded=ledger.guard(delegate);
   guarded.reserveCall(id,1L,token,operation,List.of());guarded.reserveCall(id,1L,token,operation,List.of());
   assertThat(guarded.reserveCall(id,1L,token,operation,List.of()).status()).isEqualTo(com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort.ReservationStatus.BUDGET_EXHAUSTED);
   org.mockito.Mockito.verify(delegate,org.mockito.Mockito.times(2)).reserveCall(id,1L,token,operation,List.of());
  }
 }

}
