package com.pinpop.extractionjob.application.service;

import com.pinpop.extractionjob.application.port.in.NaverExtractionJobUseCase;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import java.util.UUID;

/** Dedicated profile adapter preserves all existing admission, replay, quotas and owner locks. */
public final class NaverExtractionJobService implements NaverExtractionJobUseCase {
    private final ExtractionJobService jobs;
    public NaverExtractionJobService(ExtractionJobService jobs){this.jobs=jobs;}
    public Result create(CreateCommand c){return c.resultProfile()!=ExtractionResultProfile.NAVER_V1?new Rejected(Reason.REQUEST_INVALID):guard(()->jobs.create(c));}
    public Result retry(RetryCommand c){return c.resultProfile()!=ExtractionResultProfile.NAVER_V1?new Rejected(Reason.REQUEST_INVALID):guard(()->jobs.retry(c));}
    public Result createFromExtension(ExtensionCreateCommand c){return c.resultProfile()!=ExtractionResultProfile.NAVER_V1?new Rejected(Reason.REQUEST_INVALID):guard(()->jobs.createFromExtension(c));}
    public Result get(UUID owner,UUID job){return guard(()->jobs.get(owner,job));}
    public Result getProgress(UUID owner,UUID job){return guard(()->jobs.getProgress(owner,job));}
    public ListResult list(UUID owner,int limit,String cursor){try{return jobs.list(owner,limit,cursor);}catch(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable unavailable){return ListResult.failed(Reason.PLACE_CAPABILITY_UNAVAILABLE);}catch(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected rejected){return ListResult.failed(reason(rejected));}}
    public Result dismiss(UUID owner,UUID job){return guard(()->jobs.dismiss(owner,job));}
    @Override public Result get(UUID owner, UUID job, boolean includeTikTok) {
        return guard(() -> jobs.get(owner, job, includeTikTok));
    }
    @Override public Result getProgress(UUID owner, UUID job, boolean includeTikTok) {
        return guard(() -> jobs.getProgress(owner, job, includeTikTok));
    }
    @Override public ListResult list(UUID owner, int limit, String cursor, boolean includeTikTok) {
        try {
            return jobs.list(owner, limit, cursor, includeTikTok);
        } catch (com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable unavailable) {
            return ListResult.failed(Reason.PLACE_CAPABILITY_UNAVAILABLE);
        } catch (com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected rejected) {
            return ListResult.failed(reason(rejected));
        }
    }
    @Override public Result dismiss(UUID owner, UUID job, boolean includeTikTok) {
        return guard(() -> jobs.dismiss(owner, job, includeTikTok));
    }
    private static Result guard(java.util.function.Supplier<Result> action){try{return action.get();}catch(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable unavailable){return new Rejected(Reason.PLACE_CAPABILITY_UNAVAILABLE);}catch(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected rejected){return new Rejected(reason(rejected));}}
    private static Reason reason(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected rejected){return rejected.code()==com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Reason.PLACE_DATA_EPOCH_EXPIRED:Reason.PLACE_CAPABILITY_UNAVAILABLE;}
}
