package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Channel;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.ContentType;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Observation;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Status;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Target;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Route;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads caption and photo metadata from the same identity-bound public detail. */
final class TikTokStructuredCaptionParser {
    private static final String SCRIPT_ID = "__UNIVERSAL_DATA_FOR_REHYDRATION__";
    private static final Set<String> RAW = Set.of("script", "style", "title", "textarea", "noscript", "iframe", "xmp");
    private static final int BODY_LIMIT = 2 * 1024 * 1024;
    private static final Pattern SLIDE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64)
                            .maxDocumentLength(BODY_LIMIT).maxStringLength(BODY_LIMIT).build())
                    .build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    record Parsed(Status status, Observation observation, ContentType verifiedContentType) { }

    Parsed parse(String html, Target post, Instant observedAt, long deadline) {
        if (html == null || html.length() > BODY_LIMIT || html.getBytes(StandardCharsets.UTF_8).length > BODY_LIMIT)
            return rejected(Status.ACCESS_UNCONFIRMED);
        try {
            String script = detailScript(html, deadline);
            if (script == null) return rejected(Status.ACCESS_UNCONFIRMED);
            var detail = JSON.readTree(script).path("__DEFAULT_SCOPE__").path("webapp.video-detail");
            InstagramMetadataCaptionParser.check(deadline);
            return parseDetail(detail, post, observedAt, deadline);
        } catch (InstagramMetadataCaptionParser.Rejected invalid) {
            return rejected(invalid.reason() == InstagramMetadataCaptionParser.Reason.DEADLINE
                    ? Status.DEADLINE : Status.ACCESS_UNCONFIRMED);
        } catch (JacksonException invalid) {
            return rejected(Status.ACCESS_UNCONFIRMED);
        }
    }

    private static Parsed parseDetail(JsonNode detail, Target post, Instant observedAt, long deadline)
            throws InstagramMetadataCaptionParser.Rejected {
        var code = detail.path("statusCode");
        if (!detail.isObject() || !code.isIntegralNumber()) return rejected(Status.ACCESS_UNCONFIRMED);
        if (!code.bigIntegerValue().equals(java.math.BigInteger.ZERO)) return rejected(Status.RESTRICTED);
        var item = detail.path("itemInfo").path("itemStruct");
        var id = item.path("id");
        if (!id.isString()) return rejected(Status.ACCESS_UNCONFIRMED);
        if (!post.postId().equals(id.stringValue())) return rejected(Status.WRONG_TARGET);

        var imagePost = item.path("imagePost");
        var video = item.path("video");
        ContentType type;
        if (imagePost.isObject()) type = ContentType.PHOTO;
        else if (imagePost.isMissingNode() && video.isObject()) type = ContentType.VIDEO;
        else return rejected(Status.INCOMPLETE);
        if (post.route() == Route.PHOTO && type != ContentType.PHOTO) return rejected(Status.WRONG_TARGET);

        String caption = TikTokCaptionFields.caption(item.get("desc"));
        var truncated = item.path("descTruncated");
        if (caption == null || !truncated.isMissingNode() && (!truncated.isBoolean() || truncated.booleanValue()))
            return new Parsed(Status.INCOMPLETE, null, type);
        String preview = type == ContentType.PHOTO
                ? firstPreview(imagePost.path("cover").path("imageURL").path("urlList"))
                : TikTokCaptionFields.preview(video.get("cover"));
        var slides = type == ContentType.PHOTO
                ? carouselSlides(imagePost.path("images"), post.postId(), deadline) : List.<URI>of();
        return new Parsed(Status.ACQUIRED,
                new Observation(post, type, Channel.DIRECT, caption, preview, observedAt, slides), type);
    }

    private static List<URI> carouselSlides(JsonNode images, String postId, long deadline)
            throws InstagramMetadataCaptionParser.Rejected {
        if (!images.isArray() || images.size() < 2) return List.of();
        var slides = new ArrayList<URI>();
        var ids = new HashSet<String>();
        var resources = new HashSet<String>();
        for (var slide : images) {
            InstagramMetadataCaptionParser.check(deadline);
            var declaredPost = slide.path("postId");
            if (!declaredPost.isMissingNode() && (!declaredPost.isString() || !postId.equals(declaredPost.stringValue())))
                return List.of();
            var id = slide.path("id");
            var imageId = slide.path("imageId");
            if (!validSlideId(id) || !validSlideId(imageId)
                    || !id.isMissingNode() && !imageId.isMissingNode() && !id.equals(imageId)) return List.of();
            var declaredId = id.isMissingNode() ? imageId : id;
            if (!declaredId.isMissingNode() && !ids.add(declaredId.stringValue())) return List.of();

            String candidate = firstPreview(slide.path("imageURL").path("urlList"));
            if (candidate == null) return List.of();
            var uri = URI.create(candidate);
            String path = uri.normalize().getRawPath();
            // Signatures can differ for the same resource and are retained only on the original request URI.
            if (path.length() <= 1 || !resources.add(uri.getHost() + path)) return List.of();
            slides.add(uri);
        }
        return slides;
    }

    private static boolean validSlideId(JsonNode id) {
        return id.isMissingNode() || id.isString() && SLIDE_ID.matcher(id.stringValue()).matches();
    }

    private static String detailScript(String html, long deadline) throws InstagramMetadataCaptionParser.Rejected {
        var scanner = new InstagramMetadataCaptionParser.Scanner(html, deadline);
        String payload = null;
        int templates = 0;
        boolean closed = false;
        while (!scanner.end()) {
            InstagramMetadataCaptionParser.check(deadline);
            String text = scanner.text();
            if (closed && !text.isBlank()) return null;
            if (scanner.end()) break;
            if (scanner.commentOrDoctype()) continue;
            if (closed) return null;
            var tag = scanner.tag(false, true);
            if (tag.name().equals("template")) templates = Math.max(0, templates + (tag.closing() ? -1 : 1));
            if (tag.closing()) {
                if (templates == 0 && tag.name().equals("html")) closed = true;
                continue;
            }
            if (!RAW.contains(tag.name())) continue;
            if (tag.selfClosing()) return null;
            String body = scanner.raw(tag.name());
            if (templates != 0 || !tag.name().equals("script") || !SCRIPT_ID.equals(tag.attributes().get("id"))) continue;
            if (payload != null || tag.attributes().containsKey("src")
                    || !"application/json".equalsIgnoreCase(tag.attributes().get("type"))) return null;
            payload = body;
        }
        return closed ? payload : null;
    }

    private static String firstPreview(JsonNode urls) {
        if (!urls.isArray()) return null;
        for (JsonNode url : urls) {
            String candidate = TikTokCaptionFields.preview(url);
            if (candidate != null) return candidate;
        }
        return null;
    }

    private static Parsed rejected(Status status) {
        return new Parsed(status, null, null);
    }
}
