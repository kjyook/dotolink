package com.pinpop.community;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.*;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real V56 then V57 PostgreSQL with the least-privilege runtime role and loopback HTTP. Place facts come from a fake
 * sharing port; its real adapter is covered by {@code SharedPlaceIntegrationTest}.
 */
class CommunityBoardIntegrationTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String PASSWORD = UUID.randomUUID().toString();
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    static final FakePlaces PLACES = new FakePlaces();
    static PostgreSQLContainer postgres;
    static ConfigurableApplicationContext context;
    static JdbcClient admin;
    static String base;
    UUID owner;

    @BeforeAll static void start() throws Exception {
        postgres = new PostgreSQLContainer(com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage()).withDatabaseName("pinpop")
            .withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString()).withEnv("PINPOP_AUTH_DB_PASSWORD", PASSWORD);
        postgres.start();
        admin = JdbcClient.create(new DriverManagerDataSource(url(), postgres.getUsername(), postgres.getPassword()));
        migrate(56);
        provision();
        admin.sql("UPDATE pinpop.myhome_release SET cutover_at=now()-interval '1 day'").update();
        // R27/AC19: a new binary with the community enabled on a V56 database keeps health and My Home and closes only the community.
        try (var early = startApi(properties(true))) {
            String root = "http://127.0.0.1:" + early.getEnvironment().getProperty("local.server.port");
            UUID someone = user();
            assertThat(send(root + "/api/v1/me/home", someone, "GET", "", new byte[0], Map.of()).statusCode()).isEqualTo(200);
            assertCode(send(root + "/api/v1/community", someone, "GET", "/posts", new byte[0], Map.of()), 503, "COMMUNITY_UNAVAILABLE");
            // A closed community answers 503 before any request decoding (malformed or oversized bodies included).
            assertCode(send(root + "/api/v1/community", someone, "POST", "/posts", "{bad".getBytes(StandardCharsets.UTF_8), Map.of()), 503, "COMMUNITY_UNAVAILABLE");
            assertCode(send(root + "/api/v1/community", someone, "GET", "/posts?unknown=1", new byte[0], Map.of()), 503, "COMMUNITY_UNAVAILABLE");
            assertCode(send(root + "/api/v1/community", someone, "GET", "/posts/not-a-uuid/places/9/image", new byte[0], Map.of()), 503, "COMMUNITY_UNAVAILABLE");
            var health = HTTP.send(HttpRequest.newBuilder(URI.create(root + "/actuator/health")).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(health.statusCode()).as(health.body()).isEqualTo(200);
        }
        migrate(57);
        provision();
        // Flag off on V57: every route is 503 and no community row is touched.
        try (var off = startApi(properties(false))) {
            String root = "http://127.0.0.1:" + off.getEnvironment().getProperty("local.server.port");
            assertCode(send(root + "/api/v1/community", user(), "GET", "/posts", new byte[0], Map.of()), 503, "COMMUNITY_UNAVAILABLE");
            assertThat(send(root + "/api/v1/me/home", user(), "GET", "", new byte[0], Map.of()).statusCode()).isEqualTo(200);
        }
        context = startApi(properties(true));
        base = "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port") + "/api/v1/community";
    }

    @AfterAll static void stop() { if (context != null) context.close(); if (postgres != null) postgres.stop(); }

    @BeforeEach void seed() {
        admin.sql("DELETE FROM pinpop.auth_users").update();
        PLACES.reset();
        owner = user();
    }

    @Test void firstWriteCreatesOneHiddenProfileAndReusesExistingNames() throws Exception {
        var card = PLACES.card();
        var created = json(post(owner, "/posts", create(UUID.randomUUID(), "FOOD", "맛있어요", card)), 201);
        String name = created.get("post").get("author").get("displayName").stringValue();
        assertThat(name).matches(".+ .+ #\\d{4}");
        assertThat(created.get("post").get("author").get("isMe").booleanValue()).isTrue();
        ageOwnPosts(owner);
        json(post(owner, "/posts", create(UUID.randomUUID(), "CAFE", "두 번째", PLACES.card())), 201);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.playground_profile WHERE owner_id=:o AND NOT ranking_visible").param("o", owner)
            .query(Long.class).single()).isEqualTo(1);
        UUID player = user();
        admin.sql("INSERT INTO pinpop.myhome_account(owner_id,body_id,theme_id) VALUES (:o,'body.acorn','theme.cozy')").param("o", player).update();
        admin.sql("INSERT INTO pinpop.playground_profile(owner_id,display_name) VALUES (:o,'용감한 수달 #0042')").param("o", player).update();
        var reused = json(post(player, "/posts", create(UUID.randomUUID(), "PLAY", "놀아요", PLACES.card())), 201);
        assertThat(reused.get("post").get("author").get("displayName").stringValue()).isEqualTo("용감한 수달 #0042");
        assertThat(reused.get("post").get("author").get("avatar").get("bodyId").stringValue()).isEqualTo("body.acorn");
        assertThat(admin.sql("SELECT ranking_visible FROM pinpop.playground_profile WHERE owner_id=:o").param("o", player).query(Boolean.class).single()).isTrue();
        admin.sql("DELETE FROM pinpop.playground_profile WHERE owner_id=:o").param("o", player).update();
        var viewed = json(get(user(), "/posts/" + reused.get("post").get("postId").stringValue()), 200);
        assertThat(viewed.get("post").get("author").get("displayName").stringValue()).isEqualTo("익명 다람쥐");
        assertThat(viewed.get("post").get("author").get("isMe").booleanValue()).isFalse();
    }

    @Test void createIsIdempotentAndValidatesTopicsPlacesAndBody() throws Exception {
        UUID request = UUID.randomUUID();
        var card = PLACES.card();
        String body = create(request, "FOOD", "  맛집  ", card);
        var first = post(owner, "/posts", body);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
        assertThat(JSON.readTree(first.body()).get("post").get("body").stringValue()).isEqualTo("맛집");
        assertThat(post(owner, "/posts", body).body()).isEqualTo(first.body());
        assertCode(post(owner, "/posts", create(request, "CAFE", "다른 글", card)), 409, "IDEMPOTENCY_KEY_REUSED");
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_post").query(Long.class).single()).isEqualTo(1);
        var places = new ArrayList<UUID>();
        for (int i = 0; i < 6; i++) places.add(PLACES.card());
        for (String invalid : List.of(create(UUID.randomUUID(), "SHOP", "x", card), create(UUID.randomUUID(), "FREE", "   ", card),
                create(UUID.randomUUID(), "FREE", "가".repeat(1001), card), create(UUID.randomUUID(), "FREE", "x" + "\n".repeat(31) + "x", card),
                create(UUID.randomUUID(), "FREE", "벨\u0007", card), create(UUID.randomUUID(), "FREE", "x", places.toArray(UUID[]::new)),
                create(UUID.randomUUID(), "FREE", "x", card, card), "{\"requestId\":\"" + UUID.randomUUID() + "\",\"topic\":\"FREE\",\"body\":\"x\"}",
                create(UUID.randomUUID(), "FREE", "x", card).replace("}", ",\"extra\":1}")))
            assertCode(post(owner, "/posts", invalid), 400, "INVALID_REQUEST");
        assertCode(post(owner, "/posts", create(UUID.randomUUID(), "FREE", "가".repeat(3000), card)), 413, "REQUEST_TOO_LARGE");
        assertCode(post(owner, "/posts", create(UUID.randomUUID(), "FREE", "x", PLACES.privateCard())), 409, "PLACE_NOT_SHAREABLE");
        var limited = post(owner, "/posts", create(UUID.randomUUID(), "FREE", "또 씀", PLACES.card()));
        assertCode(limited, 429, "RATE_LIMITED");
        assertThat(Long.parseLong(limited.headers().firstValue("Retry-After").orElseThrow())).isBetween(1L, 60L);
        assertThat(JSON.readTree(limited.body()).get("retryable").booleanValue()).isTrue();
        assertThat(first.headers().firstValue("Cache-Control")).contains("no-store");
    }

    @Test void editRevisionReviewAndDeleteFollowTheAuthorOnlyContract() throws Exception {
        var created = json(post(owner, "/posts", create(UUID.randomUUID(), "FOOD", "처음", PLACES.card())), 201).get("post");
        String id = created.get("postId").stringValue();
        assertThat(created.get("editedAt").isNull()).isTrue();
        var edited = json(put(owner, "/posts/" + id, update(1, "CAFE", "고침")), 200).get("post");
        assertThat(edited.get("topic").stringValue()).isEqualTo("CAFE");
        assertThat(edited.get("revision").longValue()).isEqualTo(2);
        assertThat(edited.get("editedAt").isNull()).isFalse();
        assertCode(put(owner, "/posts/" + id, update(1, "CAFE", "늦은 수정")), 409, "REVISION_CONFLICT");
        UUID other = user();
        assertCode(put(other, "/posts/" + id, update(2, "CAFE", "남의 글")), 404, "POST_NOT_FOUND");
        assertCode(delete(other, "/posts/" + id), 404, "POST_NOT_FOUND");
        admin.sql("UPDATE pinpop.community_post SET moderation_state='HIDDEN', hidden_at=now() WHERE id=:id").param("id", UUID.fromString(id)).update();
        assertCode(put(owner, "/posts/" + id, update(2, "CAFE", "숨김 중 수정")), 409, "POST_UNDER_REVIEW");
        assertThat(json(get(owner, "/posts/" + id), 200).get("post").get("review").stringValue()).isEqualTo("UNDER_REVIEW");
        assertCode(get(other, "/posts/" + id), 404, "POST_NOT_FOUND");
        assertThat(delete(owner, "/posts/" + id).statusCode()).isEqualTo(204);
        assertCode(get(owner, "/posts/" + id), 404, "POST_NOT_FOUND");
        assertThat(json(get(owner, "/posts"), 200).get("items").size()).isZero();
        assertThat(admin.sql("SELECT deleted_at IS NOT NULL FROM pinpop.community_post WHERE id=:id").param("id", UUID.fromString(id)).query(Boolean.class).single()).isTrue();
    }

    @Test void feedIsNewestFirstWithTopicsCursorPreviewAndOnlyAllowlistedFields() throws Exception {
        UUID author = user();
        var card = PLACES.card();
        var ids = new ArrayList<String>();
        for (int i = 0; i < 23; i++) {
            ageOwnPosts(author, "25 hours");
            ids.add(json(post(author, "/posts", create(UUID.randomUUID(), i % 2 == 0 ? "FOOD" : "CAFE", i == 22 ? "가".repeat(250) : "글 " + i, card)), 201)
                .get("post").get("postId").stringValue());
        }
        var first = json(get(owner, "/posts"), 200);
        assertThat(first.get("schemaVersion").stringValue()).isEqualTo("community-board.v1");
        assertThat(first.get("items").size()).isEqualTo(20);
        assertThat(first.get("items").get(0).get("postId").stringValue()).isEqualTo(ids.get(22));
        assertThat(first.get("items").get(0).get("body").stringValue()).hasSize(200);
        assertThat(first.get("items").get(0).get("bodyTruncated").booleanValue()).isTrue();
        var second = json(get(owner, "/posts?cursor=" + first.get("nextCursor").stringValue()), 200);
        assertThat(second.get("items").size()).isEqualTo(3);
        assertThat(second.get("nextCursor").isNull()).isTrue();
        var food = json(get(owner, "/posts?topic=FOOD"), 200);
        food.get("items").forEach(item -> assertThat(item.get("topic").stringValue()).isEqualTo("FOOD"));
        assertCode(get(owner, "/posts?topic=SHOP"), 400, "INVALID_REQUEST");
        assertCode(get(owner, "/posts?cursor=bad"), 400, "INVALID_REQUEST");
        assertCode(get(owner, "/posts?unknown=1"), 400, "INVALID_REQUEST");
        var item = first.get("items").get(0);
        assertThat(names(item)).containsExactly("postId", "topic", "body", "bodyTruncated", "author", "places", "reactions", "commentCount",
            "createdAt", "editedAt", "revision", "review");
        assertThat(names(item.get("author"))).containsExactly("displayName", "avatar", "isMe");
        assertThat(names(item.get("places").get(0))).containsExactly("position", "available", "name", "categoryLabel", "regionLabel",
            "thumbnailAvailable", "savedByMe");
        String raw = get(owner, "/posts").body();
        assertThat(raw).doesNotContain(author.toString()).doesNotContain(card.toString());
        admin.sql("INSERT INTO pinpop.community_block(id,blocker_id,blocked_id) VALUES (gen_random_uuid(),:o,:a)").param("o", owner).param("a", author).update();
        assertThat(json(get(owner, "/posts"), 200).get("items").size()).isZero();
        assertThat(json(get(user(), "/posts"), 200).get("items").size()).isEqualTo(20);
    }

    @Test void countsComeFromRowsAndAccountDeletionCascades() throws Exception {
        String id = json(post(owner, "/posts", create(UUID.randomUUID(), "FOOD", "집계", PLACES.card())), 201).get("post").get("postId").stringValue();
        UUID fan = user();
        UUID postId = UUID.fromString(id);
        admin.sql("INSERT INTO pinpop.community_reaction(post_id,owner_id,kind) VALUES (:p,:f,'LIKE'),(:p,:f,'WANT_TO_GO'),(:p,:o,'LIKE')")
            .param("p", postId).param("f", fan).param("o", owner).update();
        admin.sql("INSERT INTO pinpop.community_comment(id,post_id,author_id,body) VALUES (gen_random_uuid(),:p,:f,'좋아요'),(gen_random_uuid(),:p,:o,'감사')")
            .param("p", postId).param("f", fan).param("o", owner).update();
        var detail = json(get(owner, "/posts/" + id), 200).get("post");
        assertThat(detail.get("reactions").get("like").get("count").longValue()).isEqualTo(2);
        assertThat(detail.get("reactions").get("like").get("mine").booleanValue()).isTrue();
        assertThat(detail.get("reactions").get("wantToGo").get("mine").booleanValue()).isFalse();
        assertThat(detail.get("commentCount").longValue()).isEqualTo(2);
        admin.sql("DELETE FROM pinpop.auth_users WHERE id=:f").param("f", fan).update();
        detail = json(get(owner, "/posts/" + id), 200).get("post");
        assertThat(detail.get("reactions").get("like").get("count").longValue()).isEqualTo(1);
        assertThat(detail.get("reactions").get("wantToGo").get("count").longValue()).isZero();
        assertThat(detail.get("commentCount").longValue()).isEqualTo(1);
        admin.sql("DELETE FROM pinpop.auth_users WHERE id=:o").param("o", owner).update();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_post").query(Long.class).single()).isZero();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_post_place").query(Long.class).single()).isZero();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_request").query(Long.class).single()).isZero();
    }

    @Test void placesProjectSaveAndServeOnlyVisiblePhotos() throws Exception {
        var shown = PLACES.card();
        var gone = PLACES.card();
        String id = json(post(owner, "/posts", create(UUID.randomUUID(), "FOOD", "두 곳", shown, gone)), 201).get("post").get("postId").stringValue();
        PLACES.tombstone(gone);
        UUID viewer = user();
        var places = json(get(viewer, "/posts/" + id), 200).get("post").get("places");
        assertThat(places.get(0).get("available").booleanValue()).isTrue();
        assertThat(places.get(0).get("regionLabel").stringValue()).isEqualTo("서울 마포구");
        assertThat(places.get(1).get("available").booleanValue()).isFalse();
        assertThat(places.get(1).get("name").isNull()).isTrue();
        var saved = json(post(viewer, "/posts/" + id + "/places/0/save", "{\"requestId\":\"" + UUID.randomUUID() + "\"}"), 200);
        assertThat(saved.get("outcome").stringValue()).isEqualTo("CREATED");
        assertThat(json(get(viewer, "/posts/" + id), 200).get("post").get("places").get(0).get("savedByMe").booleanValue()).isTrue();
        assertThat(json(post(viewer, "/posts/" + id + "/places/0/save", "{\"requestId\":\"" + UUID.randomUUID() + "\"}"), 200)
            .get("outcome").stringValue()).isEqualTo("ALREADY_SAVED");
        assertCode(post(viewer, "/posts/" + id + "/places/1/save", "{\"requestId\":\"" + UUID.randomUUID() + "\"}"), 409, "PLACE_UNAVAILABLE");
        assertCode(post(viewer, "/posts/" + id + "/places/4/save", "{\"requestId\":\"" + UUID.randomUUID() + "\"}"), 404, "PLACE_NOT_FOUND");
        var image = HTTP.send(request(viewer, "/posts/" + id + "/places/0/image").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(image.statusCode()).isEqualTo(200);
        assertThat(image.headers().firstValue("Content-Type")).contains("image/webp");
        assertThat(image.headers().firstValue("Cache-Control")).contains("private, no-store");
        assertThat(image.body()).isEqualTo(FakePlaces.WEBP);
        assertCode(get(viewer, "/posts/" + id + "/places/1/image"), 404, "PLACE_NOT_FOUND");
        PLACES.expireImages.set(true);
        assertCode(get(viewer, "/posts/" + id + "/places/0/image"), 404, "PLACE_NOT_FOUND");
        PLACES.expireImages.set(false);
        admin.sql("UPDATE pinpop.community_post SET moderation_state='HIDDEN', hidden_at=now() WHERE id=:id").param("id", UUID.fromString(id)).update();
        assertCode(get(viewer, "/posts/" + id + "/places/0/image"), 404, "PLACE_NOT_FOUND");
        assertThat(get(viewer, "/attachable-places").statusCode()).isEqualTo(200);
        var single = json(get(owner, "/attachable-places?cardId=" + shown), 200);
        assertThat(single.get("items").get(0).get("cardId").stringValue()).isEqualTo(shown.toString());
        assertCode(get(owner, "/attachable-places?cardId=" + UUID.randomUUID()), 404, "PLACE_NOT_FOUND");
    }

    @Test void unauthenticatedAndUnknownRoutesAreClosed() throws Exception {
        var anonymous = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/posts")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(anonymous.statusCode()).isEqualTo(401);
        assertThat(get(owner, "/admin").statusCode()).isIn(401, 403);
        assertThat(send(base, owner, "GET", "/posts", new byte[0], Map.of("Cookie", "a=b")).statusCode()).isEqualTo(401);
    }


    // ---- Work 3: comments, reactions, BEST, reports, blocks, operator decisions and retention ----

    String story(UUID author, String topic) throws Exception {
        ageOwnPosts(author, "25 hours");
        return json(post(author, "/posts", create(UUID.randomUUID(), topic, "이야기", PLACES.card())), 201).get("post").get("postId").stringValue();
    }

    static String comment(UUID request, String body) { return "{\"requestId\":\"" + request + "\",\"body\":" + JSON.writeValueAsString(body) + "}"; }

    static void ageComments(UUID author) {
        admin.sql("UPDATE pinpop.community_comment SET created_at=created_at-interval '25 hours' WHERE author_id=:a").param("a", author).update();
    }

    @Test void commentsAreIdempotentRevisionedAuthorOnlyAndCounted() throws Exception {
        String id = story(owner, "FOOD");
        UUID fan = user();
        UUID request = UUID.randomUUID();
        var first = post(fan, "/posts/" + id + "/comments", comment(request, "  맛있어 보여요  "));
        var created = json(first, 201).get("comment");
        assertThat(created.get("body").stringValue()).isEqualTo("맛있어 보여요");
        assertThat(post(fan, "/posts/" + id + "/comments", comment(request, "  맛있어 보여요  ")).body()).isEqualTo(first.body());
        assertCode(post(fan, "/posts/" + id + "/comments", comment(request, "다른 댓글")), 409, "IDEMPOTENCY_KEY_REUSED");
        var limited = post(fan, "/posts/" + id + "/comments", comment(UUID.randomUUID(), "바로 또"));
        assertCode(limited, 429, "RATE_LIMITED");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertCode(post(fan, "/posts/" + id + "/comments", comment(UUID.randomUUID(), "가".repeat(301))), 400, "INVALID_REQUEST");
        String commentId = created.get("commentId").stringValue();
        assertCode(put(owner, "/comments/" + commentId, "{\"expectedRevision\":1,\"body\":\"남의 댓글\"}"), 404, "COMMENT_NOT_FOUND");
        assertCode(delete(owner, "/comments/" + commentId), 404, "COMMENT_NOT_FOUND");
        var edited = json(put(fan, "/comments/" + commentId, "{\"expectedRevision\":1,\"body\":\"고쳤어요\"}"), 200).get("comment");
        assertThat(edited.get("revision").longValue()).isEqualTo(2);
        assertCode(put(fan, "/comments/" + commentId, "{\"expectedRevision\":1,\"body\":\"늦음\"}"), 409, "REVISION_CONFLICT");
        admin.sql("UPDATE pinpop.community_post SET moderation_state='HIDDEN', hidden_at=now() WHERE id=:p").param("p", UUID.fromString(id)).update();
        assertCode(put(fan, "/comments/" + commentId, "{\"expectedRevision\":2,\"body\":\"숨은 글\"}"), 404, "POST_NOT_FOUND");
        assertThat(admin.sql("SELECT body FROM pinpop.community_comment WHERE id=:c").param("c", UUID.fromString(commentId)).query(String.class).single()).isEqualTo("고쳤어요");
        admin.sql("UPDATE pinpop.community_post SET moderation_state='VISIBLE' WHERE id=:p").param("p", UUID.fromString(id)).update();
        var listed = json(get(owner, "/posts/" + id + "/comments"), 200);
        assertThat(listed.get("items").size()).isEqualTo(1);
        assertThat(names(listed.get("items").get(0))).containsExactly("commentId", "body", "author", "createdAt", "editedAt", "revision", "review");
        assertThat(json(get(owner, "/posts/" + id), 200).get("post").get("commentCount").longValue()).isEqualTo(1);
        assertThat(delete(fan, "/comments/" + commentId).statusCode()).isEqualTo(204);
        assertThat(json(get(owner, "/posts/" + id + "/comments"), 200).get("items").size()).isZero();
        assertThat(json(get(owner, "/posts/" + id), 200).get("post").get("commentCount").longValue()).isZero();
        assertCode(get(owner, "/posts/" + UUID.randomUUID() + "/comments"), 404, "POST_NOT_FOUND");
    }

    @Test void reactionsToggleIdempotentlyAndCountFromRows() throws Exception {
        String id = story(owner, "CAFE");
        UUID fan = user();
        assertThat(json(put(fan, "/posts/" + id + "/reactions/LIKE", ""), 200).get("like").get("count").longValue()).isEqualTo(1);
        var again = json(put(fan, "/posts/" + id + "/reactions/LIKE", ""), 200);
        assertThat(again.get("like").get("count").longValue()).isEqualTo(1);
        assertThat(again.get("like").get("mine").booleanValue()).isTrue();
        assertThat(json(put(owner, "/posts/" + id + "/reactions/WANT_TO_GO", ""), 200).get("wantToGo").get("count").longValue()).isEqualTo(1);
        assertThat(json(delete(fan, "/posts/" + id + "/reactions/LIKE"), 200).get("like").get("count").longValue()).isZero();
        assertThat(json(delete(fan, "/posts/" + id + "/reactions/LIKE"), 200).get("like").get("count").longValue()).isZero();
        assertCode(put(fan, "/posts/" + id + "/reactions/LOVE", ""), 400, "INVALID_REQUEST");
        assertCode(put(fan, "/posts/" + UUID.randomUUID() + "/reactions/LIKE", ""), 404, "POST_NOT_FOUND");
    }

    @Test void bestRanksThisWeeksOtherMembersLikesAndFiltersVisibilityImmediately() throws Exception {
        var week = com.pinpop.community.domain.BestWeek.of(Instant.now());
        UUID a = user(), b = user(), c = user(), d = user();
        String pa = story(a, "FOOD"), pb = story(b, "CAFE"), pc = story(c, "PLAY"), pd = story(d, "FREE");
        UUID[] fans = {user(), user(), user()};
        like(pa, a, week.start().plusSeconds(10));          // author's own like is excluded
        for (UUID fan : fans) like(pa, fan, week.start().plusSeconds(20));
        like(pb, fans[0], week.start().plusSeconds(30)); like(pb, fans[1], week.start().plusSeconds(30));
        like(pc, fans[0], week.start());                    // exactly Monday 00:00 KST counts
        like(pd, fans[0], week.start().plusSeconds(40));    // tie with pc: earlier last like wins
        like(pd, fans[1], week.start().minusNanos(1000));   // last week does not count
        var http = json(get(owner, "/best"), 200);
        assertThat(http.get("weekKey").stringValue()).isEqualTo(week.weekKey().toString());
        assertThat(names(http)).containsExactly("schemaVersion", "serverTime", "weekKey", "items");
        var clock = new java.util.concurrent.atomic.AtomicLong();
        var best = bestService(clock);
        assertThat(ranked(best.best(owner))).containsExactly(pa, pb, pc);
        assertThat(best.best(owner).weekKey()).isEqualTo(week.weekKey());
        // Hiding, deletion and blocks apply immediately and the next candidates fill in.
        admin.sql("UPDATE pinpop.community_post SET moderation_state='HIDDEN', hidden_at=now() WHERE id=:id").param("id", UUID.fromString(pa)).update();
        assertThat(ranked(best.best(owner))).containsExactly(pb, pc, pd);
        admin.sql("INSERT INTO pinpop.community_block(id,blocker_id,blocked_id) VALUES (gen_random_uuid(),:o,:b)").param("o", owner).param("b", b).update();
        assertThat(ranked(best.best(owner))).containsExactly(pc, pd);
        assertThat(ranked(best.best(user()))).containsExactly(pb, pc, pd);
        // Rank changes wait for the 60 s cache: pd gains likes, unchanged until the clock passes 60 s.
        for (UUID fan : List.of(user(), user(), user(), user())) like(pd, fan, week.start().plusSeconds(50));
        assertThat(ranked(best.best(user()))).containsExactly(pb, pc, pd);
        clock.addAndGet(60_000_000_000L);
        assertThat(ranked(best.best(user()))).containsExactly(pd, pb, pc);
    }

    @Test void bestFillsBeyondTheCachedTopTenWithoutDuplicates() throws Exception {
        var week = com.pinpop.community.domain.BestWeek.of(Instant.now());
        var posts = new java.util.ArrayList<String>();
        var fans = new java.util.ArrayList<UUID>();
        for (int i = 0; i < 12; i++) { posts.add(story(user(), "FOOD")); fans.add(user()); }
        for (int i = 0; i < 12; i++)
            for (int f = 0; f < 12 - i; f++) like(posts.get(i), fans.get(f), week.start().plusSeconds(10 + i));
        var best = bestService(new java.util.concurrent.atomic.AtomicLong());
        assertThat(ranked(best.best(owner))).containsExactlyElementsOf(posts.subList(0, 3));
        // Within the cache window the last post climbs to first, so the live batch after the cached ten starts with posts[9] again.
        for (int f = 0; f < 20; f++) like(posts.get(11), user(), week.start().plusSeconds(60));
        for (int i = 0; i < 9; i++)
            admin.sql("UPDATE pinpop.community_post SET moderation_state='HIDDEN', hidden_at=now() WHERE id=:id").param("id", UUID.fromString(posts.get(i))).update();
        assertThat(ranked(best.best(owner))).containsExactly(posts.get(9), posts.get(10));
    }

    static com.pinpop.community.application.port.in.CommunitySocialUseCase bestService(java.util.concurrent.atomic.AtomicLong clock) {
        var jdbc = runtimeJdbc();
        return new com.pinpop.community.application.service.CommunitySocialService(new com.pinpop.community.infrastructure.JdbcCommunityStore(jdbc),
            new com.pinpop.community.infrastructure.JdbcCommunitySocialStore(jdbc), transactions(),
            context.getBean(com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase.class), PLACES,
            com.pinpop.community.api.CommunityWire::createdComment, clock::get);
    }

    static List<String> ranked(com.pinpop.community.application.port.in.CommunitySocialUseCase.Best best) {
        var ranks = best.items().stream().map(item -> item.rank()).toList();
        for (int i = 0; i < ranks.size(); i++) assertThat(ranks.get(i)).isEqualTo(i + 1);
        return best.items().stream().map(item -> item.post().postId().toString()).toList();
    }

    static void like(String post, UUID owner, Instant at) {
        admin.sql("INSERT INTO pinpop.community_reaction(post_id,owner_id,kind,created_at) VALUES (:p,:o,'LIKE',:at)")
            .param("p", UUID.fromString(post)).param("o", owner).param("at", java.sql.Timestamp.from(at)).update();
    }

    static String report(String kind, String field, String id, String reason) {
        return "{\"targetKind\":\"" + kind + "\",\"reason\":\"" + reason + "\",\"" + field + "\":\"" + id + "\"}";
    }

    @Test void threeDistinctReportersHideOnceAndReportsAreIdempotent() throws Exception {
        String id = story(owner, "FOOD");
        UUID r1 = user(), r2 = user(), r3 = user(), bystander = user();
        assertThat(post(r1, "/reports", report("POST", "postId", id, "SPAM")).statusCode()).isEqualTo(204);
        assertThat(post(r1, "/reports", report("POST", "postId", id, "ABUSE")).statusCode()).isEqualTo(204);
        assertThat(post(r2, "/reports", report("POST", "postId", id, "SPAM")).statusCode()).isEqualTo(204);
        assertThat(json(get(bystander, "/posts/" + id), 200).get("post").get("review").isNull()).isTrue();
        assertCode(post(owner, "/reports", report("POST", "postId", id, "SPAM")), 409, "SELF_ACTION_NOT_ALLOWED");
        assertThat(post(r3, "/reports", report("USER", "postId", id, "ABUSE")).statusCode()).isEqualTo(204);
        assertThat(json(get(bystander, "/posts/" + id), 200).get("post").get("postId").stringValue()).isEqualTo(id);
        assertThat(post(r3, "/reports", report("POST", "postId", id, "OTHER")).statusCode()).isEqualTo(204);
        assertCode(get(bystander, "/posts/" + id), 404, "POST_NOT_FOUND");
        assertThat(json(get(owner, "/posts/" + id), 200).get("post").get("review").stringValue()).isEqualTo("UNDER_REVIEW");
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_report WHERE target_post_id=:p").param("p", UUID.fromString(id)).query(Long.class).single()).isEqualTo(3);
        String other = story(user(), "CAFE");
        UUID commenter = user();
        String commentId = json(post(commenter, "/posts/" + other + "/comments", comment(UUID.randomUUID(), "광고")), 201).get("comment").get("commentId").stringValue();
        for (UUID reporter : List.of(r1, r2, r3)) assertThat(post(reporter, "/reports", report("COMMENT", "commentId", commentId, "SPAM")).statusCode()).isEqualTo(204);
        assertThat(json(get(bystander, "/posts/" + other + "/comments"), 200).get("items").size()).isZero();
        assertThat(json(get(commenter, "/posts/" + other + "/comments"), 200).get("items").get(0).get("review").stringValue()).isEqualTo("UNDER_REVIEW");
        assertCode(post(r1, "/reports", "{\"targetKind\":\"POST\",\"reason\":\"SPAM\",\"commentId\":\"" + commentId + "\"}"), 400, "INVALID_REQUEST");
        assertThat(post(bystander, "/reports", report("POST", "postId", other, "SPAM")).statusCode()).isEqualTo(204);
        for (int i = 0; i < 29; i++) {
            UUID target = user();
            admin.sql("INSERT INTO pinpop.community_report(id,reporter_id,target_kind,target_user_id,reason) VALUES (gen_random_uuid(),:r,'USER',:t,'SPAM')")
                .param("r", bystander).param("t", target).update();
        }
        assertThat(post(bystander, "/reports", report("POST", "postId", other, "ABUSE")).statusCode()).isEqualTo(204);
        var limited = post(bystander, "/reports", report("POST", "postId", story(user(), "FOOD"), "SPAM"));
        assertCode(limited, 429, "RATE_LIMITED");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
    }

    @Test void blocksAreOneWaySilentListedAndBounded() throws Exception {
        UUID other = user();
        String id = story(other, "FOOD");
        var blocked = json(post(owner, "/blocks", "{\"postId\":\"" + id + "\"}"), 200);
        assertThat(blocked.get("displayName").stringValue()).matches(".+ .+ #\\d{4}");
        String blockId = blocked.get("blockId").stringValue();
        assertThat(json(get(owner, "/posts"), 200).get("items").size()).isZero();
        assertThat(json(get(other, "/posts"), 200).get("items").size()).isEqualTo(1);
        var list = json(get(owner, "/blocks"), 200);
        assertThat(list.get("items").get(0).get("blockId").stringValue()).isEqualTo(blockId);
        assertThat(list.toString()).doesNotContain(other.toString());
        assertCode(delete(other, "/blocks/" + blockId), 404, "BLOCK_NOT_FOUND");
        String mine = story(owner, "CAFE");
        assertCode(post(owner, "/blocks", "{\"postId\":\"" + mine + "\"}"), 409, "SELF_ACTION_NOT_ALLOWED");
        assertThat(delete(owner, "/blocks/" + blockId).statusCode()).isEqualTo(204);
        assertThat(json(get(owner, "/posts"), 200).get("items").size()).isEqualTo(2);
        admin.sql("""
            WITH u AS (INSERT INTO pinpop.auth_users(id,status,created_at,updated_at) SELECT gen_random_uuid(),'ACTIVE',now(),now() FROM generate_series(1,500) RETURNING id)
            INSERT INTO pinpop.community_block(id,blocker_id,blocked_id) SELECT gen_random_uuid(),:o,id FROM u""").param("o", owner).update();
        assertCode(post(owner, "/blocks", "{\"postId\":\"" + id + "\"}"), 409, "BLOCK_LIMIT");
    }

    @Test void operatorDecisionsCloseReportsAuditAndReplay() throws Exception {
        UUID operator = user(), member = user();
        var operators = operatorService(operator);
        String id = story(owner, "FOOD");
        UUID r1 = user(), r2 = user(), r3 = user();
        assertThat(post(r1, "/reports", report("USER", "postId", id, "ABUSE")).statusCode()).isEqualTo(204);
        for (UUID reporter : List.of(r1, r2, r3)) assertThat(post(reporter, "/reports", report("POST", "postId", id, "SPAM")).statusCode()).isEqualTo(204);
        assertThatFailure(() -> operators.reports(member, null), "OPERATOR_FORBIDDEN");
        var queue = operators.reports(operator, null);
        assertThat(queue.items()).hasSize(2);
        var postItem = queue.items().stream().filter(i -> i.targetKind().equals("POST")).findFirst().orElseThrow();
        assertThat(postItem.targetId()).isEqualTo(UUID.fromString(id));
        assertThat(postItem.state()).isEqualTo("HIDDEN");
        assertThat(postItem.reasons().get("SPAM")).isEqualTo(3);
        assertThat(postItem.snapshot()).isEqualTo("이야기");
        var userItem = queue.items().stream().filter(i -> i.targetKind().equals("USER")).findFirst().orElseThrow();
        assertThat(userItem.targetId()).isNotEqualTo(owner);
        UUID restore = UUID.randomUUID();
        operators.moderate(operator, restore, "POST", UUID.fromString(id), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.RESTORE);
        operators.moderate(operator, restore, "POST", UUID.fromString(id), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.RESTORE);
        assertThatFailure(() -> operators.moderate(operator, restore, "POST", UUID.fromString(id), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.REMOVE), "IDEMPOTENCY_KEY_REUSED");
        assertThat(json(get(member, "/posts/" + id), 200).get("post").get("postId").stringValue()).isEqualTo(id);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_report WHERE target_post_id=:p AND review_state='DISMISSED'").param("p", UUID.fromString(id)).query(Long.class).single()).isEqualTo(3);
        assertThat(operators.reports(operator, null).items()).extracting(i -> i.targetKind()).containsExactly("USER");
        for (UUID reporter : List.of(user(), user(), user())) post(reporter, "/reports", report("POST", "postId", id, "ABUSE"));
        assertCode(get(member, "/posts/" + id), 404, "POST_NOT_FOUND");
        operators.moderate(operator, UUID.randomUUID(), "POST", UUID.fromString(id), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.REMOVE);
        assertCode(get(owner, "/posts/" + id), 404, "POST_NOT_FOUND");
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_report WHERE target_post_id=:p AND review_state='UPHELD'").param("p", UUID.fromString(id)).query(Long.class).single()).isEqualTo(3);
        assertThatFailure(() -> operators.moderate(operator, UUID.randomUUID(), "USER", userItem.targetId(), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.REMOVE), "INVALID_REQUEST");
        operators.moderate(operator, UUID.randomUUID(), "USER", userItem.targetId(), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.DISMISS);
        assertThat(operators.reports(operator, null).items()).isEmpty();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_moderation_action WHERE actor_id=:a").param("a", operator).query(Long.class).single()).isEqualTo(3);
        assertThatFailure(() -> operators.moderate(operator, UUID.randomUUID(), "POST", UUID.randomUUID(), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.RESTORE), "NOT_FOUND");
    }

    @Test void operatorQueuePagesOnOpaqueKeysAndDismissesDeletedContent() throws Exception {
        UUID operator = user(), reporter = user();
        var operators = operatorService(operator);
        var reported = new java.util.ArrayList<UUID>();
        for (int i = 0; i < 31; i++) {
            UUID target = user();
            reported.add(target);
            admin.sql("INSERT INTO pinpop.community_report(id,reporter_id,target_kind,target_user_id,reason,created_at) VALUES (gen_random_uuid(),:r,'USER',:t,'SPAM',now() - make_interval(mins => :i))")
                .param("r", reporter).param("t", target).param("i", i).update();
        }
        var first = operators.reports(operator, null);
        assertThat(first.items()).hasSize(30);
        assertThat(first.nextCursor()).isNotNull();
        var second = operators.reports(operator, first.nextCursor());
        assertThat(second.items()).hasSize(1);
        assertThat(second.nextCursor()).isNull();
        var subjects = new java.util.HashSet<UUID>();
        first.items().forEach(item -> subjects.add(item.targetId()));
        second.items().forEach(item -> subjects.add(item.targetId()));
        assertThat(subjects).hasSize(31).doesNotContainAnyElementsOf(reported);
        assertThat(reported).noneMatch(target -> first.nextCursor().contains(target.toString()));
        admin.sql("UPDATE pinpop.community_report SET review_state='DISMISSED', reviewed_at=now() WHERE reporter_id=:r").param("r", reporter).update();

        String id = story(owner, "FOOD");
        assertThat(post(user(), "/reports", report("POST", "postId", id, "SPAM")).statusCode()).isEqualTo(204);
        assertThat(delete(owner, "/posts/" + id).statusCode()).isEqualTo(204);
        assertThat(operators.reports(operator, null).items()).extracting(i -> i.state()).containsExactly("DELETED");
        assertThatFailure(() -> operators.moderate(operator, UUID.randomUUID(), "POST", UUID.fromString(id), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.RESTORE), "NOT_FOUND");
        operators.moderate(operator, UUID.randomUUID(), "POST", UUID.fromString(id), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.DISMISS);
        assertThat(operators.reports(operator, null).items()).isEmpty();
        assertThatFailure(() -> operators.moderate(operator, UUID.randomUUID(), "POST", UUID.fromString(id), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.DISMISS), "NOT_FOUND");
    }

    @Test void retentionDeletesOnlyExpiredRowsOnTheDatabaseClock() throws Exception {
        String old = story(owner, "FOOD"), fresh = story(owner, "CAFE");
        UUID oldId = UUID.fromString(old), freshId = UUID.fromString(fresh);
        admin.sql("UPDATE pinpop.community_post SET deleted_at=clock_timestamp()-interval '30 days'-interval '1 second' WHERE id=:id").param("id", oldId).update();
        admin.sql("UPDATE pinpop.community_post SET deleted_at=clock_timestamp()-interval '30 days'+interval '1 minute' WHERE id=:id").param("id", freshId).update();
        admin.sql("INSERT INTO pinpop.community_moderation_action(id,actor_id,target_kind,target_id,action,created_at) VALUES (gen_random_uuid(),NULL,'POST',:t,'REMOVE',now()-interval '366 days')")
            .param("t", freshId).update();
        admin.sql("UPDATE pinpop.community_request SET created_at=now()-interval '8 days' WHERE owner_id=:o").param("o", owner).update();
        var maintenance = maintenanceService(null);
        assertThat(maintenance.sweep()).isGreaterThanOrEqualTo(3);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_post WHERE id=:id").param("id", oldId).query(Long.class).single()).isZero();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_post WHERE id=:id").param("id", freshId).query(Long.class).single()).isOne();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_moderation_action WHERE created_at < now()-interval '365 days'").query(Long.class).single()).isZero();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_request WHERE owner_id=:o").param("o", owner).query(Long.class).single()).isZero();
        var later = maintenanceService(() -> Instant.now().plus(Duration.ofMinutes(2)));
        assertThat(later.sweep()).isEqualTo(1);
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_post WHERE id=:id").param("id", freshId).query(Long.class).single()).isZero();
    }

    /** AC17 closure scenario (run at the closure's fixed E): four synthetic accounts through the real Spring composition. */
    @Test void closureScenarioFourAccountsStoryToRetention() throws Exception {
        UUID author = owner, r1 = user(), r2 = user(), r3 = user(), operator = user();
        String id = json(post(author, "/posts", create(UUID.randomUUID(), "FOOD", "동네 맛집 소개", PLACES.card())), 201).get("post").get("postId").stringValue();
        assertThat(json(get(r1, "/posts"), 200).get("items").get(0).get("postId").stringValue()).isEqualTo(id);
        json(put(r1, "/posts/" + id + "/reactions/LIKE", ""), 200);
        assertThat(get(r2, "/best").statusCode()).isEqualTo(200);
        assertThat(ranked(bestService(new java.util.concurrent.atomic.AtomicLong()).best(r2))).containsExactly(id);
        json(post(r2, "/posts/" + id + "/comments", comment(UUID.randomUUID(), "가보고 싶어요")), 201);
        assertThat(json(get(r3, "/posts/" + id), 200).get("post").get("commentCount").longValue()).isEqualTo(1);
        assertThat(json(post(r3, "/posts/" + id + "/places/0/save", "{\"requestId\":\"" + UUID.randomUUID() + "\"}"), 200).get("outcome").stringValue()).isEqualTo("CREATED");
        for (UUID reporter : List.of(r1, r2, r3)) assertThat(post(reporter, "/reports", report("POST", "postId", id, "SPAM")).statusCode()).isEqualTo(204);
        assertCode(get(r1, "/posts/" + id), 404, "POST_NOT_FOUND");
        operatorService(operator).moderate(operator, UUID.randomUUID(), "POST", UUID.fromString(id), com.pinpop.community.application.port.in.CommunityOperatorUseCase.Action.RESTORE);
        assertThat(json(get(r1, "/posts/" + id), 200).get("post").get("postId").stringValue()).isEqualTo(id);
        json(post(r1, "/blocks", "{\"postId\":\"" + id + "\"}"), 200);
        assertThat(json(get(r1, "/posts"), 200).get("items").size()).isZero();
        assertThat(delete(author, "/posts/" + id).statusCode()).isEqualTo(204);
        assertThat(maintenanceService(() -> Instant.now().plus(Duration.ofDays(31))).sweep()).isPositive();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_post WHERE id=:id").param("id", UUID.fromString(id)).query(Long.class).single()).isZero();
    }

    static void assertThatFailure(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        org.assertj.core.api.Assertions.assertThatThrownBy(call)
            .isInstanceOfSatisfying(com.pinpop.community.application.port.in.CommunityOperatorUseCase.Failure.class, f -> assertThat(f.code().name()).isEqualTo(code));
    }

    static com.pinpop.community.application.port.out.CommunityTransactions transactions() {
        var template = new org.springframework.transaction.support.TransactionTemplate(context.getBean(org.springframework.jdbc.support.JdbcTransactionManager.class));
        return new com.pinpop.community.application.port.out.CommunityTransactions() {
            @Override public <T> T write(java.util.function.Supplier<T> work) { return template.execute(status -> work.get()); }
            @Override public <T> T read(java.util.function.Supplier<T> work) { return template.execute(status -> work.get()); }
        };
    }

    static JdbcClient runtimeJdbc() { return context.getBean("authJdbcClient", JdbcClient.class); }

    static com.pinpop.community.application.port.in.CommunityOperatorUseCase operatorService(UUID operator) {
        var authority = new com.pinpop.auth.application.port.in.operator.OperatorAuthority() {
            @Override public Map<UUID, AccountState> lockAccounts(List<UUID> subjects) {
                var result = new HashMap<UUID, AccountState>();
                subjects.forEach(s -> result.put(s, AccountState.ACTIVE));
                return result;
            }
            @Override public Set<Capability> capabilities(UUID actor) { return actor.equals(operator) ? Set.of(Capability.SUPPORT_MANAGE) : Set.of(Capability.SUPPORT_READ); }
        };
        var jdbc = runtimeJdbc();
        return new com.pinpop.community.application.service.CommunityOperatorService(new com.pinpop.community.infrastructure.JdbcCommunityStore(jdbc),
            new com.pinpop.community.infrastructure.JdbcCommunityOperatorStore(jdbc), transactions(), authority,
            context.getBean(com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase.class));
    }

    static com.pinpop.community.application.port.in.CommunityMaintenanceUseCase maintenanceService(java.util.function.Supplier<Instant> clock) {
        return new com.pinpop.community.application.service.CommunityMaintenanceService(
            new com.pinpop.community.infrastructure.JdbcCommunityMaintenanceStore(runtimeJdbc()), transactions(), clock);
    }

    // ---- optional places and gate-only "not ready" (community-board-optional-places-and-availability) ----

    static String rawCreate(UUID request, String cardIds) {
        return "{\"requestId\":\"" + request + "\",\"topic\":\"FREE\",\"body\":\"x\",\"cardIds\":" + cardIds + "}";
    }

    static long count(String table) { return admin.sql("SELECT count(*) FROM pinpop." + table).query(Long.class).single(); }

    @Test void postsWithoutPlacesInEveryTopicSkipTheSharingPortAndHaveNoPlaceEndpoints() throws Exception {
        var ids = new ArrayList<String>();
        for (String topic : List.of("FOOD", "CAFE", "PLAY", "FREE")) {
            var created = json(post(user(), "/posts", create(UUID.randomUUID(), topic, topic + " 이야기")), 201).get("post");
            assertThat(created.get("places").size()).isZero();
            ids.add(created.get("postId").stringValue());
        }
        assertThat(ids).hasSize(4);
        assertThat(PLACES.calls).hasValue(0);
        assertThat(count("community_post_place")).isZero();
        var five = new UUID[5];
        for (int i = 0; i < 5; i++) five[i] = PLACES.card();
        assertThat(json(post(user(), "/posts", create(UUID.randomUUID(), "FOOD", "다섯 곳", five)), 201).get("post").get("places").size()).isEqualTo(5);
        var six = Arrays.copyOf(five, 6);
        six[5] = PLACES.card();
        var card = PLACES.card();
        for (String invalid : List.of(create(UUID.randomUUID(), "FREE", "x", six), create(UUID.randomUUID(), "FREE", "x", card, card),
                rawCreate(UUID.randomUUID(), "[null]"), rawCreate(UUID.randomUUID(), "null"), rawCreate(UUID.randomUUID(), "{}")))
            assertCode(post(owner, "/posts", invalid), 400, "INVALID_REQUEST");
        UUID viewer = user();
        var feed = json(get(viewer, "/posts"), 200).get("items");
        for (var item : feed) if (ids.contains(item.get("postId").stringValue())) assertThat(item.get("places").size()).isZero();
        String id = ids.getFirst();
        assertThat(json(get(viewer, "/posts/" + id), 200).get("post").get("places").size()).isZero();
        assertCode(post(viewer, "/posts/" + id + "/places/0/save", "{\"requestId\":\"" + UUID.randomUUID() + "\"}"), 404, "PLACE_NOT_FOUND");
        assertCode(get(viewer, "/posts/" + id + "/places/0/image"), 404, "PLACE_NOT_FOUND");
        // Editing never changes places: still none.
        UUID author = UUID.fromString(admin.sql("SELECT author_id::text FROM pinpop.community_post WHERE id=:id").param("id", UUID.fromString(id)).query(String.class).single());
        assertThat(json(put(author, "/posts/" + id, update(1, "CAFE", "고쳤어요")), 200).get("post").get("places").size()).isZero();
        assertThat(admin.sql("SELECT count(*) FROM pinpop.community_post_place WHERE post_id=:id").param("id", UUID.fromString(id)).query(Long.class).single()).isZero();
    }

    @Test void bestOnlyRanksPostsWithPlacesAndFillsFromTheNextCandidates() throws Exception {
        var week = com.pinpop.community.domain.BestWeek.of(Instant.now());
        UUID bare = user();
        ageOwnPosts(bare, "25 hours");
        String noPlace = json(post(bare, "/posts", create(UUID.randomUUID(), "FREE", "장소 없음")), 201).get("post").get("postId").stringValue();
        var withPlaces = List.of(story(user(), "FOOD"), story(user(), "CAFE"), story(user(), "PLAY"));
        for (int f = 0; f < 6; f++) like(noPlace, user(), week.start().plusSeconds(5));
        for (int i = 0; i < 3; i++) for (int f = 0; f < 3 - i; f++) like(withPlaces.get(i), user(), week.start().plusSeconds(10 + i));
        assertThat(ranked(bestService(new java.util.concurrent.atomic.AtomicLong()).best(owner))).containsExactlyElementsOf(withPlaces);
        for (var item : json(get(owner, "/best"), 200).get("items")) assertThat(item.get("post").get("places").size()).isPositive();
    }

    @Test void openGateFailuresDegradeReadsAndAnswerRetryableErrorsButNeverCommunityUnavailable() throws Exception {
        var registry = context.getBean(io.micrometer.core.instrument.MeterRegistry.class);
        var shown = PLACES.card();
        String id = json(post(owner, "/posts", create(UUID.randomUUID(), "FOOD", "실패 주입", shown)), 201).get("post").get("postId").stringValue();
        UUID viewer = user();
        json(post(viewer, "/posts/" + id + "/places/0/save", "{\"requestId\":\"" + UUID.randomUUID() + "\"}"), 200);
        like(id, user(), Instant.now());
        double projectionBefore = degraded(registry, "place_projection");
        // Projection failures (typed and unexpected) answer 200 with tombstones on every read.
        for (RuntimeException failure : List.of(new SharedPlaceUseCase.Rejected(SharedPlaceUseCase.Code.UNAVAILABLE), new IllegalStateException("boom"))) {
            PLACES.failures.put("project", failure);
            var detail = json(get(viewer, "/posts/" + id), 200).get("post").get("places").get(0);
            assertThat(detail.get("available").booleanValue()).isFalse();
            assertThat(detail.get("name").isNull()).isTrue();
            assertThat(detail.get("savedByMe").booleanValue()).isFalse();
            assertThat(json(get(viewer, "/posts"), 200).get("items").get(0).get("places").get(0).get("available").booleanValue()).isFalse();
            assertThat(get(viewer, "/best").statusCode()).isEqualTo(200);
        }
        PLACES.failures.clear();
        assertThat(degraded(registry, "place_projection")).isGreaterThanOrEqualTo(projectionBefore + 4);
        PLACES.failures.put("savedRefs", new SharedPlaceUseCase.Rejected(SharedPlaceUseCase.Code.UNAVAILABLE));
        var kept = json(get(viewer, "/posts/" + id), 200).get("post").get("places").get(0);
        assertThat(kept.get("available").booleanValue()).isTrue();
        assertThat(kept.get("name").stringValue()).isEqualTo("샘플");
        assertThat(kept.get("savedByMe").booleanValue()).isFalse();
        assertThat(names(kept)).containsExactly("position", "available", "name", "categoryLabel", "regionLabel", "thumbnailAvailable", "savedByMe");
        assertThat(degraded(registry, "place_saved")).isPositive();
        PLACES.failures.clear();
        assertThat(json(get(viewer, "/posts/" + id), 200).get("post").get("places").get(0).get("savedByMe").booleanValue()).isTrue();
        // Other server failures are 503 TEMPORARILY_UNAVAILABLE (retryable), typed or not.
        var unavailable = new SharedPlaceUseCase.Rejected(SharedPlaceUseCase.Code.UNAVAILABLE);
        PLACES.failures.put("resolveForAttachment", unavailable);
        assertRetryable(post(user(), "/posts", create(UUID.randomUUID(), "FOOD", "x", PLACES.card())));
        PLACES.failures.put("attachable", unavailable);
        assertRetryable(get(owner, "/attachable-places"));
        assertRetryable(get(owner, "/attachable-places?cardId=" + shown));
        PLACES.failures.put("saveShared", unavailable);
        assertRetryable(post(user(), "/posts/" + id + "/places/0/save", "{\"requestId\":\"" + UUID.randomUUID() + "\"}"));
        PLACES.failures.put("saveShared", new IllegalStateException("unexpected"));
        assertRetryable(post(user(), "/posts/" + id + "/places/0/save", "{\"requestId\":\"" + UUID.randomUUID() + "\"}"));
        PLACES.failures.put("representativeImage", unavailable);
        assertRetryable(get(viewer, "/posts/" + id + "/places/0/image"));
        PLACES.failures.clear();
        assertThat(registry.find("pinpop.community.operation").tag("operation", "place_save").tag("outcome", "temporarily_unavailable").timer()).isNotNull();
        assertThat(registry.find("pinpop.community.operation").tag("outcome", "community_unavailable").timers()).isEmpty();
        for (var meter : registry.find("pinpop.community.degraded").meters()) {
            assertThat(meter.getId().getTags()).hasSize(1);
            assertThat(meter.getId().getTag("reason")).isIn("author_lookup", "place_projection", "place_saved", "place_photo");
        }
    }

    static double degraded(io.micrometer.core.instrument.MeterRegistry registry, String reason) {
        var counter = registry.find("pinpop.community.degraded").tag("reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    static void assertRetryable(HttpResponse<String> response) {
        assertCode(response, 503, "TEMPORARILY_UNAVAILABLE");
        assertThat(JSON.readTree(response.body()).get("retryable").booleanValue()).isTrue();
    }

    @Test void concurrentReadsRightAfterWritingAllAnswerWhilePhotoLeasesAreSaturated() throws Exception {
        String id = json(post(owner, "/posts", create(UUID.randomUUID(), "FOOD", "방금 쓴 글", PLACES.card(), PLACES.card())), 201).get("post").get("postId").stringValue();
        PLACES.saturated = new java.util.concurrent.Semaphore(2);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
        try {
            var paths = List.of("/posts", "/best", "/posts/" + id, "/posts", "/best", "/posts/" + id);
            var start = new java.util.concurrent.CountDownLatch(1);
            var futures = new ArrayList<java.util.concurrent.Future<HttpResponse<String>>>();
            for (String path : paths) futures.add(pool.submit(() -> { start.await(); return get(owner, path); }));
            start.countDown();
            for (var future : futures) {
                var response = future.get(30, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            }
        } finally { pool.shutdownNow(); PLACES.saturated = null; }
    }

    /** Wraps the real My Home author port so a test can make {@code ensure} or {@code lookup} unavailable. */
    static final class SwitchableAuthors implements com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase {
        final com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase real =
            context.getBean(com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase.class);
        volatile boolean ensureDown;
        volatile boolean lookupDown;
        @Override public boolean ready() { return real.ready(); }
        @Override public Author ensure(UUID owner) { if (ensureDown) throw new Unavailable(); return real.ensure(owner); }
        @Override public Map<UUID, Author> lookup(Collection<UUID> owners) { if (lookupDown) throw new Unavailable(); return real.lookup(owners); }
    }

    static com.pinpop.community.application.service.CommunityPostService postService(SwitchableAuthors authors) {
        var jdbc = runtimeJdbc();
        return new com.pinpop.community.application.service.CommunityPostService(new com.pinpop.community.infrastructure.JdbcCommunityStore(jdbc),
            transactions(), authors, PLACES, com.pinpop.community.api.CommunityWire::created);
    }

    static com.pinpop.community.application.service.CommunitySocialService socialService(SwitchableAuthors authors) {
        var jdbc = runtimeJdbc();
        return new com.pinpop.community.application.service.CommunitySocialService(new com.pinpop.community.infrastructure.JdbcCommunityStore(jdbc),
            new com.pinpop.community.infrastructure.JdbcCommunitySocialStore(jdbc), transactions(), authors, PLACES,
            com.pinpop.community.api.CommunityWire::createdComment, System::nanoTime);
    }

    static void assertTemporarilyUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        org.assertj.core.api.Assertions.assertThatThrownBy(call).isInstanceOfSatisfying(com.pinpop.community.application.port.in.CommunityFailure.class,
            f -> assertThat(f.code()).isEqualTo(com.pinpop.community.application.port.in.CommunityFailure.Code.TEMPORARILY_UNAVAILABLE));
    }

    @Test void ensureFailureRejectsWritesWithoutRowsAndTheSameRequestLaterCreatesOnce() throws Exception {
        var authors = new SwitchableAuthors();
        var posts = postService(authors);
        UUID request = UUID.randomUUID();
        authors.ensureDown = true;
        assertTemporarilyUnavailable(() -> posts.create(owner, request, "FREE", "나중에 올라가요", List.of()));
        assertTemporarilyUnavailable(() -> posts.create(owner, UUID.randomUUID(), "FOOD", "장소 글", List.of(PLACES.card())));
        assertThat(count("community_post")).isZero();
        assertThat(count("community_request")).isZero();
        authors.ensureDown = false;
        var created = posts.create(owner, request, "FREE", "나중에 올라가요", List.of());
        assertThat(created.status()).isEqualTo(201);
        assertThat(posts.create(owner, request, "FREE", "나중에 올라가요", List.of()).body()).isEqualTo(created.body());
        assertThat(count("community_post")).isEqualTo(1);
        String postId = JSON.readTree(created.body()).get("post").get("postId").stringValue();
        var social = socialService(authors);
        UUID fan = user();
        UUID commentRequest = UUID.randomUUID();
        authors.ensureDown = true;
        assertTemporarilyUnavailable(() -> social.createComment(fan, UUID.fromString(postId), commentRequest, "좋아요"));
        assertThat(count("community_comment")).isZero();
        assertThat(count("community_request")).isEqualTo(1);
        authors.ensureDown = false;
        var comment = social.createComment(fan, UUID.fromString(postId), commentRequest, "좋아요");
        assertThat(social.createComment(fan, UUID.fromString(postId), commentRequest, "좋아요").body()).isEqualTo(comment.body());
        assertThat(count("community_comment")).isEqualTo(1);
    }

    @Test void authorLookupFailureRendersAnonymousEverywhereAndKeepsIsMe() throws Exception {
        UUID other = user();
        String id = story(other, "FOOD");
        json(post(owner, "/posts/" + id + "/comments", comment(UUID.randomUUID(), "댓글")), 201);
        var authors = new SwitchableAuthors();
        authors.lookupDown = true;
        var posts = postService(authors);
        var social = socialService(authors);
        UUID postId = UUID.fromString(id);
        String anonymous = com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase.ANONYMOUS;
        var mine = posts.detail(other, postId).post().author();
        assertThat(mine.displayName()).isEqualTo(anonymous);
        assertThat(mine.avatar()).isNull();
        assertThat(mine.me()).isTrue();
        assertThat(posts.detail(owner, postId).post().author().me()).isFalse();
        assertThat(posts.feed(owner, null, null).items()).allSatisfy(item -> assertThat(item.author().displayName()).isEqualTo(anonymous));
        assertThat(posts.update(other, postId, 1, "CAFE", "고침").post().author().displayName()).isEqualTo(anonymous);
        var comments = social.comments(owner, postId, null).items();
        assertThat(comments).singleElement().satisfies(c -> {
            assertThat(c.author().displayName()).isEqualTo(anonymous);
            assertThat(c.author().me()).isTrue();
        });
        like(id, user(), Instant.now());
        assertThat(social.best(owner).items()).allSatisfy(item -> assertThat(item.post().author().displayName()).isEqualTo(anonymous));
        var blocked = social.block(owner, postId, null);
        assertThat(blocked.displayName()).isEqualTo(anonymous);
        assertThat(social.blocks(owner, null).items()).singleElement().satisfies(b -> {
            assertThat(b.displayName()).isEqualTo(anonymous);
            assertThat(b.avatar()).isNull();
        });
        authors.lookupDown = false;
        assertThat(posts.detail(other, postId).post().author().displayName()).isNotEqualTo(anonymous).matches(".+ .+ #\\d{4}");
    }

    // ---- helpers ----

    static Set<String> namesOf(JsonNode node) { var result = new LinkedHashSet<String>(); node.propertyNames().forEach(result::add); return result; }
    static List<String> names(JsonNode node) { return List.copyOf(namesOf(node)); }

    static String create(UUID request, String topic, String body, UUID... cards) {
        var ids = new StringJoiner(",");
        for (UUID card : cards) ids.add("\"" + card + "\"");
        return "{\"requestId\":\"" + request + "\",\"topic\":\"" + topic + "\",\"body\":" + JSON.writeValueAsString(body) + ",\"cardIds\":[" + ids + "]}";
    }

    static String update(long revision, String topic, String body) {
        return "{\"expectedRevision\":" + revision + ",\"topic\":\"" + topic + "\",\"body\":" + JSON.writeValueAsString(body) + "}";
    }

    static void ageOwnPosts(UUID author) { ageOwnPosts(author, "2 minutes"); }

    static void ageOwnPosts(UUID author, String interval) {
        admin.sql("UPDATE pinpop.community_post SET created_at=created_at-cast(:i as interval) WHERE author_id=:a").param("i", interval).param("a", author).update();
    }

    static UUID user() {
        UUID id = UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.auth_users(id,status,created_at,updated_at) VALUES (:id,'ACTIVE',now(),now())").param("id", id).update();
        return id;
    }

    static JsonNode json(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return JSON.readTree(response.body());
    }

    static void assertCode(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(JSON.readTree(response.body()).get("code").stringValue()).isEqualTo(code);
    }

    static HttpResponse<String> get(UUID who, String path) throws Exception { return send(base, who, "GET", path, new byte[0], Map.of("Content-Type", "")); }
    static HttpResponse<String> delete(UUID who, String path) throws Exception { return send(base, who, "DELETE", path, new byte[0], Map.of("Content-Type", "")); }
    static HttpResponse<String> post(UUID who, String path, String body) throws Exception { return send(base, who, "POST", path, body.getBytes(StandardCharsets.UTF_8), Map.of()); }
    static HttpResponse<String> put(UUID who, String path, String body) throws Exception { return send(base, who, "PUT", path, body.getBytes(StandardCharsets.UTF_8), Map.of()); }

    static HttpRequest.Builder request(UUID who, String path) {
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15)).header("Authorization", "Bearer " + who);
    }

    static HttpResponse<String> send(String root, UUID who, String method, String path, byte[] body, Map<String, String> extra) throws Exception {
        var headers = new HashMap<String, String>();
        headers.put("Authorization", "Bearer " + who);
        headers.put("Content-Type", "application/json");
        headers.putAll(extra);
        var request = HttpRequest.newBuilder(URI.create(root + path)).timeout(Duration.ofSeconds(15))
            .method(method, body.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach((key, value) -> { if (!value.isEmpty()) request.header(key, value); });
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static String url() { return "jdbc:postgresql://127.0.0.1:" + postgres.getMappedPort(5432) + "/pinpop"; }

    static void migrate(int target) {
        try (var flyway = new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
            .withNetworkMode("container:" + postgres.getContainerId())
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()), "/flyway/sql")
            .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop", "-user=" + postgres.getUsername(),
                "-password=" + postgres.getPassword(), "-outOfOrder=false", "-cleanDisabled=true", "-target=" + target, "migrate")
            .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(120)))) {
            flyway.start();
        }
    }

    static void provision() throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")), "/tmp/provision.sql");
        var provisioned = postgres.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
        assertThat(provisioned.getExitCode()).withFailMessage(provisioned.getStderr()).isZero();
    }

    static ConfigurableApplicationContext startApi(Map<String, String> values) {
        return new SpringApplicationBuilder(PinpopBackendApplication.class, Stubs.class).web(WebApplicationType.SERVLET)
            .profiles("api", "test").run(values.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new));
    }

    static Map<String, String> properties(boolean community) {
        var values = new LinkedHashMap<String, String>();
        values.put("server.port", "0"); values.put("pinpop.auth.enabled", "true"); values.put("pinpop.auth.serving-enabled", "true");
        values.put("PINPOP_NATIVE_AUTH_ENABLED", "true"); values.put("pinpop.myhome.enabled", "true");
        values.put("pinpop.community.enabled", Boolean.toString(community));
        values.put("pinpop.auth.db.jdbc-url", url()); values.put("pinpop.auth.db.username", "pinpop_auth_runtime"); values.put("pinpop.auth.db.password", PASSWORD);
        values.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:18080"); values.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1"); values.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
        values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "test-admin-key");
        int marker = 1;
        for (String name : List.of("CREDENTIAL_DIGEST", "BINDING_HMAC", "LOGIN_ATTEMPT", "PII", "RETRY_ENVELOPE")) {
            byte[] material = new byte[32];
            Arrays.fill(material, (byte) marker++);
            values.put("PINPOP_AUTH_" + name + "_KEYS", "fixture=" + Base64.getUrlEncoder().withoutPadding().encodeToString(material));
            values.put("PINPOP_AUTH_" + name + "_ACTIVE_KID", "fixture");
        }
        values.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        return values;
    }

    @TestConfiguration(proxyBeanMethods = false) static class Stubs {
        @Bean @Primary ConnectionFactory rabbit() {
            var factory = mock(ConnectionFactory.class); when(factory.createConnection()).thenReturn(mock(Connection.class)); return factory;
        }
        @Bean @Primary ResolveSessionUseCase testNativeSessionResolver() {
            return command -> {
                String token = command.credential();
                if (token.equals("invalid")) throw new AuthSessionException(AuthSessionException.Code.AUTH_ACCESS_INVALID);
                UUID who;
                try { who = UUID.fromString(token); } catch (IllegalArgumentException special) { who = UUID.randomUUID(); }
                return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(who, UUID.randomUUID()), ResolveSessionUseCase.Channel.NATIVE,
                    ResolveSessionUseCase.State.ACTIVE, false);
            };
        }
        @Bean @Primary SharedPlaceUseCase testSharedPlaces() { return PLACES; }
    }

    /** In-memory sharing port: every card is its own public place in 서울 마포구 unless marked private or tombstoned. */
    static final class FakePlaces implements SharedPlaceUseCase {
        static final byte[] WEBP = "RIFF\0\0\0\0WEBPVP8 fake".getBytes(StandardCharsets.ISO_8859_1);
        final Map<UUID, UUID> places = new ConcurrentHashMap<>();
        final Set<UUID> privateCards = ConcurrentHashMap.newKeySet();
        final Set<UUID> tombstones = ConcurrentHashMap.newKeySet();
        final Map<UUID, Set<UUID>> saved = new ConcurrentHashMap<>();
        final java.util.concurrent.atomic.AtomicBoolean expireImages = new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        /** Failure injection per port method; null means healthy. */
        final Map<String, RuntimeException> failures = new ConcurrentHashMap<>();
        /** When set, projections need one of these two leases and fail UNAVAILABLE when saturated (the pre-fix photo failure). */
        volatile java.util.concurrent.Semaphore saturated;

        void reset() { places.clear(); privateCards.clear(); tombstones.clear(); saved.clear(); expireImages.set(false); calls.set(0); failures.clear(); saturated = null; }
        void call(String method) {
            calls.incrementAndGet();
            var failure = failures.get(method);
            if (failure != null) throw failure;
        }
        UUID card() { UUID card = UUID.randomUUID(); places.put(card, UUID.randomUUID()); return card; }
        UUID privateCard() { UUID card = card(); privateCards.add(card); return card; }
        void tombstone(UUID card) { tombstones.add(places.get(card)); }

        @Override public AttachablePage attachable(UUID owner, String cursor, long deadline) {
            call("attachable");
            return new AttachablePage(places.keySet().stream().map(card -> attachable(card)).toList(), null);
        }
        @Override public Optional<Attachable> attachableCard(UUID owner, UUID cardId, long deadline) {
            call("attachable");
            return places.containsKey(cardId) ? Optional.of(attachable(cardId)) : Optional.empty();
        }
        private Attachable attachable(UUID card) {
            boolean shareable = !privateCards.contains(card);
            return new Attachable(card, "샘플", "카페", "서울 마포구", false, shareable, shareable ? null : Reason.OWNER_PRIVATE);
        }
        @Override public List<PlaceRef> resolveForAttachment(UUID owner, List<UUID> cardIds, long deadline) {
            call("resolveForAttachment");
            return cardIds.stream().map(card -> {
                if (!places.containsKey(card) || privateCards.contains(card)) throw new Rejected(Code.NOT_SHAREABLE);
                return new PlaceRef(places.get(card));
            }).toList();
        }
        @Override public Map<PlaceRef, Projection> project(UUID viewer, Collection<PlaceRef> refs, long deadline) {
            call("project");
            var leases = saturated;
            if (leases != null) {
                if (!leases.tryAcquire()) throw new Rejected(Code.UNAVAILABLE);
                try { Thread.sleep(150); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                finally { leases.release(); }
            }
            var result = new LinkedHashMap<PlaceRef, Projection>();
            for (var ref : refs) result.put(ref, tombstones.contains(ref.placeId()) ? Projection.TOMBSTONE : new Projection(true, "샘플", "카페", "서울 마포구", true));
            return result;
        }
        @Override public Set<PlaceRef> savedRefs(UUID viewer, Collection<PlaceRef> refs, long deadline) {
            call("savedRefs");
            var mine = saved.getOrDefault(viewer, Set.of());
            return refs.stream().filter(ref -> mine.contains(ref.placeId())).collect(java.util.stream.Collectors.toSet());
        }
        @Override public Saved saveShared(UUID viewer, PlaceRef ref, String key, long deadline) {
            call("saveShared");
            if (tombstones.contains(ref.placeId())) throw new Rejected(Code.PLACE_UNAVAILABLE);
            boolean created = saved.computeIfAbsent(viewer, ignored -> ConcurrentHashMap.newKeySet()).add(ref.placeId());
            return new Saved(UUID.nameUUIDFromBytes((viewer + ":" + ref.placeId()).getBytes(StandardCharsets.UTF_8)), created);
        }
        @Override public Optional<Image> representativeImage(UUID viewer, PlaceRef ref, long deadline) {
            call("representativeImage");
            if (tombstones.contains(ref.placeId())) return Optional.empty();
            return Optional.of(new Image(WEBP, expireImages.get() ? Instant.now().minusSeconds(1) : Instant.now().plusSeconds(3600)));
        }
    }
}
