package com.pinpop.savedplacecard.application.port.out.query.libraryv2;

import java.util.Objects;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.WeekWindow;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CursorContext;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.KeysetPosition;

/** Authenticated-encryption boundary; cryptography and clocks belong to its adapter. */
public interface SavedPlaceLibraryCursorPort {

	Verification verify(String cursor, CursorContext context);

	String issue(CursorContext context, WeekWindow week, KeysetPosition position);

	sealed interface Verification {

		record Verified(WeekWindow week, KeysetPosition position) implements Verification {
			public Verified {
				Objects.requireNonNull(week, "week");
				Objects.requireNonNull(position, "position");
			}
		}

		record Invalid() implements Verification {
		}
	}
}
