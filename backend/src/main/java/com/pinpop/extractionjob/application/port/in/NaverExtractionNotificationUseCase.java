package com.pinpop.extractionjob.application.port.in;
import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.util.UUID;
public interface NaverExtractionNotificationUseCase {
    Scoped<ExtractionNotificationUseCase.Page> list(UUID owner,int limit,String cursor);
    Scoped<ExtractionNotificationUseCase.Summary> summary(UUID owner);
    Scoped<ExtractionNotificationUseCase.Resolution> resolve(UUID owner,String resumeId);
    ExtractionNotificationUseCase.Reason markRead(UUID owner,UUID job,long revision);
    default Scoped<ExtractionNotificationUseCase.Page> list(UUID owner, int limit, String cursor, boolean includeTikTok) {
        return list(owner, limit, cursor);
    }
    default Scoped<ExtractionNotificationUseCase.Summary> summary(UUID owner, boolean includeTikTok) {
        return summary(owner);
    }
    default ExtractionNotificationUseCase.Reason markRead(UUID owner, UUID job, long revision, boolean includeTikTok) {
        return markRead(owner, job, revision);
    }
    default Scoped<ExtractionNotificationUseCase.Page> list(UUID owner, int limit, String cursor, SocialSourceContract contract) {
        return list(owner, limit, cursor, contract.includesTikTok());
    }
    default Scoped<ExtractionNotificationUseCase.Summary> summary(UUID owner, SocialSourceContract contract) {
        return summary(owner, contract.includesTikTok());
    }
    default Scoped<ExtractionNotificationUseCase.Resolution> resolve(UUID owner, String resumeId, SocialSourceContract contract) {
        return resolve(owner, resumeId);
    }
    default ExtractionNotificationUseCase.Reason markRead(UUID owner, UUID job, long revision, SocialSourceContract contract) {
        return markRead(owner, job, revision, contract.includesTikTok());
    }
    record Scoped<T>(UUID dataEpoch,T value) { }
}
