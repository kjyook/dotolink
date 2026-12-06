package com.pinpop.extraction.application.service;

import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.out.CleanupOutcome;

/** Internal acquisition-only readiness seam composed by extraction bootstrap. */
@FunctionalInterface
public interface CaptionAcquisitionPreflight {

	Result evaluate();

	sealed interface Result permits Ready, Rejected {
	}

	record Ready(CaptionAcquisition.Context context) implements Result {
		public Ready {
			if (context == null) {
				throw new IllegalArgumentException("caption acquisition context must be present");
			}
		}
	}

	record Rejected(
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup) implements Result {
		public Rejected {
			if (acquisition == null || cleanup == null) {
				throw new IllegalArgumentException("rejected acquisition stages must be present");
			}
		}
	}
}
