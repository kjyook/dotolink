package com.pinpop.placeenrichment.live;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** Previously collected data cannot become UI proof through an empty or partial retry. */
class LiveResponseRunnerRecoveryTest {
 @Test void emptyRetryAfterNativeFailureKeepsFailureAndMakesNoCalls() {
  var fixed=List.of("one","two");var recovery=new LiveRunLedger.Completion(Set.copyOf(fixed),Set.of());
  var receipt=LiveResponseRunner.reusedOnlyReceipt(recovery,fixed);
  assertThat(receipt.get("result")).isEqualTo("FAILED");assertThat(receipt.get("externalProviderCalls")).isEqualTo(0);
  assertThat((Set<?>)receipt.get("reusedVerificationGaps")).hasSize(2);assertThat((List<?>)receipt.get("cases")).isEmpty();
 }
 @Test void remainingSuccessDoesNotFillPriorNativeProofGaps() {
  var recovery=new LiveRunLedger.Completion(Set.of("old"),Set.of());
  assertThat(recovery.covers(List.of("old","new"),List.of("new"))).isFalse();
 }
 @Test void fixedIdsRequireRealCompleteProofAndNeverCountDuplicates() {
  var recovery=new LiveRunLedger.Completion(Set.of("old"),Set.of("old"));
  assertThat(recovery.covers(List.of("old","new"),List.of("new"))).isTrue();
  assertThat(recovery.covers(List.of("old","new","missing"),List.of("new","new"))).isFalse();
  assertThat(recovery.covers(List.of("old","new"),List.of("foreign"))).isFalse();
 }
 @Test void fullyVerifiedPriorInputsCanFinishWithoutStartingRuntime() {
  var fixed=List.of("one","two");var receipt=LiveResponseRunner.reusedOnlyReceipt(new LiveRunLedger.Completion(Set.copyOf(fixed),Set.copyOf(fixed)),fixed);
  assertThat(receipt.get("result")).isEqualTo("PASS_PENDING_FINALIZATION");assertThat(receipt.get("cleanup")).isEqualTo("NO_RUNTIME_STARTED");
  assertThat(receipt.get("externalProviderCalls")).isEqualTo(0);assertThat((Set<?>)receipt.get("reusedVerificationGaps")).isEmpty();
 }
}
