package com.pinpop.extraction.application.service;

import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AcquireCurrentPublicDocumentServiceTest {
    @Test void mapsAliasDetailAndNewInternalProvenanceWithoutRewritingTheTarget() {
        var target=new NormalizedInstagramUrl("https://www.instagram.com/p/TestCode123/","www.instagram.com",InputRouteKind.POST,"TestCode123");
        var service=new AcquireCurrentPublicDocumentService(command->new PublicDocumentAcquisition.Result(PublicDocumentAcquisition.Outcome.ACCEPTED,PublicDocumentAcquisition.Reason.VERIFIED,new PublicDocumentAcquisition.Observation("synthetic caption",null,Instant.EPOCH),true,1,20,20,5,PublicDocumentAcquisition.Detail.VERIFIED_ROUTE_ALIAS,PublicDocumentAcquisition.Location.DOCUMENT));
        var result=service.acquire(new AcquireCurrentPublicDocumentUseCase.Command(target,Duration.ofSeconds(5),()->false));
        assertThat(result.detail()).isEqualTo(AcquireCurrentPublicDocumentUseCase.Detail.VERIFIED_ROUTE_ALIAS);
        assertThat(result.source().provenance()).isEqualTo(CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V2);
        assertThat(result.source().target()).isEqualTo(target);
        assertThat(result.source().caption().text()).isEqualTo("synthetic caption");
    }
    @Test void rawCaptionUsesItsOwnInternalProvenance() {
        var target=new NormalizedInstagramUrl("https://www.instagram.com/p/TestCode123/","www.instagram.com",InputRouteKind.POST,"TestCode123");
        String text="오츠\r\n☕️ &amp;";
        var service=new AcquireCurrentPublicDocumentService(command->new PublicDocumentAcquisition.Result(
                PublicDocumentAcquisition.Outcome.ACCEPTED,PublicDocumentAcquisition.Reason.VERIFIED,
                new PublicDocumentAcquisition.Observation(text,null,Instant.EPOCH,PublicDocumentAcquisition.CaptionFormat.RAW),
                true,1,40,40,5));
        var source=service.acquire(new AcquireCurrentPublicDocumentUseCase.Command(target,Duration.ofSeconds(5),()->false)).source();
        assertThat(source.provenance()).isEqualTo(CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_RAW_V1);
        assertThat(source.caption().text()).isEqualTo(text);
        assertThat(source.cleanup()).isEqualTo(CurrentPublicSource.CleanupDisposition.NOT_REQUIRED_NO_REMOTE_ARTIFACT);
    }
    @Test void primaryJsonUsesInternalProvenanceAndPreservesTheObservation() {
        var target = new NormalizedInstagramUrl("https://www.instagram.com/reel/TestCode123/",
                "www.instagram.com", InputRouteKind.REEL, "TestCode123");
        var service = new AcquireCurrentPublicDocumentService(command -> new PublicDocumentAcquisition.Result(
                PublicDocumentAcquisition.Outcome.ACCEPTED, PublicDocumentAcquisition.Reason.VERIFIED,
                new PublicDocumentAcquisition.Observation("  오츠 ☕️\r\n", null, Instant.EPOCH,
                        PublicDocumentAcquisition.CaptionFormat.PRIMARY_JSON),
                true, 1, 40, 40, 5, PublicDocumentAcquisition.Detail.VERIFIED_PRIMARY_JSON,
                PublicDocumentAcquisition.Location.DOCUMENT));
        var result = service.acquire(new AcquireCurrentPublicDocumentUseCase.Command(target, Duration.ofSeconds(5), () -> false));
        assertThat(result.detail()).isEqualTo(AcquireCurrentPublicDocumentUseCase.Detail.VERIFIED_PRIMARY_JSON);
        assertThat(result.location()).isEqualTo(AcquireCurrentPublicDocumentUseCase.Location.DOCUMENT);
        assertThat(result.source().provenance()).isEqualTo(CurrentPublicSource.ServerPrimaryJson.SERVER_PRIMARY_JSON_CAPTION_V1);
        assertThat(result.source().target()).isEqualTo(target);
        assertThat(result.source().caption().text()).isEqualTo("  오츠 ☕️\r\n");
        assertThat(result.source().collectedAt()).isEqualTo(Instant.EPOCH);
        assertThat(result.source().method()).isEqualTo(CurrentPublicSource.Method.SERVER_PUBLIC_HTML_V1);
        assertThat(result.source().cleanup()).isEqualTo(CurrentPublicSource.CleanupDisposition.NOT_REQUIRED_NO_REMOTE_ARTIFACT);
        assertThat(result.source().previewUrl()).isNull();
    }
    @Test void legacyOpaqueFailureKeepsUnevaluatedDetailAndNoSource() {
        var target=new NormalizedInstagramUrl("https://www.instagram.com/p/TestCode123/","www.instagram.com",InputRouteKind.POST,"TestCode123");
        var service=new AcquireCurrentPublicDocumentService(command->new PublicDocumentAcquisition.Result(PublicDocumentAcquisition.Outcome.FAILED,PublicDocumentAcquisition.Reason.TRANSPORT,null,true,0,0,0,5));
        var result=service.acquire(new AcquireCurrentPublicDocumentUseCase.Command(target,Duration.ofSeconds(5),()->false));
        assertThat(result.source()).isNull();
        assertThat(result.detail()).isEqualTo(AcquireCurrentPublicDocumentUseCase.Detail.DETAIL_NOT_EVALUATED);
        assertThat(result.location()).isEqualTo(AcquireCurrentPublicDocumentUseCase.Location.NOT_EVALUATED);
    }
}
