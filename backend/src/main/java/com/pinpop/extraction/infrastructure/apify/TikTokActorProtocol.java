package com.pinpop.extraction.infrastructure.apify;

import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Channel;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.ContentType;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Observation;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Target;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Normalizer;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Route;
import com.pinpop.extraction.infrastructure.publicdocument.TikTokCaptionFields;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

final class TikTokActorProtocol {
    static final String BUILD = "0.0.650";
    static final String CREATE_PATH = "/acts/clockworks~tiktok-scraper/runs";
    static final String DATASET_FIELDS = "id,isSlideshow,text,videoMeta,webVideoUrl,error,errorDescription";

    private TikTokActorProtocol() { }

    static Map<String, Object> input(Target target) {
        var input = new LinkedHashMap<String, Object>();
        input.put("postURLs", List.of(target.normalizedUrl()));
        for (String field : List.of("scrapeRelatedVideos", "scrapeAdditionalAuthorMeta", "shouldDownloadVideos",
                "shouldDownloadCovers", "shouldDownloadSlideshowImages", "shouldDownloadAvatars",
                "shouldDownloadMusicCovers", "aiVideoDescription", "aiVideoSummary")) input.put(field, false);
        input.put("downloadSubtitlesOptions", "NEVER_DOWNLOAD_SUBTITLES");
        input.put("commentsPerPost", 0);
        input.put("topLevelCommentsPerPost", 0);
        input.put("maxRepliesPerComment", 0);
        input.put("proxyCountryCode", "None");
        return input;
    }

    static Observation bind(JsonNode dataset, Target post, Instant observed, Normalizer normalize) {
        if (dataset == null || !dataset.isArray() || dataset.size() != 1) return null;
        var item = dataset.get(0);
        if (!item.isObject() || item.hasNonNull("error") || item.hasNonNull("errorDescription")) return null;
        var id = item.path("id");
        var slideshow = item.path("isSlideshow");
        if (!id.isString() || !post.postId().equals(id.stringValue()) || !slideshow.isBoolean()) return null;
        var type = slideshow.booleanValue() ? ContentType.PHOTO : ContentType.VIDEO;
        if (post.route() == Route.PHOTO && type != ContentType.PHOTO) return null;
        var returnedUrl = item.path("webVideoUrl");
        if (!returnedUrl.isMissingNode() && !returnedUrl.isNull()) {
            var returned = returnedUrl.isString() ? normalize.parse(returnedUrl.stringValue()) : null;
            if (returned == null || !post.postId().equals(returned.postId())) return null;
        }
        String caption = TikTokCaptionFields.caption(item.get("text"));
        if (caption == null) return null;
        return new Observation(post, type, Channel.APIFY, caption, TikTokCaptionFields.preview(item.path("videoMeta").get("coverUrl")), observed);
    }
}
