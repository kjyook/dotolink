package com.pinpop.extraction.application.port.in;

import java.time.Instant;
import java.util.Objects;

/** Request-local verified source, independent of the strict synchronous Apify wire. */
public record CurrentPublicSource(NormalizedInstagramUrl target, Caption caption,
        ResolvedContentType resolvedContentType, String previewUrl, Instant collectedAt, SourceProvenance provenance) {
    public sealed interface SourceProvenance permits ServerHtml, ServerPrimaryJson, ApifyPublicCaption { }
    public enum ServerHtml implements SourceProvenance { SERVER_META_CAPTION_EN_V1, SERVER_META_CAPTION_EN_V2, SERVER_META_CAPTION_RAW_V1 }
    public enum ServerPrimaryJson implements SourceProvenance { SERVER_PRIMARY_JSON_CAPTION_V1 }
    public record ApifyPublicCaption(Provenance acquisition) implements SourceProvenance {
        public ApifyPublicCaption {
            Objects.requireNonNull(acquisition);
            if(!PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION.equals(acquisition.profileVersion())
                    || !acquisition.configuredBuild().equals(acquisition.returnedBuild()))
                throw new IllegalArgumentException("public caption profile/build mismatch");
        }
    }
    public enum Method { SERVER_PUBLIC_HTML_V1, APIFY_PUBLIC_CAPTION_V1 }
    public Method method(){return provenance instanceof ApifyPublicCaption?Method.APIFY_PUBLIC_CAPTION_V1:Method.SERVER_PUBLIC_HTML_V1;}
    public enum CleanupDisposition { NOT_REQUIRED_NO_REMOTE_ARTIFACT, SUCCEEDED }
    public CurrentPublicSource {
        Objects.requireNonNull(target);Objects.requireNonNull(caption);Objects.requireNonNull(resolvedContentType);
        Objects.requireNonNull(collectedAt);Objects.requireNonNull(provenance);
        if(!(InstagramUrlValidation.validate(target.normalizedUrl()) instanceof InstagramUrlValidation.Valid valid)
                || !valid.url().equals(target) || caption.status()!=CaptionStatus.COLLECTED)
            throw new IllegalArgumentException("complete canonical source required");
        if(previewUrl!=null)PreviewContract.requireSourcePreviewUrl(previewUrl,"source preview");
        if(provenance instanceof ApifyPublicCaption apify && !Instant.parse(apify.acquisition().collectedAt()).equals(collectedAt))
            throw new IllegalArgumentException("source observation time mismatch");
    }
    public Coverage coverage(){return Coverage.forCaption(caption);}
    public AccessDecision access(){return AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW;}
    public CleanupDisposition cleanup(){return provenance instanceof ApifyPublicCaption?CleanupDisposition.SUCCEEDED:CleanupDisposition.NOT_REQUIRED_NO_REMOTE_ARTIFACT;}
    public static CurrentPublicSource fromAuthorizedApify(NormalizedInstagramUrl target,CaptionAcquisitionHandoff handoff,DerivedPersistenceAuthorization authorization) {
        if(authorization.decision()!=DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED
                || handoff.cleanup().status()!=CleanupStatus.SUCCEEDED || handoff.acquisition().status()!=AcquisitionStatus.SUCCEEDED
                || handoff.document()==null || !target.normalizedUrl().equals(handoff.document().sourceUrl()))
            throw new IllegalArgumentException("verified current-public Apify handoff required");
        var document=handoff.document();
        return new CurrentPublicSource(target,document.caption(),document.resolvedContentType(),handoff.sourcePreview()==null?null:handoff.sourcePreview().url(),
                Instant.parse(document.provenance().collectedAt()),new ApifyPublicCaption(document.provenance()));
    }
    @Override public String toString(){return "CurrentPublicSource[redacted]";}
}
