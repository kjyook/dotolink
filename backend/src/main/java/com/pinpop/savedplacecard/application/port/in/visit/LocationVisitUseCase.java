package com.pinpop.savedplacecard.application.port.in.visit;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Owner-private successor; raw fixes live only in the current request. */
public interface LocationVisitUseCase {
    Result visit(Command command);
    StateResult state(SavedPlaceVisitCommands.GetState command);
    record Command(UUID ownerId, UUID cardId, UUID idempotencyKey, Fix location,boolean neutralContract,String placeContract) {
        public Command(UUID owner,UUID card,UUID key,Fix fix){this(owner,card,key,fix,false);}
        public Command(UUID owner,UUID card,UUID key,Fix fix,boolean neutral){this(owner,card,key,fix,neutral,neutral?"neutral-v1":null);}
        public Command(UUID owner,UUID card,UUID key,Fix fix,String contract){this(owner,card,key,fix,contract!=null,contract);}
        public Command { if(neutralContract?!("neutral-v1".equals(placeContract)||"neutral-v2".equals(placeContract)):placeContract!=null)throw new IllegalArgumentException("invalid visit contract");}
        @Override public String toString() { return "LocationVisitCommand[redacted]"; }
    }
    record Fix(BigDecimal latitude, BigDecimal longitude, BigDecimal accuracyMeters, String capturedAt) {
        @Override public String toString() { return "LocationFix[redacted]"; }
    }
    sealed interface Result permits Recorded, Failed { }
    record Recorded(SavedPlaceVisitMutationResult.VisitRecorded visit, LocalDate visitDay,
                    Instant nextEligibleAt,UUID dataEpoch,String placeContract) implements Result { public Recorded(SavedPlaceVisitMutationResult.VisitRecorded visit,LocalDate day,Instant next,UUID epoch){this(visit,day,next,epoch,epoch==null?null:"neutral-v1");} public Recorded(SavedPlaceVisitMutationResult.VisitRecorded visit,LocalDate day,Instant next){this(visit,day,next,null);} }
    record Failed(SavedPlaceVisitMutationResult.Reason reason) implements Result { }
    sealed interface StateResult permits Found, StateFailed, NotFound { }
    record Found(SavedPlaceVisitStateResult.State state, LocalDate visitDay, boolean todayRecorded,
                 Instant nextEligibleAt, boolean canRequestLocationVisit,UUID dataEpoch,String placeContract) implements StateResult { public Found(SavedPlaceVisitStateResult.State state,LocalDate day,boolean today,Instant next,boolean can,UUID epoch){this(state,day,today,next,can,epoch,epoch==null?null:"neutral-v1");} public Found(SavedPlaceVisitStateResult.State state,LocalDate day,boolean today,Instant next,boolean can){this(state,day,today,next,can,null);} }
    record StateFailed(SavedPlaceVisitStateResult.Reason reason) implements StateResult { }
    record NotFound() implements StateResult { }
}
