package com.pinpop.providerconcurrency.application.port.in;

import java.util.Objects;

/**
 * Records ordering only, after the source owner has validated a current public source and
 * terminated its fetch/parse task. It grants no source rights and carries no source material.
 */
public record VerifiedDirectSourceAdmission(AdmissionLease requestLease) {
    public VerifiedDirectSourceAdmission {
        Objects.requireNonNull(requestLease, "requestLease");
    }
    @Override public String toString() { return "VerifiedDirectSourceAdmission[request=<redacted>]"; }
}
