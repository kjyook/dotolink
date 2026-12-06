package com.pinpop.extractionjob.application.port.out;

import java.util.List;
import java.util.UUID;

/** Runtime bridge supplies the current epoch/profile rights; database adapters depend only on this port. */
public interface NaverResultAuthority {
    final class Unavailable extends RuntimeException {
        public Unavailable() { super("Naver stored rights unavailable"); }
    }
    UUID currentEpoch(UUID owner,boolean producer);
    default void requireMetadata(UUID owner,UUID epoch){throw new IllegalStateException("Naver metadata authority unavailable");}
    void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer);
    static NaverResultAuthority unavailable(){return new NaverResultAuthority(){
        public UUID currentEpoch(UUID owner,boolean producer){throw new IllegalStateException("Naver authority unavailable");}
        public void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer){throw new IllegalStateException("Naver authority unavailable");}
    };}
}
