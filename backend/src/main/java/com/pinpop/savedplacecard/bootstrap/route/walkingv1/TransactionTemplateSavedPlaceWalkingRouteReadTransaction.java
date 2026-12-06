package com.pinpop.savedplacecard.bootstrap.route.walkingv1;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationReadFailure;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteDestinationRepository.Destination;
import com.pinpop.savedplacecard.application.port.out.route.walkingv1.SavedPlaceWalkingRouteReadTransaction;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

public final class TransactionTemplateSavedPlaceWalkingRouteReadTransaction
		implements SavedPlaceWalkingRouteReadTransaction {

	private final PlatformTransactionManager transactions;

	public TransactionTemplateSavedPlaceWalkingRouteReadTransaction(
			PlatformTransactionManager transactions) {
		this.transactions = Objects.requireNonNull(transactions, "transactions");
	}

	@Override
	public Optional<Destination> read(
			Duration remaining, Supplier<Optional<Destination>> work) {
		if (remaining == null || remaining.isZero() || remaining.isNegative()) {
			throw new SavedPlaceWalkingRouteDestinationReadFailure(
					SavedPlaceWalkingRouteDestinationReadFailure.Kind.TEMPORARY, null);
		}
		TransactionTemplate template = new TransactionTemplate(this.transactions);
		template.setReadOnly(true);
		template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		long seconds = Math.max(1L, Math.addExact(remaining.toSeconds(), 1L));
		template.setTimeout((int) Math.min(Integer.MAX_VALUE, seconds));
		try {
			Optional<Destination> result = template.execute(status -> work.get());
			if (result == null) {
				throw new IllegalStateException("walking route read transaction returned null");
			}
			return result;
		}
		catch (SavedPlaceWalkingRouteDestinationReadFailure failure) {
			throw failure;
		}
		catch (TransactionException failure) {
			throw new SavedPlaceWalkingRouteDestinationReadFailure(
					SavedPlaceWalkingRouteDestinationReadFailure.Kind.TEMPORARY, failure);
		}
		catch (RuntimeException failure) {
			throw new SavedPlaceWalkingRouteDestinationReadFailure(
					SavedPlaceWalkingRouteDestinationReadFailure.Kind.INTERNAL, failure);
		}
	}
}
