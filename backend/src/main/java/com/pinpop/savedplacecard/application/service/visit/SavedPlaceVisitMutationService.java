package com.pinpop.savedplacecard.application.service.visit;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.in.visit.CancelSavedPlaceVisitPlanUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.MarkSavedPlaceVisitedUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.CancelPlan;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.MarkVisited;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.PlanVersion;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.UpsertPlan;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Failed;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Reason;
import com.pinpop.savedplacecard.application.port.in.visit.UpsertSavedPlaceVisitPlanUseCase;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitIdGenerator;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitIdGenerator.Kind;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.ClaimResult;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.MutationRequest;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.StoredMutation;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.StoredMutationResult;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.VisitSummary;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort.Disposition;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitBounds;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Status;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPolicy;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPolicy.Transition;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord.CompletionMethod;

/** Pure orchestration for replay-safe visit mutations and bounded transaction retries. */
public final class SavedPlaceVisitMutationService implements
		UpsertSavedPlaceVisitPlanUseCase,
		CancelSavedPlaceVisitPlanUseCase,
		MarkSavedPlaceVisitedUseCase,
        com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase {

	private static final int MAX_ATTEMPTS = 3;

	private java.util.function.BooleanSupplier locationWrites = () -> false;
    private Supplier<com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase> neutralPlaces=()->null;
    public SavedPlaceVisitMutationService withNeutralPlaces(Supplier<com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase> places){this.neutralPlaces=Objects.requireNonNull(places);return this;}
    private java.util.function.BooleanSupplier locationStateReads = () -> true;
    public SavedPlaceVisitMutationService withLocationStateReads(java.util.function.BooleanSupplier reads){this.locationStateReads=Objects.requireNonNull(reads);return this;}
    public SavedPlaceVisitMutationService withLocationWrites(java.util.function.BooleanSupplier writes) {
        this.locationWrites = Objects.requireNonNull(writes); return this;
    }

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private final SavedPlaceVisitStore store;

	private final SavedPlaceVisitTransactionPort transactions;

	private final SavedPlaceVisitIdGenerator ids;
    private Supplier<com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase> activities = () -> null;
    public SavedPlaceVisitMutationService withMyHomeActivities(Supplier<com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase> activities) {
        this.activities = Objects.requireNonNull(activities); return this;
    }

	public SavedPlaceVisitMutationService(
			SavedPlaceVisitStore store,
			SavedPlaceVisitTransactionPort transactions,
			SavedPlaceVisitIdGenerator ids) {
		this.store = Objects.requireNonNull(store, "store");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
		this.ids = Objects.requireNonNull(ids, "ids");
	}

	@Override
	public SavedPlaceVisitMutationResult upsert(UpsertPlan command) {
		Objects.requireNonNull(command, "command");
		SavedPlaceVisitPlan.Version expected = version(command.expectedVersion());
		byte[] keyDigest = SavedPlaceVisitDigests.idempotency(command.idempotencyKey());
		byte[] requestDigest = SavedPlaceVisitDigests.upsertPlan(
				command.ownerId(), command.cardId(), command.plannedForDate(), expected);
		return execute(() -> upsertAttempt(command, expected, keyDigest, requestDigest));
	}

	@Override
	public SavedPlaceVisitMutationResult cancel(CancelPlan command) {
		Objects.requireNonNull(command, "command");
		SavedPlaceVisitPlan.Version expected = version(command.expectedVersion());
		byte[] keyDigest = SavedPlaceVisitDigests.idempotency(command.idempotencyKey());
		byte[] requestDigest = SavedPlaceVisitDigests.cancelPlan(
				command.ownerId(), command.cardId(), expected);
		return execute(() -> cancelAttempt(command, expected, keyDigest, requestDigest));
	}

	@Override
	public SavedPlaceVisitMutationResult markVisited(MarkVisited command) {
		Objects.requireNonNull(command, "command");
		byte[] keyDigest = SavedPlaceVisitDigests.idempotency(command.idempotencyKey());
		byte[] requestDigest = SavedPlaceVisitDigests.markVisited(
				command.ownerId(), command.cardId());
		return execute(() -> markVisitedAttempt(command, keyDigest, requestDigest));
	}

	private SavedPlaceVisitMutationResult upsertAttempt(
			UpsertPlan command,
			SavedPlaceVisitPlan.Version expected,
			byte[] keyDigest,
			byte[] requestDigest) {
        var retained=neutralReplay(command.ownerId(),command.cardId(),keyDigest,command.neutralContract());
        if(retained!=null){var context=retainedContext(retained,command.placeContract());return neutralResult(resolve(retained,neutralDigest(requestDigest,context)),context);}
		var neutral=authorize(command.ownerId(),command.cardId(),command.placeContract(),true);
        requestDigest=neutralDigest(requestDigest,neutral);
        SavedPlaceVisitMutationResult replay = replay(command.ownerId(), keyDigest, requestDigest);
		if (replay != null) {
			return neutralResult(replay,neutral);
		}
		if (!this.store.lockActiveCard(command.ownerId(), command.cardId())) {
			return new SavedPlaceVisitMutationResult.Failed(Reason.NOT_FOUND);
		}

		Instant anchor = this.store.transactionTimestamp();
		MutationRequest request = request(command.ownerId(), command.cardId(), Action.UPSERT_PLAN,
				keyDigest, requestDigest, anchor);
        request=neutralRequest(request,neutral);
		SavedPlaceVisitMutationResult winner = claimOrWinner(request);
		if (winner != null) {
			return neutralResult(winner,neutral);
		}

		Optional<SavedPlaceVisitPlan> active = activePlan(
				this.store.lockScheduledPlan(command.ownerId(), command.cardId()),
				command.ownerId(), command.cardId());
		LocalDate today = anchor.atZone(SEOUL).toLocalDate();
		if (command.plannedForDate().isBefore(today)) {
			throw abort(Reason.PLAN_DATE_INVALID);
		}

		SavedPlaceVisitPlan result;
		if (active.isEmpty()) {
			if (expected != null) {
				throw abort(Reason.PLAN_NOT_SCHEDULED);
			}
			result = SavedPlaceVisitPolicy.create(
					command.ownerId(), command.cardId(), id(Kind.PLAN),
					command.plannedForDate(), today, anchor);
			this.store.insertPlan(result);
		}
		else {
			if (expected == null) {
				throw abort(Reason.PLAN_PRECONDITION_REQUIRED);
			}
			Transition transition = SavedPlaceVisitPolicy.reschedule(
					active.orElseThrow(), expected, command.plannedForDate(), today, anchor);
			result = applied(transition);
			if (((Transition.Applied) transition).changed()
					&& !this.store.updateScheduledPlan(active.orElseThrow(), result)) {
				throw invariant();
			}
		}

		this.store.insertMutationResult(new StoredMutationResult.PlanResult(
				request.requestId(), request.ownerId(), request.cardId(), Action.UPSERT_PLAN,
				result.planId(), result.status(), result.plannedForDate(), result.revision(),
				anchor));
		return neutralResult(planResult(Action.UPSERT_PLAN, result),neutral);
	}

	private SavedPlaceVisitMutationResult cancelAttempt(
			CancelPlan command,
			SavedPlaceVisitPlan.Version expected,
			byte[] keyDigest,
			byte[] requestDigest) {
        var retained=neutralReplay(command.ownerId(),command.cardId(),keyDigest,command.neutralContract());
        if(retained!=null){var context=retainedContext(retained,command.placeContract());return neutralResult(resolve(retained,neutralDigest(requestDigest,context)),context);}
		var neutral=authorize(command.ownerId(),command.cardId(),command.placeContract(),true);
        requestDigest=neutralDigest(requestDigest,neutral);
        SavedPlaceVisitMutationResult replay = replay(command.ownerId(), keyDigest, requestDigest);
		if (replay != null) {
			return neutralResult(replay,neutral);
		}
		if (!this.store.lockActiveCard(command.ownerId(), command.cardId())) {
			return new SavedPlaceVisitMutationResult.Failed(Reason.NOT_FOUND);
		}

		Instant anchor = this.store.transactionTimestamp();
		MutationRequest request = request(command.ownerId(), command.cardId(), Action.CANCEL_PLAN,
				keyDigest, requestDigest, anchor);
        request=neutralRequest(request,neutral);
		SavedPlaceVisitMutationResult winner = claimOrWinner(request);
		if (winner != null) {
			return neutralResult(winner,neutral);
		}
		Optional<SavedPlaceVisitPlan> active = activePlan(
				this.store.lockScheduledPlan(command.ownerId(), command.cardId()),
				command.ownerId(), command.cardId());
		if (expected == null) {
			throw abort(Reason.PLAN_PRECONDITION_REQUIRED);
		}
		if (active.isEmpty()) {
			throw abort(Reason.PLAN_NOT_SCHEDULED);
		}

		Transition transition = SavedPlaceVisitPolicy.cancel(
				active.orElseThrow(), expected, anchor);
		SavedPlaceVisitPlan cancelled = applied(transition);
		if (!this.store.updateScheduledPlan(active.orElseThrow(), cancelled)) {
			throw invariant();
		}
		this.store.insertMutationResult(new StoredMutationResult.PlanResult(
				request.requestId(), request.ownerId(), request.cardId(), Action.CANCEL_PLAN,
				cancelled.planId(), cancelled.status(), cancelled.plannedForDate(),
				cancelled.revision(), anchor));
		return neutralResult(planResult(Action.CANCEL_PLAN, cancelled),neutral);
	}

    /** Every upgraded v1 entry refuses new writes; durable replay is checked first. */
    private SavedPlaceVisitMutationResult markVisitedAttempt(MarkVisited command, byte[] keyDigest, byte[] requestDigest) {
        var retained=neutralReplay(command.ownerId(),command.cardId(),keyDigest,command.neutralContract());
        if(retained!=null){var context=retainedContext(retained,command.placeContract());return neutralResult(resolve(retained,neutralDigest(requestDigest,context)),context);}
        var neutral=authorize(command.ownerId(),command.cardId(),command.placeContract(),true);
        requestDigest=neutralDigest(requestDigest,neutral);
        SavedPlaceVisitMutationResult replay = replay(command.ownerId(), keyDigest, requestDigest);
        return neutral!=null?new SavedPlaceVisitMutationResult.Failed(Reason.LOCATION_REQUIRED):replay != null ? replay : new SavedPlaceVisitMutationResult.Failed(Reason.LOCATION_REQUIRED);
    }

    @Override public com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Result visit(
            com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Command command) {
        Objects.requireNonNull(command);
        var fix = Objects.requireNonNull(command.location());
        byte[] digest = com.pinpop.savedplacecard.domain.MapPlaceVisitDigests.locationVisit(command.ownerId(),command.cardId(),
            fix.latitude(),fix.longitude(),fix.accuracyMeters(),fix.capturedAt());
        byte[] key = SavedPlaceVisitDigests.idempotency(command.idempotencyKey());
        return execute(() -> locationAttempt(command,key,digest),
            com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Failed::new);
    }
    private com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Result locationAttempt(
            com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Command command, byte[] key, byte[] digest) {
        var retained=neutralReplay(command.ownerId(),command.cardId(),key,command.neutralContract());
        if(retained!=null){var context=retainedContext(retained,command.placeContract());return locationReplay(retained,neutralDigest(digest,context),context);}
        var neutral=authorize(command.ownerId(),command.cardId(),command.placeContract(),true);
        digest=neutralDigest(digest,neutral);
        var prior = this.store.findMutation(command.ownerId(),key);
        if (prior.isPresent()) return locationReplay(prior.orElseThrow(),digest,neutral);
        if (!locationWrites.getAsBoolean()) return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Failed(Reason.TEMPORARILY_UNAVAILABLE);
        if (!store.lockOwner(command.ownerId())) return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Failed(Reason.NOT_FOUND);
        // Serialize the whole owner/key namespace, including different card requests.
        prior = store.findMutation(command.ownerId(),key);
        if(prior.isPresent()) return locationReplay(prior.orElseThrow(),digest,neutral);
        var activity = activities.get();
        if(activity!=null) activity.prepareOwner(command.ownerId());
        if(!store.lockActiveCard(command.ownerId(),command.cardId()))
            return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Failed(Reason.NOT_FOUND);
        var scheduled=activePlan(store.lockScheduledPlan(command.ownerId(),command.cardId()),command.ownerId(),command.cardId());
        Instant anchor=store.transactionTimestamp();
        var destination=destination(command.ownerId(),command.cardId(),neutral);
        if(!destination.ready()) throw abort(Reason.DESTINATION_UNAVAILABLE);
        var day=com.pinpop.savedplacecard.domain.visit.LocationVisitPolicy.day(anchor);
        if(store.todayRecorded(command.ownerId(),command.cardId(),destination,day)) throw abort(Reason.ALREADY_RECORDED_TODAY);
        var fix=command.location();
        var rejected=com.pinpop.savedplacecard.domain.visit.LocationVisitPolicy.reject(fix.latitude(),fix.longitude(),fix.accuracyMeters(),
            Instant.parse(fix.capturedAt()),anchor,destination.latitude(),destination.longitude());
        if(rejected!=null) throw abort(Reason.valueOf(rejected.name()));
        MutationRequest request=neutralRequest(request(command.ownerId(),command.cardId(),Action.MARK_VISITED,key,digest,anchor),neutral);
        if(store.claim(request)!=ClaimResult.CLAIMED)
            return locationReplay(store.findMutation(command.ownerId(),key).orElseThrow(SavedPlaceVisitMutationService::invariant),digest,neutral);
        var result=locationResult(commitLocation(command,request,anchor,destination,activity,scheduled));return neutral==null?result:new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Recorded(result.visit(),result.visitDay(),result.nextEligibleAt(),neutral.epoch(),neutral.placeContract());
    }
    private com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Result locationReplay(StoredMutation stored,byte[] digest,com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Access neutral) {
        requireStored(stored);
        if(!stored.request().hasRequestDigest(digest))
            return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Failed(Reason.IDEMPOTENCY_CONFLICT);
        if(!(stored.result() instanceof StoredMutationResult.VisitResult visit)) throw invariant();
        var result=locationResult(visit);return neutral==null?result:new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Recorded(result.visit(),result.visitDay(),result.nextEligibleAt(),neutral.epoch(),neutral.placeContract());
    }
    private static com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Recorded locationResult(StoredMutationResult.VisitResult visit) {
        var day=com.pinpop.savedplacecard.domain.visit.LocationVisitPolicy.day(visit.createdAt());
        return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Recorded(result(visit),day,
            com.pinpop.savedplacecard.domain.visit.LocationVisitPolicy.next(day));
    }
    private StoredMutationResult.VisitResult commitLocation(
            com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Command command, MutationRequest request, Instant anchor,
            SavedPlaceVisitStore.Destination destination, com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase activity,
            Optional<SavedPlaceVisitPlan> active) {
		VisitSummary before = this.store.summarizeVisits(command.ownerId(), command.cardId());
		if (before.count() == SavedPlaceVisitBounds.JS_SAFE_MAX) {
			throw abort(Reason.LIMIT_EXHAUSTED);
		}

		SavedPlaceVisitPlan completed = null;
		if (active.isPresent()) {
			completed = applied(SavedPlaceVisitPolicy.complete(active.orElseThrow(), anchor));
		}
		UUID visitId = id(Kind.VISIT_RECORD);
        UUID provider = activity == null || "NEUTRAL".equals(destination.kind()) ? null : store.firstLifetimeKakaoProvider(command.ownerId(), command.cardId());
        boolean firstNeutral=activity!=null&&"NEUTRAL".equals(destination.kind())&&store.firstLifetimeNeutral(command.ownerId(),destination.placeKey());
		this.store.insertVisitRecord(new SavedPlaceVisitRecord(
				visitId, command.ownerId(), command.cardId(), anchor,
				CompletionMethod.LOCATION, request.requestId(), anchor));
        if(firstNeutral)activity.recordNeutral(new com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.NeutralActivity(command.ownerId(),com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.Kind.VISIT,destination.placeKey(),command.cardId(),anchor,true,true));
        if (provider != null) activity.record(new com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.Activity(
            command.ownerId(), com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.Kind.VISIT, provider, command.cardId(), anchor, true));
		if (completed != null
				&& !this.store.updateScheduledPlan(active.orElseThrow(), completed)) {
			throw invariant();
		}

		VisitSummary after = this.store.summarizeVisits(command.ownerId(), command.cardId());
		Instant expectedLast = before.lastVisitedAt() == null
				|| anchor.isAfter(before.lastVisitedAt()) ? anchor : before.lastVisitedAt();
		if (after.count() != before.count() + 1
				|| !expectedLast.equals(after.lastVisitedAt())) {
			throw invariant();
		}
		StoredMutationResult.VisitResult stored = new StoredMutationResult.VisitResult(
				request.requestId(), request.ownerId(), request.cardId(), Action.MARK_VISITED,
				visitId, after.count(), after.lastVisitedAt(),
				completed == null ? null : completed.planId(),
				completed == null ? null : completed.revision(), anchor);
		this.store.insertDailyClaim(command.ownerId(), command.cardId(), destination,
                com.pinpop.savedplacecard.domain.visit.LocationVisitPolicy.day(anchor), visitId, anchor);
        this.store.insertMutationResult(stored);
		return stored;
	}

    private SavedPlaceVisitMutationResult execute(Supplier<SavedPlaceVisitMutationResult> attempt) {
        return execute(attempt, SavedPlaceVisitMutationResult.Failed::new);
    }
    private <T> T execute(Supplier<T> attempt, java.util.function.Function<Reason,T> failed) {
        for(int number=1;number<=MAX_ATTEMPTS;number++) {
            try { return transactions.mutation(attempt); }
            catch(com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Failure failure){return failed.apply(failure.reason());}
            catch(BusinessAbort rejection) { return failed.apply(rejection.reason()); }
            catch(SavedPlaceVisitTransactionPort.Failure failure) {
                if(failure.disposition()==Disposition.KNOWN_ABORTED_RETRYABLE && number<MAX_ATTEMPTS) continue;
                return failed.apply(failure.disposition()==Disposition.INTERNAL?Reason.INTERNAL:Reason.TEMPORARILY_UNAVAILABLE);
            }
            catch(RuntimeException failure) { return failed.apply(Reason.INTERNAL); }
        }
        throw invariant();
    }
    @Override public com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.StateResult state(
            com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.GetState command) {
        try {
            if(!locationStateReads.getAsBoolean())return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.StateFailed(SavedPlaceVisitStateResult.Reason.TEMPORARILY_UNAVAILABLE);
            return transactions.read(() -> {
                var neutral=authorize(command.ownerId(),command.cardId(),command.placeContract(),false);
                var snapshot=store.readState(command.ownerId(),command.cardId());
                if(snapshot.isEmpty()) return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.NotFound();
                var value=snapshot.orElseThrow();
                var projected=com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitState.project(value.activePlan(),value.visitCount(),value.lastVisitedAt(),value.transactionTime());
                var active=projected.activePlan();
                var old=new com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult.State(
                    com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult.ExecutionStatus.valueOf(projected.executionStatus().name()),
                    projected.visitCount(),projected.lastVisitedAt(),projected.nextPlannedForDate(),active==null?null:
                    new com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult.ActivePlan(active.planId(),active.plannedForDate(),active.revision()));
                var dest=destination(command.ownerId(),command.cardId(),neutral);
                var day=com.pinpop.savedplacecard.domain.visit.LocationVisitPolicy.day(value.transactionTime());
                boolean today=store.todayRecorded(command.ownerId(),command.cardId(),dest,day);
                return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Found(old,day,today,
                    today?com.pinpop.savedplacecard.domain.visit.LocationVisitPolicy.next(day):null,
                    dest.ready()&&!today&&locationWrites.getAsBoolean(),neutral==null?null:neutral.epoch(),neutral==null?null:neutral.placeContract());
            });
        } catch(BusinessAbort denied){return denied.reason()==Reason.NOT_FOUND?new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.NotFound():new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.StateFailed(SavedPlaceVisitStateResult.Reason.valueOf(denied.reason().name()));
        } catch(com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Failure failure){return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.StateFailed(SavedPlaceVisitStateResult.Reason.valueOf(failure.reason().name()));
        } catch(SavedPlaceVisitTransactionPort.Failure failure) {
            return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.StateFailed(
                failure.disposition()==Disposition.INTERNAL?SavedPlaceVisitStateResult.Reason.INTERNAL:SavedPlaceVisitStateResult.Reason.TEMPORARILY_UNAVAILABLE);
        } catch(RuntimeException failure) {
            return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.StateFailed(SavedPlaceVisitStateResult.Reason.INTERNAL);
        }
    }

	private SavedPlaceVisitMutationResult replay(
			UUID ownerId,
			byte[] keyDigest,
			byte[] requestDigest) {
		return this.store.findMutation(ownerId, keyDigest)
				.map(stored -> {
					if (!ownerId.equals(stored.request().ownerId())
							|| !Arrays.equals(keyDigest,
									stored.request().idempotencyDigest())) {
						throw invariant();
					}
					return resolve(stored, requestDigest);
				})
				.orElse(null);
	}

	private SavedPlaceVisitMutationResult claimOrWinner(MutationRequest request) {
		if (this.store.claim(request) == ClaimResult.CLAIMED) {
			return null;
		}
		StoredMutation winner = this.store.findMutation(
				request.ownerId(), request.idempotencyDigest()).orElseThrow(
						SavedPlaceVisitMutationService::invariant);
		return resolve(winner, request.requestDigest());
	}

	private SavedPlaceVisitMutationResult resolve(
			StoredMutation stored,
			byte[] requestDigest) {
        requireStored(stored);
		if (!stored.request().hasRequestDigest(requestDigest)) {
			return new SavedPlaceVisitMutationResult.Failed(Reason.IDEMPOTENCY_CONFLICT);
		}
		if (stored.result() == null) {
			throw invariant();
		}
		if (stored.result() instanceof StoredMutationResult.PlanResult plan) {
			if (stored.request().action() != plan.action()) {
				throw invariant();
			}
			return planResult(plan);
		}
		if (stored.result() instanceof StoredMutationResult.VisitResult visit) {
			return result(visit);
		}
		throw invariant();
	}

    private com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Access authorize(UUID owner,UUID card,String contract,boolean lock){
        boolean negotiated=contract!=null;
        String origin=store.origin(owner,card);
        if(negotiated&&"KAKAO".equals(origin))throw abort(Reason.PLACE_DATA_EPOCH_EXPIRED);
        if(!"NAVER".equals(origin))return null;
        if(!negotiated||lock&&!"neutral-v2".equals(contract))throw abort(Reason.PLACE_CONTRACT_REQUIRED);
        if(lock&&!store.lockNeutralOwner(owner))throw abort(Reason.NOT_FOUND);
        var authority=neutralPlaces.get();if(authority==null)throw abort(Reason.PLACE_CAPABILITY_UNAVAILABLE);return authority.access(owner,card,contract);
    }
    private StoredMutation neutralReplay(UUID owner,UUID card,byte[] key,boolean negotiated){
        String origin=store.origin(owner,card);
        if(negotiated&&"KAKAO".equals(origin))throw abort(Reason.PLACE_DATA_EPOCH_EXPIRED);
        var prior=store.findMutation(owner,key);
        if(!"NAVER".equals(origin)&&(prior.isEmpty()||prior.get().request().dataEpoch()==null))return null;
        if(!negotiated)throw abort(Reason.PLACE_CONTRACT_REQUIRED);
        if(!store.lockNeutralOwner(owner))throw abort(Reason.NOT_FOUND);
        // Re-read after the owner/epoch fence, before inspecting the mutable current observation.
        var retained=store.findMutation(owner,key).orElse(null);
        if(retained==null||retained.request().dataEpoch()==null)return null;
        if(!owner.equals(retained.request().ownerId())||!Arrays.equals(key,retained.request().idempotencyDigest()))throw invariant();
        return retained;
    }
    private static com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Access retainedContext(StoredMutation stored,String contract){return new com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Access(stored.request().dataEpoch(),null,null,null,null,false,contract);}
    private void requireStored(StoredMutation stored){if(stored.request().dataEpoch()!=null){var authority=neutralPlaces.get();if(authority==null)throw abort(Reason.PLACE_CAPABILITY_UNAVAILABLE);authority.requireRetained(stored.request().ownerId(),stored.request().dataEpoch(),stored.request().neutralRightsId());}}
    private MutationRequest neutralRequest(MutationRequest request,com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Access context){if(context==null)return request;var authority=neutralPlaces.get();if(authority==null)throw abort(Reason.PLACE_CAPABILITY_UNAVAILABLE);return new MutationRequest(request.requestId(),request.ownerId(),request.cardId(),request.action(),request.idempotencyDigest(),request.requestDigest(),request.createdAt(),context.epoch(),authority.retain(request.ownerId(),request.cardId(),context.epoch(),request.createdAt()));}
    private SavedPlaceVisitStore.Destination destination(UUID owner,UUID card,com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Access context){if(context==null)return store.destination(owner,card).orElseThrow(SavedPlaceVisitMutationService::invariant);return new SavedPlaceVisitStore.Destination("NEUTRAL",context.rewardGroupId(),null,context.eligible()?context.latitude():null,context.eligible()?context.longitude():null,context.placeId());}
    private static SavedPlaceVisitMutationResult neutralResult(SavedPlaceVisitMutationResult result,com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Access context){return context==null||result instanceof SavedPlaceVisitMutationResult.Failed?result:new SavedPlaceVisitMutationResult.Neutral(context.epoch(),result,context.placeContract());}
    private static byte[] neutralDigest(byte[] digest,com.pinpop.savedplacecard.application.port.in.visit.NeutralVisitAccessUseCase.Access context){if(context==null)return digest;try{return java.security.MessageDigest.getInstance("SHA-256").digest(SavedPlaceVisitDigests.framedBytes(java.util.List.of(("neutral-v2".equals(context.placeContract())?"pinpop.saved-place-visit.neutral.v2":"pinpop.saved-place-visit.neutral.v1"),context.epoch().toString(),java.util.HexFormat.of().formatHex(digest))));}catch(java.security.NoSuchAlgorithmException impossible){throw invariant();}}
	private MutationRequest request(
			UUID ownerId,
			UUID cardId,
			Action action,
			byte[] keyDigest,
			byte[] requestDigest,
			Instant anchor) {
		return new MutationRequest(id(Kind.MUTATION_REQUEST), ownerId, cardId, action,
				keyDigest, requestDigest, anchor);
	}

	private static SavedPlaceVisitMutationResult planResult(
			Action action,
			SavedPlaceVisitPlan plan) {
		if (action == Action.UPSERT_PLAN && plan.status() == Status.SCHEDULED) {
			return new SavedPlaceVisitMutationResult.PlanSaved(
					plan.planId(), plan.plannedForDate(), plan.revision());
		}
		if (action == Action.CANCEL_PLAN && plan.status() == Status.CANCELLED) {
			return new SavedPlaceVisitMutationResult.PlanCancelled(
					plan.planId(), plan.plannedForDate(), plan.revision());
		}
		throw invariant();
	}

	private static SavedPlaceVisitMutationResult planResult(
			StoredMutationResult.PlanResult plan) {
		if (plan.action() == Action.UPSERT_PLAN && plan.status() == Status.SCHEDULED) {
			return new SavedPlaceVisitMutationResult.PlanSaved(
					plan.planId(), plan.plannedForDate(), plan.revision());
		}
		if (plan.action() == Action.CANCEL_PLAN && plan.status() == Status.CANCELLED) {
			return new SavedPlaceVisitMutationResult.PlanCancelled(
					plan.planId(), plan.plannedForDate(), plan.revision());
		}
		throw invariant();
	}

	private static SavedPlaceVisitMutationResult.VisitRecorded result(
			StoredMutationResult.VisitResult visit) {
		return new SavedPlaceVisitMutationResult.VisitRecorded(
				visit.visitId(), visit.visitCount(), visit.lastVisitedAt(),
				visit.completedPlanRevision());
	}

	private static SavedPlaceVisitPlan applied(Transition transition) {
		if (transition instanceof Transition.Applied applied) {
			return applied.plan();
		}
		Transition.Rejected rejected = (Transition.Rejected) transition;
		if (rejected.reason() == SavedPlaceVisitPolicy.Reason.REVISION_CONFLICT) {
			throw abort(Reason.PLAN_REVISION_CONFLICT);
		}
		if (rejected.reason() == SavedPlaceVisitPolicy.Reason.LIMIT_EXHAUSTED) {
			throw abort(Reason.LIMIT_EXHAUSTED);
		}
		throw invariant();
	}

	private static SavedPlaceVisitPlan.Version version(PlanVersion version) {
		return version == null ? null
				: new SavedPlaceVisitPlan.Version(version.planId(), version.revision());
	}

	private static Optional<SavedPlaceVisitPlan> activePlan(
			Optional<SavedPlaceVisitPlan> active,
			UUID ownerId,
			UUID cardId) {
		Objects.requireNonNull(active, "active");
		if (active.isPresent() && (!ownerId.equals(active.orElseThrow().ownerId())
				|| !cardId.equals(active.orElseThrow().cardId())
				|| active.orElseThrow().status() != Status.SCHEDULED)) {
			throw invariant();
		}
		return active;
	}

	private UUID id(Kind kind) {
		return Objects.requireNonNull(this.ids.next(kind), "generated ID");
	}

	private static BusinessAbort abort(Reason reason) {
		return new BusinessAbort(reason);
	}

	private static IllegalStateException invariant() {
		return new IllegalStateException("saved-place visit invariant failed");
	}

	private static final class BusinessAbort extends RuntimeException {

		private final Reason reason;

		private BusinessAbort(Reason reason) {
			super("saved-place visit mutation rejected");
			this.reason = Objects.requireNonNull(reason, "reason");
		}

		private Reason reason() {
			return this.reason;
		}
	}

}
