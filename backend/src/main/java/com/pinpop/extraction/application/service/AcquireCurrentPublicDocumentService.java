package com.pinpop.extraction.application.service;

import com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase;
import com.pinpop.extraction.application.port.in.CurrentPublicSource;
import com.pinpop.extraction.application.port.in.Caption;
import com.pinpop.extraction.application.port.in.CaptionStatus;
import com.pinpop.extraction.application.port.in.ResolvedContentType;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

public final class AcquireCurrentPublicDocumentService implements AcquireCurrentPublicDocumentUseCase {
    private final PublicDocumentAcquisition acquisition;
    public AcquireCurrentPublicDocumentService(PublicDocumentAcquisition acquisition){this.acquisition=Objects.requireNonNull(acquisition);}
    @Override public Result acquire(Command command){
        var target=command.target();
        var outbound=new com.pinpop.extraction.application.port.out.NormalizedInstagramUrl(target.normalizedUrl(),target.host(),com.pinpop.extraction.application.port.out.InputRouteKind.valueOf(target.inputRouteKind().name()),target.shortcode());
        var result=acquisition.acquire(new PublicDocumentAcquisition.Command(outbound,command.budget(),command.cancelled()::isCancelled));
        CurrentPublicSource source=null;
        if(result.observation()!=null){
            var observation=result.observation();String caption=observation.caption();
            CurrentPublicSource.SourceProvenance provenance = switch (observation.format()) {
                case ENGLISH_WRAPPER -> CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V2;
                case RAW -> CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_RAW_V1;
                case PRIMARY_JSON -> CurrentPublicSource.ServerPrimaryJson.SERVER_PRIMARY_JSON_CAPTION_V1;
            };
            source=new CurrentPublicSource(target,new Caption(caption,CaptionStatus.COLLECTED,null,caption.getBytes(StandardCharsets.UTF_8).length),
                    ResolvedContentType.UNKNOWN,observation.previewUrl(),observation.collectedAt(),provenance);
        }
        return new Result(Outcome.valueOf(result.outcome().name()),Reason.valueOf(result.reason().name()),source,result.taskTerminated(),result.physicalGets(),result.wireBytes(),result.decodedBytes(),result.durationNanos(),Detail.valueOf(result.detail().name()),Location.valueOf(result.location().name()));
    }
}
