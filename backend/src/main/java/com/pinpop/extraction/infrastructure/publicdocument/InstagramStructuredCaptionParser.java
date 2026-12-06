package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.infrastructure.publicdocument.InstagramMetadataCaptionParser.Reason;
import com.pinpop.extraction.infrastructure.publicdocument.InstagramMetadataCaptionParser.Rejected;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/** Accepts a caption only from a supported primary media object in the fetched HTML. */
final class InstagramStructuredCaptionParser {
    private static final String WEB_INFO = "xdt_api__v1__media__shortcode__web_info";
    private static final String POLARIS_MEDIA = "xig_polaris_media";
    private static final String POLARIS_TYPE = "XIGPolarisCarouselMedia";
    private static final Pattern ID = Pattern.compile("[0-9]{1,30}(?:_[0-9]{1,30})?");
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._]{1,30}");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64).build())
                    .build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    String parse(List<String> scripts, NormalizedInstagramUrl target, long deadline) throws Rejected {
        return read(scripts, target, deadline, false);
    }

    void checkAgeRestriction(List<String> scripts, NormalizedInstagramUrl target, long deadline) throws Rejected {
        read(scripts, target, deadline, true);
    }

    private String read(List<String> scripts, NormalizedInstagramUrl target, long deadline, boolean gateOnly) throws Rejected {
        var candidates = new Candidates(target, deadline);
        for (String script : scripts) {
            InstagramMetadataCaptionParser.check(deadline);
            JsonNode root;
            try {
                root = JSON.readTree(script);
            } catch (JacksonException invalid) {
                continue;
            }
            InstagramMetadataCaptionParser.check(deadline);
            if (gateOnly) {
                InstagramStructuredPhotoParser.visitPrimary(root, target, false, deadline, candidates::observeGate);
                continue;
            }
            if (root == null || !root.isObject()) continue;
            candidates.readXdt(root);
            JsonNode data = root.path("data");
            candidates.readXdt(data);
            candidates.readPolaris(data);
            readRelayPayloads(root, candidates);
        }
        InstagramMetadataCaptionParser.check(deadline);
        if (gateOnly) {
            if (candidates.ageRestricted)
                throw new Rejected(candidates.conflictingRestriction ? Reason.RESTRICTED : Reason.INSTAGRAM_AGE_RESTRICTED);
            return null;
        }
        if (candidates.invalid || candidates.accepted == null) throw reject();
        return candidates.accepted.caption();
    }

    private static void readRelayPayloads(JsonNode root, Candidates candidates) throws Rejected {
        for (JsonNode scheduled : array(root.path("require"))) {
            candidates.checkDeadline();
            if (!call(scheduled, "ScheduledServerJS", "handle")) continue;
            for (JsonNode box : scheduled.path(3)) {
                candidates.checkDeadline();
                for (JsonNode relay : array(box.path("__bbox").path("require"))) {
                    candidates.checkDeadline();
                    if (!call(relay, "RelayPayload", "next")) continue;
                    for (JsonNode payload : relay.path(3)) {
                        candidates.readPolaris(payload.path("__bbox").path("result").path("data"));
                    }
                }
            }
        }
    }

    private static Iterable<JsonNode> array(JsonNode node) {
        return node.isArray() ? node : List.of();
    }

    private static boolean call(JsonNode node, String module, String method) {
        return node.isArray() && node.size() == 4
                && module.equals(text(node.path(0))) && method.equals(text(node.path(1)))
                && node.path(2).isNull() && node.path(3).isArray();
    }

    private static final class Candidates {
        private final NormalizedInstagramUrl target;
        private final long deadline;
        private Candidate accepted;
        private boolean invalid;

        private boolean ageRestricted;
        private boolean conflictingRestriction;

        private Candidates(NormalizedInstagramUrl target, long deadline) {
            this.target = target;
            this.deadline = deadline;
        }

        private void checkDeadline() throws Rejected {
            InstagramMetadataCaptionParser.check(deadline);
        }

        private void readXdt(JsonNode root) throws Rejected {
            if (root.has("xdt_shortcode_media")) add(root.path("xdt_shortcode_media"), false);
            if (root.has(WEB_INFO)) {
                JsonNode items = root.path(WEB_INFO).path("items");
                if (items.isArray() && items.size() == 1) {
                    add(items.path(0), false);
                } else {
                    invalid = true;
                }
            }
        }

        private void readPolaris(JsonNode data) throws Rejected {
            checkDeadline();
            if (data.has(POLARIS_MEDIA)) add(data.path(POLARIS_MEDIA), true);
        }

        private void observeGate(JsonNode node, boolean polaris) throws Rejected {
            if (target.inputRouteKind() != InputRouteKind.POST) return;
            JsonNode inner = polaris ? node.path("if_not_gated_logged_out") : MissingNode.getInstance();
            try {
                requireShortcode(node, target);
                String outerAuthor = canonicalAuthor(node, target, author(node.path("user")));
                if (inner.isObject()) {
                    if (inner.has("code") || inner.has("shortcode")) requireShortcode(inner, target);
                    String innerAuthor = canonicalAuthor(inner, target, author(inner.path("user")));
                    agree(outerAuthor, innerAuthor);
                }
            } catch (Rejected mismatchedIdentity) {
                return;
            }
            if (unclearOrPrivate(node) || unclearOrPrivate(inner)) conflictingRestriction = true;
            for (JsonNode gate : List.of(node.path("gating_ruling"), inner.path("gating_ruling"))) {
                if (gate.isMissingNode() || gate.isNull()) continue;
                JsonNode type = gate.path("gating_type");
                if (type.isIntegralNumber() && type.canConvertToInt() && type.intValue() == 3
                        && "Age-restricted content".equals(text(gate.path("title")))) ageRestricted = true;
                else conflictingRestriction = true;
            }
        }

        private static boolean unclearOrPrivate(JsonNode node) {
            JsonNode privacy = node.path("user").path("is_private");
            return !privacy.isMissingNode() && (!privacy.isBoolean() || privacy.booleanValue());
        }

        private void add(JsonNode node, boolean polaris) throws Rejected {
            checkDeadline();
            try {
                Candidate candidate = polaris ? polaris(node, target, deadline) : media(node, target, deadline);
                accepted = accepted == null ? candidate : accepted.merge(candidate);
            } catch (Rejected rejected) {
                if (rejected.reason() == Reason.RESTRICTED || rejected.reason() == Reason.DEADLINE) throw rejected;
                invalid = true;
            }
        }
    }

    private record Candidate(String id, String author, int type, String caption) {
        Candidate merge(Candidate other) throws Rejected {
            if (type != other.type || !caption.equals(other.caption)) throw reject();
            return new Candidate(agree(id, other.id), agree(author, other.author), type, caption);
        }
        @Override public String toString() { return "InstagramPrimaryCaption[redacted]"; }
    }

    private static Candidate polaris(JsonNode envelope, NormalizedInstagramUrl target, long deadline) throws Rejected {
        if (target.inputRouteKind() != InputRouteKind.POST
                || !POLARIS_TYPE.equals(text(envelope.path("__typename")))) throw reject();
        requireShortcode(envelope, target);
        String outerId = id(envelope);
        if (outerId == null || !envelope.has("gating_ruling")) throw reject();
        if (!envelope.path("gating_ruling").isNull()) throw new Rejected(Reason.RESTRICTED);

        JsonNode inner = envelope.path("if_not_gated_logged_out");
        if (!POLARIS_TYPE.equals(text(inner.path("__typename"))) || mediaType(inner) != 8
                || !outerId.equals(id(inner))) throw reject();
        String author = author(inner.path("user"));
        if (author == null) throw reject();
        agree(author, author(envelope.path("user")));
        canonicalAuthor(envelope, target, author);
        requirePublic(envelope);
        return media(inner, target, deadline);
    }

    private static Candidate media(JsonNode node, NormalizedInstagramUrl target, long deadline) throws Rejected {
        if (!node.isObject()) throw reject();
        requireShortcode(node, target);
        int type = mediaType(node);
        if (type != 2 && !(target.inputRouteKind() == InputRouteKind.POST && (type == 1 || type == 8))) {
            throw reject();
        }
        String id = id(node);
        String author = canonicalAuthor(node, target, author(node.path("user")));
        requirePublic(node);
        String caption = text(node.path("caption").path("text"));
        if (caption == null) throw reject();
        return new Candidate(id, author, type, InstagramMetadataCaptionParser.validatePrimaryJsonCaption(caption, deadline));
    }

    private static int mediaType(JsonNode node) {
        JsonNode value = node.path("media_type");
        return value.isIntegralNumber() && value.canConvertToInt() ? value.intValue() : 0;
    }

    private static void requireShortcode(JsonNode node, NormalizedInstagramUrl target) throws Rejected {
        String code = code(node, "code");
        String shortcode = code(node, "shortcode");
        String observed = agree(code, shortcode);
        if (!target.shortcode().equals(observed)) throw reject();
    }

    private static String code(JsonNode node, String key) throws Rejected {
        if (!node.has(key)) return null;
        String value = text(node.path(key));
        if (value == null) throw reject();
        return value;
    }

    private static String id(JsonNode node) throws Rejected {
        return agree(idField(node.path("pk")), idField(node.path("id")));
    }

    private static String idField(JsonNode node) throws Rejected {
        if (node.isMissingNode() || node.isNull()) return null;
        String value = node.isIntegralNumber() ? node.asString() : text(node);
        if (value == null) throw reject();
        if (value.startsWith("POLARIS_")) value = value.substring("POLARIS_".length());
        if (!ID.matcher(value).matches()) throw reject();
        int suffix = value.indexOf('_');
        return suffix < 0 ? value : value.substring(0, suffix);
    }

    private static String author(JsonNode user) throws Rejected {
        if (user.isMissingNode()) return null;
        if (!user.isObject()) throw reject();
        String name = code(user, "username");
        if (name == null) return null;
        if (!USERNAME.matcher(name).matches()) throw reject();
        return name.toLowerCase(Locale.ROOT);
    }

    private static String canonicalAuthor(JsonNode node, NormalizedInstagramUrl target, String author) throws Rejected {
        JsonNode field = node.path("seo_canonical_url");
        if (field.isMissingNode() || field.isNull()) return author;
        if (!field.isString()) throw reject();
        return InstagramMetadataCaptionParser.primaryJsonAuthor(field.stringValue(), target, author);
    }

    private static void requirePublic(JsonNode node) throws Rejected {
        if (node.has("gating_ruling") && !node.path("gating_ruling").isNull()) throw new Rejected(Reason.RESTRICTED);
        JsonNode privateAccount = node.path("user").path("is_private");
        if (privateAccount.isMissingNode()) return;
        if (!privateAccount.isBoolean()) throw reject();
        if (privateAccount.booleanValue()) throw new Rejected(Reason.RESTRICTED);
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.stringValue() : null;
    }

    private static String agree(String left, String right) throws Rejected {
        if (left != null && right != null && !left.equals(right)) throw reject();
        return left == null ? right : left;
    }

    private static Rejected reject() {
        return new Rejected(Reason.UNSUPPORTED_METADATA);
    }
}
