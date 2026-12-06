package com.pinpop.placeimage.application.port.out;
import java.time.Duration;
/** Closed measurement API, never image URLs, object keys, owners or exception text. */
public interface NeutralImageObserver {
    enum Transfer { DOWNLOAD_ENCODE, UPLOAD }
    enum Outcome { READY, EMPTY, FAILED, SKIPPED }
    enum Reason { NONE, CAPACITY, DISABLED, REUSED_OR_BUSY, LOW_RESOLUTION, FAILED, CANCELLED, CAPABILITY_EXPIRED, STALE_TARGET, PERSISTENCE, NO_IMAGE, COLLECTED }
    default void transfer(Transfer transfer,boolean success,Duration elapsed,Long bytes) {}
    default void collection(Outcome outcome,Reason reason,int candidates,int attempted,int stored,int qualityExcluded,int duplicates,Duration elapsed) {}
    static NeutralImageObserver noop(){return new NeutralImageObserver(){};}
    static NeutralImageObserver safe(NeutralImageObserver target){return new NeutralImageObserver(){
        public void transfer(Transfer transfer,boolean success,Duration elapsed,Long bytes){try{target.transfer(transfer,success,elapsed,bytes);}catch(RuntimeException ignored){}}
        public void collection(Outcome outcome,Reason reason,int candidates,int attempted,int stored,int quality,int duplicates,Duration elapsed){try{target.collection(outcome,reason,candidates,attempted,stored,quality,duplicates,elapsed);}catch(RuntimeException ignored){}}
    };}
}
