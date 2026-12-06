package com.pinpop.extraction.infrastructure.youtube;

import com.pinpop.extraction.application.port.out.YoutubeAskExchange;
import com.pinpop.extraction.infrastructure.apify.ApifyProtocolException;
import com.pinpop.extraction.infrastructure.apify.JdkApifyHttpTransport;
import com.pinpop.extraction.infrastructure.apify.ResponseTooLargeException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class YoutubeAskHttpExchange implements YoutubeAskExchange {
    static final int RESPONSE_LIMIT = 2 * 1024 * 1024;
    static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64)
                    .maxDocumentLength(RESPONSE_LIMIT).build())
            .build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private static final String YOUTUBE = "https://www.youtube.com";
    private static final URI METADATA = URI.create("https://www.googleapis.com");
    private static final Set<String> PANELS = Set.of("PAyouchat", "engagement-panel-youchat");
    private static final Set<String> SESSION_HEADERS = Set.of("x-youtube-client-name",
            "x-youtube-client-version", "x-goog-authuser", "x-goog-visitor-id",
            "x-goog-pageid", "x-youtube-bootstrap-logged-in", "user-agent", "accept-language");
    private static final String PROMPT = """
            이 영상에서 방문하거나 상호가 명확히 언급된 음식점·카페·빵집을 찾아줘.
            장소 없는 경우 {"places":[]}를 반환해줘. JSON 객체 하나만 작성해줘.
            각 places 항목은 name, branch_hint, region, address_hint, keywords, summary, visit_type을 사용해줘.
            상호와 지점명은 원문대로 쓰고 해당 장소에 직접 언급된 단서만 채워줘.
            모르는 지역, 주소, 지점명과 소개는 null, 없는 키워드는 []로 써줘.
            visit_type은 CURRENT, PAST_MENTION, UNSPECIFIED 중 하나로 쓰고 중복 없이 최대 20곳만 알려줘.
            """;

    private final URI metadataOrigin;
    private final URI askOrigin;
    private final JdkApifyHttpTransport transport;
    private final String apiKey;
    private final Session session;
    private final Clock clock;

    public YoutubeAskHttpExchange(HttpClient client, String apiKey, Session session, Clock clock) {
        this(client, METADATA, URI.create(YOUTUBE), apiKey, session, clock);
    }

    // Loopback only for the integration fixture. Production origins above are constants.
    YoutubeAskHttpExchange(HttpClient client, URI metadataOrigin, URI askOrigin,
                           String apiKey, Session session, Clock clock) {
        if (client.followRedirects() != HttpClient.Redirect.NEVER
                || client.cookieHandler().isPresent() || client.authenticator().isPresent()) {
            throw new IllegalArgumentException("YouTube HTTP client must use explicit credentials and no redirects");
        }
        this.metadataOrigin = metadataOrigin;
        this.askOrigin = askOrigin;
        this.transport = new JdkApifyHttpTransport(client);
        if (apiKey == null || apiKey.isBlank() || !isHeaderValue(apiKey)) {
            throw new IllegalArgumentException("Invalid YouTube metadata credential");
        }
        this.apiKey = apiKey;
        this.session = Objects.requireNonNull(session);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public Reply checkPublicVideo(String videoId, Duration remaining) {
        URI uri = metadataOrigin.resolve("/youtube/v3/videos?part=status,snippet,contentDetails&id=" + videoId);
        return send(HttpRequest.newBuilder(uri).timeout(remaining).header("X-Goog-Api-Key", apiKey).GET().build(),
                false, data -> publicVideo(videoId, data));
    }

    private static Reply publicVideo(String videoId, JsonNode data) {
        JsonNode items = data.path("items");
        if (!items.isArray() || items.size() > 1) return failed(Outcome.UNAVAILABLE);
        if (items.isEmpty()) return failed(Outcome.UNSUPPORTED);
        JsonNode video = items.get(0);
        if (!videoId.equals(video.path("id").asText())) return failed(Outcome.UNAVAILABLE);

        String privacy = video.path("status").path("privacyStatus").asText();
        if (privacy.equals("unlisted") || privacy.equals("private")) return failed(Outcome.UNSUPPORTED);
        if (!privacy.equals("public")) return failed(Outcome.UNAVAILABLE);
        String live = video.path("snippet").path("liveBroadcastContent").asText();
        JsonNode details = video.path("contentDetails");
        if (live.equals("live") || live.equals("upcoming")
                || details.path("contentRating").path("ytRating").asText().equals("ytAgeRestricted")) {
            return failed(Outcome.UNSUPPORTED);
        }
        if (!live.equals("none") || !details.isObject()) return failed(Outcome.UNAVAILABLE);

        JsonNode restriction = details.path("regionRestriction");
        JsonNode allowed = restriction.path("allowed");
        JsonNode blocked = restriction.path("blocked");
        if (restriction.isObject() && (!allowed.isMissingNode() && !allowed.isArray()
                || !blocked.isMissingNode() && !blocked.isArray())) return failed(Outcome.UNAVAILABLE);
        if (allowed.isArray() && !hasRegion(allowed) || blocked.isArray() && hasRegion(blocked)) {
            return failed(Outcome.UNSUPPORTED);
        }
        return new Reply(Outcome.OK, null);
    }

    private static boolean hasRegion(JsonNode regions) {
        for (JsonNode region : regions) {
            if ("KR".equals(region.asText())) return true;
        }
        return false;
    }

    @Override
    public Reply bootstrap(String videoId, Duration remaining) {
        ObjectNode body = JSON.createObjectNode().put("videoId", videoId);
        return send(askRequest("/youtubei/v1/next", body, videoId, remaining), false,
                data -> continuation(videoId, data));
    }

    private static Reply continuation(String videoId, JsonNode data) {
        String actualId = data.path("currentVideoEndpoint").path("watchEndpoint").path("videoId").asText();
        if (!videoId.equals(actualId)) return failed(Outcome.UNAVAILABLE);
        JsonNode login = data.path("responseContext").path("mainAppWebResponseContext").path("loggedOut");
        if (!login.isBoolean()) return failed(Outcome.UNAVAILABLE);
        String playability = data.path("playabilityStatus").path("status").asText();
        if (Set.of("UNPLAYABLE", "LOGIN_REQUIRED", "AGE_CHECK_REQUIRED", "ERROR").contains(playability)) {
            return failed(Outcome.UNSUPPORTED);
        }
        if (!playability.isEmpty() && !playability.equals("OK")) return failed(Outcome.UNAVAILABLE);
        JsonNode panels = data.path("engagementPanels");
        if (!panels.isArray()) return failed(Outcome.UNAVAILABLE);
        JsonNode match = null;
        for (JsonNode item : panels) {
            JsonNode panel = item.path("engagementPanelSectionListRenderer");
            if (!panel.isObject()) return failed(Outcome.UNAVAILABLE);
            if (PANELS.contains(panel.path("panelIdentifier").asText())
                    || PANELS.contains(panel.path("targetId").asText())) {
                if (match != null) return failed(Outcome.UNAVAILABLE);
                match = panel;
            }
        }
        if (match == null) return failed(Outcome.UNSUPPORTED);
        List<JsonNode> commands = findNamed(match, "sendUserQueryCommand");
        if (commands.size() != 1) return failed(Outcome.UNAVAILABLE);
        JsonNode continuation = commands.getFirst().path("innertubeCommand").path("continuationCommand");
        JsonNode token = continuation.path("token");
        return "CONTINUATION_REQUEST_TYPE_GET_PANEL".equals(continuation.path("request").asText())
                && token.isString() && !token.asText().isBlank()
                ? new Reply(Outcome.OK, token.asText()) : failed(Outcome.UNAVAILABLE);
    }

    @Override
    public Reply ask(String videoId, String continuation, Duration remaining) {
        ObjectNode body = JSON.createObjectNode().put("continuation", continuation);
        body.putObject("formData").putObject("inputComposerFormData")
                .put("clientMessageId", "youchat-" + UUID.randomUUID())
                .put("playerOffsetMs", "0").put("userInputText", PROMPT);
        return send(askRequest("/youtubei/v1/get_panel", body, videoId, remaining), true,
                YoutubeAskHttpExchange::answer);
    }

    private static Reply answer(JsonNode data) {
        JsonNode mutation = data.path("onResponseReceivedCommand").path("listMutationCommand");
        if (!mutation.isObject()) return failed(Outcome.UNAVAILABLE);
        List<JsonNode> messages = findNamed(mutation, "youChatItemViewModel");
        if (messages.size() != 1 || !findNamed(mutation, "continuationCommand").isEmpty()
                || hasUnfinishedNode(mutation)) return failed(Outcome.INCOMPLETE);

        JsonNode message = messages.getFirst();
        JsonNode text = message.path("text").path("content");
        if (!text.isString() || text.asText().isBlank() || message.path("isUserMessage").asBoolean(false)) {
            return failed(Outcome.INCOMPLETE);
        }
        return new Reply(Outcome.OK, text.asText());
    }

    private HttpRequest askRequest(String path, ObjectNode body, String videoId, Duration remaining) {
        ObjectNode context = session.context().deepCopy();
        ((ObjectNode) context.path("client")).put("originalUrl", YOUTUBE + "/watch?v=" + videoId);
        body.set("context", context);
        var builder = HttpRequest.newBuilder(askOrigin.resolve(path)).timeout(remaining)
                .header("Content-Type", "application/json").header("Origin", YOUTUBE)
                .header("X-Origin", YOUTUBE).header("Cookie", session.cookie())
                .header("Authorization", session.authorization(clock))
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        session.headers().forEach(builder::header);
        return builder.build();
    }

    private Reply send(HttpRequest request, boolean question, java.util.function.Function<JsonNode, Reply> decode) {
        try {
            var response = transport.send(request, RESPONSE_LIMIT);
            if (response.statusCode() == 429) return failed(Outcome.RATE_LIMITED);
            if (response.statusCode() != 200) return failed(Outcome.UNAVAILABLE);
            String body = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(response.body())).toString();
            if (body.startsWith(")]}'\n")) body = body.substring(5);
            JsonNode data = JSON.readTree(body);
            if (data == null || !data.isObject()) return failed(Outcome.UNAVAILABLE);
            if (data.path("error").path("code").asInt() == 429) return failed(Outcome.RATE_LIMITED);
            if (data.has("error")) return failed(Outcome.UNAVAILABLE);
            if (question || request.method().equals("POST")) {
                JsonNode loggedOut = data.path("responseContext").path("mainAppWebResponseContext").path("loggedOut");
                if (loggedOut.isBoolean() && loggedOut.booleanValue()) return failed(Outcome.SESSION_EXPIRED);
            }
            return decode.apply(data);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return failed(question ? Outcome.OUTCOME_UNKNOWN : Outcome.UNAVAILABLE);
        } catch (IOException exception) {
            return failed(question ? Outcome.OUTCOME_UNKNOWN : Outcome.UNAVAILABLE);
        } catch (ResponseTooLargeException exception) {
            return failed(question ? Outcome.INCOMPLETE : Outcome.UNAVAILABLE);
        } catch (ApifyProtocolException | tools.jackson.core.JacksonException exception) {
            return failed(Outcome.UNAVAILABLE);
        }
    }

    private static boolean isHeaderValue(String value) {
        return value.chars().allMatch(ch -> ch >= 0x20 && ch <= 0x7e || ch == '\t');
    }

    private static Reply failed(Outcome outcome) {
        return new Reply(outcome, null);
    }

    private static List<JsonNode> findNamed(JsonNode root, String field) {
        List<JsonNode> found = new ArrayList<>();
        for (JsonNode node : nodes(root)) {
            if (node.has(field)) found.add(node.get(field));
        }
        return found;
    }

    private static boolean hasUnfinishedNode(JsonNode root) {
        for (JsonNode node : nodes(root)) {
            if (node.path("isStreaming").asBoolean(false) || node.path("isPartial").asBoolean(false)
                    || node.path("isTruncated").asBoolean(false)
                    || node.path("isFinal").isBoolean() && !node.path("isFinal").booleanValue()) return true;
        }
        return false;
    }

    private static List<JsonNode> nodes(JsonNode root) {
        List<JsonNode> containers = new ArrayList<>();
        var pending = new ArrayDeque<JsonNode>();
        pending.add(root);
        while (!pending.isEmpty()) {
            JsonNode next = pending.removeFirst();
            if (next.isObject() || next.isArray()) {
                containers.add(next);
                next.forEach(pending::addLast);
            }
        }
        return containers;
    }

    /** Captured by the operator. The caller supplies exactly one session version per attempt. */
    public record Session(String cookie, ObjectNode context, Map<String, String> headers) {
        public Session {
            Objects.requireNonNull(cookie);
            context = context.deepCopy();
            if (!context.path("client").isObject() || cookieValue(cookie, "SAPISID").isBlank()) {
                throw new IllegalArgumentException("Invalid YouTube session");
            }
            context.remove(List.of("clickTracking", "adSignalsInfo"));
            headers = Map.copyOf(headers);
            if (!SESSION_HEADERS.containsAll(headers.keySet())) {
                throw new IllegalArgumentException("Unsupported YouTube session header");
            }
            if (!isHeaderValue(cookie) || headers.values().stream().anyMatch(value -> !isHeaderValue(value))) {
                throw new IllegalArgumentException("Invalid YouTube session header");
            }
        }

        @Override public ObjectNode context() { return context.deepCopy(); }
        @Override public String toString() { return "YouTube session"; }

        private String authorization(Clock clock) {
            long timestamp = clock.instant().getEpochSecond();
            String proof = digest("SAPISIDHASH", timestamp, cookieValue(cookie, "SAPISID"));
            String firstParty = optionalProof("SAPISID1PHASH", timestamp, "__Secure-1PAPISID");
            String thirdParty = optionalProof("SAPISID3PHASH", timestamp, "__Secure-3PAPISID");
            return proof + firstParty + thirdParty;
        }

        private String optionalProof(String scheme, long timestamp, String name) {
            String value = cookieValue(cookie, name);
            return value.isBlank() ? "" : " " + digest(scheme, timestamp, value);
        }

        private static String cookieValue(String cookie, String name) {
            for (String part : cookie.split(";")) {
                String value = part.strip();
                if (value.startsWith(name + "=")) return value.substring(name.length() + 1);
            }
            return "";
        }

        private static String digest(String scheme, long timestamp, String value) {
            try {
                byte[] input = (timestamp + " " + value + " " + YOUTUBE).getBytes(StandardCharsets.UTF_8);
                return scheme + " " + timestamp + "_" + HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-1").digest(input));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("Required algorithm unavailable", impossible);
            }
        }
    }
}
