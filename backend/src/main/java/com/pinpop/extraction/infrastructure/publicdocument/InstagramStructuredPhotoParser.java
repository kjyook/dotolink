package com.pinpop.extraction.infrastructure.publicdocument;

import static com.pinpop.extraction.infrastructure.publicdocument.InstagramMetadataCaptionParser.Reason.*;

import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.infrastructure.publicdocument.InstagramMetadataCaptionParser.Rejected;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads only structured, identity-bound photo sources in a verified HTML document. */
final class InstagramStructuredPhotoParser {
    private static final Pattern ACCOUNT = Pattern.compile("[A-Za-z0-9._]{1,30}");
    private static final Pattern MEDIA_ID = Pattern.compile("[0-9]{1,30}");
    private static final Set<String> CDN = Set.of("cdninstagram.com", "fbcdn.net");
    private static final Set<String> PRIMARY_MEDIA = Set.of(
            "xdt_api__v1__media__shortcode__web_info", "xdt_shortcode_media");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64).build())
                    .build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    record Photo(int ordinal, String childId, URI url) {
        @Override public String toString() { return "InstagramPhoto[ordinal=" + ordinal + "]"; }
    }

    record Post(String shortcode, String author, String postId, String caption, boolean explicitCaption,
                boolean partial, List<Photo> photos, Map<Integer, String> childIds, int declaredSlots, int observedSlots) {
        Post {
            photos = List.copyOf(photos);
            childIds = Map.copyOf(childIds);
        }

        boolean samePost(Post other) {
            return shortcode.equals(other.shortcode) && author.equals(other.author) && postId.equals(other.postId);
        }

        Post withoutCaption() {
            return new Post(shortcode, author, postId, null, false, partial, photos, childIds, declaredSlots, observedSlots);
        }

        Post withDeclaredSlots(int count) {
            return new Post(shortcode, author, postId, caption, explicitCaption,
                    partial || count > observedSlots, photos, childIds, count, observedSlots);
        }

        @Override public String toString() { return "InstagramPhotoPost[count=" + photos.size() + "]"; }
    }

    Post parse(List<String> scripts, NormalizedInstagramUrl target, long deadline) throws Rejected {
        var matches = new ArrayList<Post>();
        for (String script : scripts) {
            InstagramMetadataCaptionParser.check(deadline);
            try {
                visitPrimary(JSON.readTree(script), target, false, deadline, (media, polaris) -> {
                    if (polaris) matches.add(polarisPost(media, target, deadline));
                    else if (media.has("media_type")) {
                        String code = text(media.path("code")), shortcode = text(media.path("shortcode"));
                        if (code != null && shortcode != null && !code.equals(shortcode))
                            throw new Rejected(TARGET_MISMATCH);
                        matches.add(post(media, target, text(media.path("seo_canonical_url")), deadline));
                    }
                });
            } catch (JacksonException invalid) {
                // An invalid script cannot supply identity or photos.
            }
        }
        if (matches.isEmpty()) throw new Rejected(UNSUPPORTED_METADATA);
        Post first = matches.getFirst();
        Post chosen = first;
        int declaredSlots = 0;
        var idsByOrdinal = new HashMap<Integer, String>();
        var ordinalsById = new HashMap<String, Integer>();
        for (Post other : matches) {
            if (!first.samePost(other)) throw new Rejected(TARGET_MISMATCH);
            declaredSlots = Math.max(declaredSlots, other.declaredSlots());
            for (var child : other.childIds().entrySet()) {
                String knownId = idsByOrdinal.putIfAbsent(child.getKey(), child.getValue());
                Integer knownOrdinal = ordinalsById.putIfAbsent(child.getValue(), child.getKey());
                if (knownId != null && !knownId.equals(child.getValue())
                        || knownOrdinal != null && !knownOrdinal.equals(child.getKey())) throw new Rejected(TARGET_MISMATCH);
            }
            if (other.photos().size() > chosen.photos().size()
                    || other.photos().size() == chosen.photos().size() && chosen.partial() && !other.partial()) {
                chosen = other;
            }
        }
        chosen = chosen.withDeclaredSlots(declaredSlots);
        if (matches.stream().anyMatch(other -> first.explicitCaption() != other.explicitCaption()
                || !Objects.equals(first.caption(), other.caption()))) {
            return chosen.withoutCaption();
        }
        return chosen;
    }

    @FunctionalInterface
    interface PrimaryVisitor {
        void visit(JsonNode media, boolean polaris) throws Rejected;
    }

    static void visitPrimary(JsonNode node, NormalizedInstagramUrl target, boolean primary, long deadline,
                             PrimaryVisitor visitor) throws Rejected {
        InstagramMetadataCaptionParser.check(deadline);
        if (node == null) return;
        if (node.isArray()) {
            for (JsonNode child : node) visitPrimary(child, target, primary, deadline, visitor);
        } else if (node.isObject()) {
            String code = text(node.path("code"));
            String shortcode = text(node.path("shortcode"));
            if (target.shortcode().equals(code) || target.shortcode().equals(shortcode)) {
                String canonical = text(node.path("seo_canonical_url"));
                if (primary || canonical != null && node.has("media_type")) visitor.visit(node, false);
                return; // A child or recommendation of a media object is never a new primary post.
            }
            if (node.has("media_type")) return;
            for (var property : node.properties()) {
                String key = property.getKey().toLowerCase(Locale.ROOT);
                if (key.contains("recommend") || key.contains("suggest") || key.contains("related")
                        || key.equals("feed") || key.contains("__feed__") || key.contains("comment")) continue;
                if (property.getKey().equals("xig_polaris_media")) {
                    visitor.visit(property.getValue(), true);
                    continue;
                }
                visitPrimary(property.getValue(), target, PRIMARY_MEDIA.contains(key) || primary && key.equals("items"),
                        deadline, visitor);
            }
        }
    }

    private Post polarisPost(JsonNode envelope, NormalizedInstagramUrl target, long deadline) throws Rejected {
        if (!envelope.isObject() || !"XIGPolarisCarouselMedia".equals(text(envelope.path("__typename")))
                || !envelope.has("gating_ruling")) throw new Rejected(UNSUPPORTED_METADATA);
        if (!envelope.path("gating_ruling").isNull()) throw new Rejected(RESTRICTED);
        var media = envelope.path("if_not_gated_logged_out");
        if (!media.isObject() || !"XIGPolarisCarouselMedia".equals(text(media.path("__typename")))
                || number(media.path("media_type")) != 8) throw new Rejected(UNSUPPORTED_METADATA);
        for (var node : List.of(envelope, media)) {
            if (!target.shortcode().equals(text(node.path("code")))
                    || node.hasNonNull("shortcode") && !target.shortcode().equals(text(node.path("shortcode"))))
                throw new Rejected(TARGET_MISMATCH);
        }
        String outerId = id(envelope);
        if (outerId == null || !outerId.equals(id(media))) throw new Rejected(TARGET_MISMATCH);
        // Only this directly validated child is primary; other envelope fields never supply photos.
        Post post = post(media, target, polarisCanonical(media), deadline);
        String canonical = polarisCanonical(envelope);
        if (canonical != null && InstagramMetadataCaptionParser.identity(canonical, target, post.author()))
            throw new Rejected(TARGET_MISMATCH);
        return post;
    }

    private static String polarisCanonical(JsonNode node) throws Rejected {
        var field = node.path("seo_canonical_url");
        String canonical = text(field);
        if (canonical == null && !field.isMissingNode() && !field.isNull()) throw new Rejected(TARGET_MISMATCH);
        return canonical;
    }

    private Post post(JsonNode node, NormalizedInstagramUrl target, String canonical, long deadline) throws Rejected {
        JsonNode user = node.path("user");
        String author = text(user.path("username"));
        String postId = id(node);
        if (author == null || !ACCOUNT.matcher(author).matches() || postId == null) throw new Rejected(TARGET_MISMATCH);
        if (user.path("is_private").asBoolean(false)) throw new Rejected(RESTRICTED);
        author = author.toLowerCase(Locale.ROOT);
        if (canonical != null && InstagramMetadataCaptionParser.identity(canonical, target, author))
            throw new Rejected(TARGET_MISMATCH);

        JsonNode field = node.path("caption");
        String caption = field.isNull() ? "" : text(field.path("text"));
        boolean explicit = caption != null;
        if (explicit) {
            String tail = caption.stripTrailing();
            if (caption.getBytes(StandardCharsets.UTF_8).length > PreviewContract.CAPTION_MAX_BYTES
                    || tail.endsWith("…") || tail.endsWith("...") || caption.indexOf(0) >= 0) {
                explicit = false;
                caption = null;
            } else if (PreviewContract.trimContractWhitespace(caption).isEmpty()) {
                caption = "";
            }
        }

        var photos = new ArrayList<Photo>();
        var childIds = new HashMap<Integer, String>();
        boolean partial;
        int declared, observed;
        int type = number(node.path("media_type"));
        if (type == 1) {
            declared = observed = 1;
            childIds.put(1, postId);
            addPhoto(photos, node, 1, postId);
            partial = photos.isEmpty();
        } else if (type == 8) {
            JsonNode carousel = node.path("carousel_media");
            declared = number(node.path("carousel_media_count"));
            observed = carousel.isArray() ? carousel.size() : 0;
            if (!carousel.isArray()) {
                partial = true;
            } else {
                if (declared > 0 && carousel.size() > declared) throw new Rejected(TARGET_MISMATCH);
                partial = carousel.isEmpty() || declared > carousel.size();
                var seen = new HashSet<String>();
                int ordinal = 0;
                for (JsonNode child : carousel) {
                    InstagramMetadataCaptionParser.check(deadline);
                    ordinal++;
                    String childId = id(child);
                    if (childId == null) {
                        partial = true;
                        continue;
                    }
                    if (childId.equals(postId) || !seen.add(childId)) throw new Rejected(TARGET_MISMATCH);
                    childIds.put(ordinal, childId);
                    int childType = number(child.path("media_type"));
                    if (childType == 1) {
                        partial |= !addPhoto(photos, child, ordinal, childId);
                    } else if (childType != 2) {
                        partial = true;
                    }
                }
            }
        } else {
            throw new Rejected(UNSUPPORTED_METADATA);
        }
        return new Post(target.shortcode(), author, postId, caption, explicit, partial, photos, childIds, declared, observed);
    }

    private static boolean addPhoto(List<Photo> photos, JsonNode node, int ordinal, String id) {
        URI best = null;
        long bestArea = -1;
        for (JsonNode candidate : node.path("image_versions2").path("candidates")) {
            String url = text(candidate.path("url"));
            if (url == null) continue;
            URI uri;
            try {
                uri = URI.create(url);
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            if (!validCdn(uri)) continue;
            long area = (long) number(candidate.path("width")) * number(candidate.path("height"));
            if (area > bestArea) {
                best = uri;
                bestArea = area;
            }
        }
        if (best == null) return false;
        photos.add(new Photo(ordinal, id, best));
        return true;
    }

    static boolean validCdn(URI uri) {
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null || uri.getPort() != -1 && uri.getPort() != 443
                || uri.toASCIIString().length() > 4096 || uri.getRawPath() == null || uri.getRawPath().isEmpty()) return false;
        String domain = host.toLowerCase(Locale.ROOT);
        return CDN.stream().anyMatch(allowed -> domain.equals(allowed) || domain.endsWith("." + allowed));
    }

    private static String id(JsonNode node) throws Rejected {
        JsonNode pkNode = node.path("pk");
        JsonNode idNode = node.path("id");
        String pk = identifier(pkNode);
        String id = identifier(idNode);
        if (pk == null && !pkNode.isMissingNode() && !pkNode.isNull()
                || id == null && !idNode.isMissingNode() && !idNode.isNull()
                || pk != null && id != null && !pk.equals(id)) throw new Rejected(TARGET_MISMATCH);
        return pk == null ? id : pk;
    }

    private static String identifier(JsonNode field) {
        String value = field.isIntegralNumber() ? field.asString() : text(field);
        if (value == null) return null;
        if (value.startsWith("POLARIS_")) value = value.substring(8);
        if (value.matches("[0-9]{1,30}_[0-9]{1,30}")) value = value.substring(0, value.indexOf('_'));
        return MEDIA_ID.matcher(value).matches() ? value : null;
    }

    private static int number(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() > 0 ? node.intValue() : 0;
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.stringValue() : null;
    }
}
