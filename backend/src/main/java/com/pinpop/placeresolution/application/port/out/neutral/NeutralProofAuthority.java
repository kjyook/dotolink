package com.pinpop.placeresolution.application.port.out.neutral;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Current committed selection binding and source-result authority; never an upstream search. */
public interface NeutralProofAuthority {
    Optional<String> committedSelectionDigest(UUID owner,UUID epoch,String kind,UUID contextId,long revision,String candidateId,long deadlineNanos);
    Source source(UUID owner,UUID epoch,UUID job,long revision,long deadlineNanos);
    @FunctionalInterface interface SourceReader { Source read(UUID owner,UUID epoch,UUID job,long revision,long deadlineNanos); }
    record Source(String url,String resultDigest,Instant expiresAt,List<Entry> entries) {
        public Source{entries=List.copyOf(entries);}
        @Override public String toString(){return "NeutralSourceAuthority[redacted]";}
    }
    record Entry(String id,String name,String branchHint,String address,String region,String contextHint,boolean ocr) {
        public Entry(String id,String name,String branchHint,String address,String region,String contextHint) {
            this(id,name,branchHint,address,region,contextHint,false);
        }
        @Override public String toString(){return "NeutralSourceEntry[redacted]";}
    }
}
