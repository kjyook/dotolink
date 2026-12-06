package com.pinpop.extraction.infrastructure.diagnostics;

import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorDiagnostic;

/** Separate private transport: implementations receive only a sanitized, immutable projection. */
public interface ApifyAcquisitionDiagnostics extends AutoCloseable {

    boolean enabled();

    void capture(ApifyDiagnosticProjection.Projection projection, AcquisitionOutcome outcome,
            ProviderErrorDiagnostic diagnostic);

    @Override
    default void close() { }

    static ApifyAcquisitionDiagnostics noop() {
        return new ApifyAcquisitionDiagnostics() {
            @Override public boolean enabled() { return false; }
            @Override public void capture(ApifyDiagnosticProjection.Projection projection,
                    AcquisitionOutcome outcome, ProviderErrorDiagnostic diagnostic) { }
        };
    }
}
