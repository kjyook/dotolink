package com.pinpop.extraction.application.port.in;

import java.util.Objects;

/** Source-Acquisition-owned authorization boundary used after a current acquisition. */
public interface AuthorizeDerivedPersistenceUseCase {

	boolean ready();

	DerivedPersistenceAuthorization authorize(Command command);

	record Command(NormalizedInstagramUrl target, CaptionAcquisitionHandoff acquisition) {

		public Command {
			Objects.requireNonNull(target, "target");
			Objects.requireNonNull(acquisition, "acquisition");
		}

		@Override
		public String toString() {
			return "Command[target=<redacted>, acquisition=<redacted>]";
		}
	}
}
