package com.pinpop.savedplacecard.application.service.visit;

import java.util.Objects;
import java.util.Optional;

import com.pinpop.savedplacecard.application.port.in.visit.GetSavedPlaceVisitStateUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.GetState;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.StateSnapshot;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort.Disposition;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitState;

/** One-attempt read service using the repository's DB-clock-anchored snapshot. */
public final class SavedPlaceVisitStateService implements GetSavedPlaceVisitStateUseCase {

    private java.util.function.Supplier<com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase> neutralPlaces=()->null;
    public SavedPlaceVisitStateService withNeutralPlaces(java.util.function.Supplier<com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase> places){this.neutralPlaces=Objects.requireNonNull(places);return this;}
	private final SavedPlaceVisitStore store;

	private final SavedPlaceVisitTransactionPort transactions;

	public SavedPlaceVisitStateService(
			SavedPlaceVisitStore store,
			SavedPlaceVisitTransactionPort transactions) {
		this.store = Objects.requireNonNull(store, "store");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
	}

	@Override
	public SavedPlaceVisitStateResult getState(GetState command) {
		Objects.requireNonNull(command, "command");
		try {
            return transactions.read(()->project(command));
        }
        catch(com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Failure denied){return denied.reason()==SavedPlaceVisitMutationResult.Reason.NOT_FOUND?new SavedPlaceVisitStateResult.NotFound():new SavedPlaceVisitStateResult.Failed(SavedPlaceVisitStateResult.Reason.valueOf(denied.reason().name()));}
		catch (SavedPlaceVisitTransactionPort.Failure failure) {
			return new SavedPlaceVisitStateResult.Failed(
					failure.disposition() == Disposition.INTERNAL
							? SavedPlaceVisitStateResult.Reason.INTERNAL
							: SavedPlaceVisitStateResult.Reason.TEMPORARILY_UNAVAILABLE);
		}
		catch (RuntimeException failure) {
			return new SavedPlaceVisitStateResult.Failed(
					SavedPlaceVisitStateResult.Reason.INTERNAL);
		}
	}

    private SavedPlaceVisitStateResult project(GetState command){
			com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Access context=null;
            Optional<StateSnapshot> snapshot=this.store.readState(command.ownerId(),command.cardId());
			if (snapshot.isEmpty()) {
				return new SavedPlaceVisitStateResult.NotFound();
			}
			StateSnapshot value = snapshot.orElseThrow();
            if(command.neutralContract()&&"KAKAO".equals(value.origin()))throw new com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Failure(SavedPlaceVisitMutationResult.Reason.PLACE_DATA_EPOCH_EXPIRED);
            if("NAVER".equals(value.origin())){if(!command.neutralContract())throw new com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Failure(SavedPlaceVisitMutationResult.Reason.PLACE_CONTRACT_REQUIRED);var access=neutralPlaces.get();if(access==null)throw new com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Failure(SavedPlaceVisitMutationResult.Reason.PLACE_CAPABILITY_UNAVAILABLE);context=access.access(command.ownerId(),command.cardId(),command.placeContract());}
			if (value.activePlan() != null
					&& (!command.ownerId().equals(value.activePlan().ownerId())
					|| !command.cardId().equals(value.activePlan().cardId()))) {
				throw new IllegalStateException("visit state owner/card invariant failed");
			}
			SavedPlaceVisitState state = SavedPlaceVisitState.project(
					value.activePlan(), value.visitCount(), value.lastVisitedAt(),
					value.transactionTime());
			SavedPlaceVisitState.ActivePlan active = state.activePlan();
			var result=new SavedPlaceVisitStateResult.Found(new SavedPlaceVisitStateResult.State(
					SavedPlaceVisitStateResult.ExecutionStatus.valueOf(
							state.executionStatus().name()),
					state.visitCount(), state.lastVisitedAt(), state.nextPlannedForDate(),
					active == null ? null : new SavedPlaceVisitStateResult.ActivePlan(
							active.planId(), active.plannedForDate(), active.revision())));
            return context==null?result:new SavedPlaceVisitStateResult.Neutral(context.epoch(),result,context.placeContract());
    }
}
