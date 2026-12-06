package com.pinpop.extractionjob.application.port.in;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extractionjob.domain.ExtractionCompletion;
import java.util.UUID;

/** Owner-scoped completion projection. Reading never saves or acknowledges a notification. */
public interface ReadExtractionCompletionUseCase {
    <T> T snapshot(java.util.function.Supplier<T> read);
    final class Changed extends RuntimeException { }
    View read(UUID owner,UUID epoch,UUID job);
    default View read(UUID owner, UUID epoch, UUID job, boolean includeTikTok) { return read(owner, epoch, job); }
    Actionable actionable(UUID owner,UUID epoch);
    default Actionable actionable(UUID owner, UUID epoch, boolean includeTikTok) { return actionable(owner, epoch); }
    default View read(UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        return read(owner, epoch, job, contract.includesTikTok());
    }
    default Actionable actionable(UUID owner, UUID epoch, SocialSourceContract contract) {
        return actionable(owner, epoch, contract.includesTikTok());
    }
    record View(String jobStatus,long jobRevision,ExtractionCompletion completion) {
        public View(String status,ExtractionCompletion completion){this(status,-1,completion);}
        public String pushTarget(){
            if (completion.outcome()==ExtractionCompletion.Outcome.UNAVAILABLE) return "INBOX";
            return completion.outcome()==ExtractionCompletion.Outcome.AUTO_SAVED || "READY".equals(jobStatus)
                || completion.reason()==ExtractionCompletion.Reason.PARTIAL_RESULT ? "APP_ENTRY"
                : "RESULT";
        }
    }
    record Actionable(int count,ExtractionNotificationUseCase.Item highlight,ExtractionCompletion completion) { }
}
