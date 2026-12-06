package com.pinpop.extraction.application.service;

import java.time.Duration;
import java.util.concurrent.ExecutorService;

import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;

/** Test-only composition seam for applying the approved compressed logical timing scale. */
public final class ProductionTimingCaptionAcquisitionComposition {

	private ProductionTimingCaptionAcquisitionComposition() {
	}

	public static CaptionAcquisitionWorkflow create(
			CaptionAcquisitionPreflight preflight,
			ProviderConcurrencyCoordinator concurrency,
			CaptionAcquisition captionAcquisition,
			ExecutorService providerExecutor,
			Duration minimumProviderStartBudget) {
		if (minimumProviderStartBudget == null) {
			throw new IllegalArgumentException("minimum provider start budget is required");
		}
		return new CaptionAcquisitionWorkflow(
				preflight, concurrency, captionAcquisition, providerExecutor,
				System::nanoTime, minimumProviderStartBudget.toNanos());
	}
}
