package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.myhome.bootstrap.MyHomeStorageIntegrationTest.*;
import static com.pinpop.myhome.bootstrap.MyHomeEconomyIntegrationTest.*;

import com.pinpop.myhome.application.service.author.CommunityAuthorService;
import com.pinpop.myhome.domain.HomeCatalog;
import com.pinpop.myhome.infrastructure.JdbcCommunityAuthorStore;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import com.pinpop.myhome.infrastructure.SecurePlaygroundRandom;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.databind.JsonNode;

/** One disposable database: the compatible server on V57, the same database migrated to V58
 * under the running server, then a restarted server. The existing app sends no catalog header. */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MyHomeOutfitCatalogIntegrationTest {
    static final Map<String, String> V4 = Map.of("X-PinPop-Home-Catalog", "my-home-v4");
    static final List<String> NEW = HomeCatalog.V4_OUTFIT_IDS;
    static UUID original; static UUID attendanceId; static int attendanceStatus; static byte[] attendanceBytes;

    @BeforeAll static void startOutfits() throws Exception {
        MyHomeStorageIntegrationTest.start(57);
        // Keep the onboarding/weekly claims of the existing economy regression.
        admin.sql("UPDATE pinpop.myhome_release SET quest_policy_started_at=clock_timestamp()+interval '1 day'").update();
    }
    @AfterAll static void stopOutfits() { MyHomeStorageIntegrationTest.stop(); }

    @Test @Order(1) void v57CompatibleServerKeepsV3AndRejectsEveryNewV4RequestWithoutEffects() throws Exception {
        assertThat(new MyHomeCatalogReadiness(jdbc).isReady()).isTrue();
        original = user();
        var home = json(get(original, ""));
        assertThat(home.get("catalogVersion").asString()).isEqualTo("my-home-v3");
        var catalog = json(get(original, "/catalog"));
        assertThat(catalog.get("catalogVersion").asString()).isEqualTo("my-home-v3");
        assertThat(catalog.get("offers").size()).isEqualTo(23);
        assertThat(offers(catalog)).doesNotContainAnyElementsOf(NEW);
        // The original v3 attendance receipt, replayed after V58 below.
        attendanceId = UUID.randomUUID();
        var attended = post(original, "/attendance", attendance(attendanceId));
        assertThat(attended.statusCode()).isEqualTo(200);
        attendanceStatus = attended.statusCode(); attendanceBytes = attended.body().getBytes(StandardCharsets.UTF_8);
        assertThat(balance(original)).isEqualTo(105);
        var before = economy(original);
        for (var response : List.of(send(original, "GET", "", new byte[0], V4), send(original, "GET", "/catalog", new byte[0], V4),
                v4(original, "POST", "/purchases", purchase(UUID.randomUUID(), "outfit.honey-bee", 120, "my-home-v4")),
                v4(original, "POST", "/attendance", attendance(UUID.randomUUID())),
                v4(original, "POST", "/quest-claims", claim(UUID.randomUUID(), "onboarding.check-in", "once")),
                v4(original, "PUT", "/customization", save(UUID.randomUUID(), "my-home-v4", 0, null, "theme.cozy")))) {
            assertThat(response.statusCode()).isEqualTo(503); assertCode(response, "HOME_UNAVAILABLE");
        }
        assertThat(economy(original)).isEqualTo(before);
        UUID untouched = user();
        assertThat(send(untouched, "GET", "", new byte[0], V4).statusCode()).isEqualTo(503);
        assertThat(v4(untouched, "POST", "/attendance", attendance(UUID.randomUUID())).statusCode()).isEqualTo(503);
        assertNoHomeRows(untouched);
        // V57 CHECKs still forbid every new ID even for a privileged writer.
        assertThatThrownBy(() -> admin.sql("INSERT INTO pinpop.myhome_inventory(owner_id,item_id) VALUES(:owner,'outfit.honey-bee')").param("owner", original).update())
            .hasMessageContaining("myhome_inventory_item");
        rejectsMalformedCatalogHeaders(original);
    }

    @Test @Order(2) void runningServerFollowsTheV58MigrationAndARestartedServerKeepsBothContracts() throws Exception {
        MyHomeStorageIntegrationTest.migrate(58);
        assertThat(admin.sql("SELECT catalog_version FROM pinpop.myhome_release WHERE singleton").query(String.class).single()).isEqualTo("my-home-v4");
        assertThat(constraint("myhome_account", "myhome_account_outfit")).contains("outfit.honey-bee").contains("outfit.lavender-lamb");
        assertThat(constraint("myhome_inventory", "myhome_inventory_item")).contains("outfit.peach-mochi").contains("theme.rainy-bookroom");
        assertThat(constraint("myhome_release", "myhome_release_contract")).contains("my-home-v4").doesNotContain("my-home-v3");
        assertThat(new MyHomeCatalogReadiness(jdbc).isReady()).isTrue();
        contracts(original);
        // Before any restart, the same server writes the new CHECK values: a v4 purchase and an explicit save of a new outfit.
        UUID running = user(); send(running, "GET", "", new byte[0], V4); setBalance(running, 125);
        var bought = v4(running, "POST", "/purchases", purchase(UUID.randomUUID(), "outfit.peach-mochi", 120, "my-home-v4"));
        assertThat(bought.statusCode()).isEqualTo(200); assertThat(json(bought).get("chargedAmount").intValue()).isEqualTo(120);
        assertThat(v4(running, "PUT", "/customization", save(UUID.randomUUID(), "my-home-v4", 0, "outfit.peach-mochi", "theme.cozy")).statusCode())
            .isEqualTo(200);
        assertThat(outfit(json(send(running, "GET", "", new byte[0], V4)))).isEqualTo("outfit.peach-mochi");
        assertThat(outfit(json(get(running, "")))).isNull();
        assertThat(balance(running)).isEqualTo(5);
        context.close();
        context = startApi(properties());
        jdbc = context.getBean("authJdbcClient", JdbcClient.class);
        base = "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port") + "/api/v1/me/home";
        assertThat(new MyHomeCatalogReadiness(jdbc).isReady()).isTrue();
        contracts(original);
        // An incomplete combination (V58 history with a v3 release) refuses changes on a running server.
        admin.sql("ALTER TABLE pinpop.myhome_release DROP CONSTRAINT myhome_release_contract").update();
        admin.sql("UPDATE pinpop.myhome_release SET catalog_version='my-home-v3'").update();
        try {
            assertThat(new MyHomeCatalogReadiness(jdbc).isReady()).isFalse();
            var before = economy(original);
            assertThat(post(original, "/attendance", attendance(UUID.randomUUID())).statusCode()).isEqualTo(503);
            assertThat(v4(original, "POST", "/attendance", attendance(UUID.randomUUID())).statusCode()).isEqualTo(503);
            assertThat(economy(original)).isEqualTo(before);
        } finally {
            admin.sql("UPDATE pinpop.myhome_release SET catalog_version='my-home-v4'").update();
            admin.sql("ALTER TABLE pinpop.myhome_release ADD CONSTRAINT myhome_release_contract CHECK (singleton AND catalog_version = 'my-home-v4' AND economy_version = 'acorn-v1')").update();
        }
        assertThat(new MyHomeCatalogReadiness(jdbc).isReady()).isTrue();
    }

    @Test @Order(3) void eachNewOutfitIsSoldOnceForOneHundredTwentyAndOnlyAnExplicitSaveEquipsIt() throws Exception {
        var catalog = json(send(original, "GET", "/catalog", new byte[0], V4));
        assertThat(catalog.get("catalogVersion").asString()).isEqualTo("my-home-v4");
        assertThat(catalog.get("offers").size()).isEqualTo(29);
        assertThat(offers(catalog).subList(18, 24)).isEqualTo(NEW);
        int purchasable = 0; for (var offer : catalog.get("offers")) if (offer.get("purchasable").booleanValue()) purchasable++;
        assertThat(purchasable).isEqualTo(27);
        for (String id : NEW) {
            var offer = catalog.get("offers").get(18 + NEW.indexOf(id));
            assertThat(offer.get("category").asString()).isEqualTo("OUTFIT"); assertThat(offer.get("slot").asString()).isEqualTo("outfit");
            assertThat(offer.get("price").intValue()).isEqualTo(120); assertThat(offer.get("offerVersion").asString()).isEqualTo("acorn-v1:" + id);
            UUID owner = user(); send(owner, "GET", "", new byte[0], V4); setBalance(owner, 125);
            assertCode(v4(owner, "PUT", "/customization", save(UUID.randomUUID(), "my-home-v4", 0, id, "theme.cozy")), "ITEM_NOT_OWNED");
            var v3Attempt = post(owner, "/purchases", purchase(UUID.randomUUID(), id, 120, "my-home-v3"));
            assertThat(v3Attempt.statusCode()).isEqualTo(404); assertCode(v3Attempt, "ITEM_NOT_FOUND");
            UUID request = UUID.randomUUID(); String body = purchase(request, id, 120, "my-home-v4");
            var bought = v4(owner, "POST", "/purchases", body);
            assertThat(bought.statusCode()).isEqualTo(200);
            var result = json(bought);
            assertThat(result.get("outcome").asString()).isEqualTo("PURCHASED"); assertThat(result.get("chargedAmount").intValue()).isEqualTo(120);
            assertThat(result.get("home").get("catalogVersion").asString()).isEqualTo("my-home-v4");
            assertThat(owned(result.get("home"))).containsExactlyInAnyOrder("body.acorn", "theme.cozy", id);
            assertThat(result.get("home").get("customization").get("selection").get("outfitId").isNull()).isTrue();
            assertThat(balance(owner)).isEqualTo(5); assertThat(revision(owner)).isZero(); assertThat(count("ledger", owner)).isEqualTo(2);
            assertThat(v4(owner, "POST", "/purchases", body).body()).isEqualTo(bought.body());
            var again = json(v4(owner, "POST", "/purchases", purchase(UUID.randomUUID(), id, 120, "my-home-v4")));
            assertThat(again.get("outcome").asString()).isEqualTo("ALREADY_OWNED"); assertThat(again.get("chargedAmount").intValue()).isZero();
            assertThat(balance(owner)).isEqualTo(5); assertThat(count("ledger", owner)).isEqualTo(2); assertThat(count("inventory", owner)).isEqualTo(3);
            var saved = v4(owner, "PUT", "/customization", save(UUID.randomUUID(), "my-home-v4", 0, id, "theme.cozy"));
            assertThat(saved.statusCode()).isEqualTo(200);
            assertThat(json(saved).get("customization").get("selection").get("outfitId").asString()).isEqualTo(id);
            assertThat(outfit(json(send(owner, "GET", "", new byte[0], V4)))).isEqualTo(id);
            var legacy = json(get(owner, ""));
            assertThat(outfit(legacy)).isNull(); assertThat(owned(legacy)).doesNotContain(id);
            assertThat(legacy.get("wallet").get("balance").longValue()).isEqualTo(5);
        }
    }

    @Test @Order(4) void oldAndNewAppsShareOneAccountWhileEachSeesOnlyItsOwnCatalog() throws Exception {
        UUID owner = user(); send(owner, "GET", "", new byte[0], V4); setBalance(owner, 400);
        UUID honey = UUID.randomUUID(); String honeyBody = purchase(honey, "outfit.honey-bee", 120, "my-home-v4");
        var bought = v4(owner, "POST", "/purchases", honeyBody);
        assertThat(bought.statusCode()).isEqualTo(200);
        assertThat(v4(owner, "PUT", "/customization", save(UUID.randomUUID(), "my-home-v4", 0, "outfit.honey-bee", "theme.cozy")).statusCode()).isEqualTo(200);
        var legacy = json(get(owner, ""));
        assertThat(legacy.get("catalogVersion").asString()).isEqualTo("my-home-v3");
        assertThat(legacy.get("wallet").get("balance").longValue()).isEqualTo(280);
        assertThat(outfit(legacy)).isNull(); assertThat(owned(legacy)).containsExactlyInAnyOrder("body.acorn", "theme.cozy");
        assertThat(legacy.get("customization").get("revision").longValue()).isEqualTo(1);
        // The existing app buys and saves only a theme with its v3 'none' outfit at the same revision.
        assertThat(post(owner, "/purchases", purchase(UUID.randomUUID(), "theme.sunny-forest", 100, "my-home-v3")).statusCode()).isEqualTo(200);
        var themed = put(owner, save(UUID.randomUUID(), "my-home-v3", 1, null, "theme.sunny-forest"));
        assertThat(themed.statusCode()).isEqualTo(200);
        assertThat(json(themed).get("customization").get("selection").get("outfitId").isNull()).isTrue();
        assertThat(admin.sql("SELECT outfit_id||'|'||theme_id||'|'||revision FROM pinpop.myhome_account WHERE owner_id=:owner").param("owner", owner)
            .query(String.class).single()).isEqualTo("outfit.honey-bee|theme.sunny-forest|2");
        var relogin = json(send(owner, "GET", "", new byte[0], V4));
        assertThat(outfit(relogin)).isEqualTo("outfit.honey-bee");
        assertThat(relogin.get("customization").get("selection").get("home").get("themeId").asString()).isEqualTo("theme.sunny-forest");
        assertThat(owned(relogin)).contains("outfit.honey-bee", "theme.sunny-forest");
        // Stale revisions use the existing conflict path, each rendered in its own contract.
        var staleV3 = put(owner, save(UUID.randomUUID(), "my-home-v3", 1, null, "theme.cozy"));
        assertCode(staleV3, "REVISION_CONFLICT");
        assertThat(json(staleV3).get("currentCustomization").get("revision").longValue()).isEqualTo(2);
        assertThat(json(staleV3).get("currentCustomization").get("selection").get("outfitId").isNull()).isTrue();
        var staleV4 = v4(owner, "PUT", "/customization", save(UUID.randomUUID(), "my-home-v4", 1, null, "theme.cozy"));
        assertCode(staleV4, "REVISION_CONFLICT");
        assertThat(json(staleV4).get("currentCustomization").get("selection").get("outfitId").asString()).isEqualTo("outfit.honey-bee");
        // Explicitly choosing an existing outfit in the old app replaces the hidden one in both apps.
        assertThat(post(owner, "/purchases", purchase(UUID.randomUUID(), "outfit.clover-frog", 120, "my-home-v3")).statusCode()).isEqualTo(200);
        assertThat(put(owner, save(UUID.randomUUID(), "my-home-v3", 2, "outfit.clover-frog", "theme.sunny-forest")).statusCode()).isEqualTo(200);
        assertThat(outfit(json(get(owner, "")))).isEqualTo("outfit.clover-frog");
        assertThat(outfit(json(send(owner, "GET", "", new byte[0], V4)))).isEqualTo("outfit.clover-frog");
        var settled = economy(owner);
        assertThat(balance(owner)).isEqualTo(60);
        // Retrying the same purchase never charges again; the same key in the other contract is a reuse.
        assertThat(v4(owner, "POST", "/purchases", honeyBody).body()).isEqualTo(bought.body());
        assertCode(post(owner, "/purchases", honeyBody), "IDEMPOTENCY_KEY_REUSED");
        UUID claim = UUID.randomUUID(); post(owner, "/attendance", attendance(UUID.randomUUID()));
        var claimed = v4(owner, "POST", "/quest-claims", claim(claim, "onboarding.check-in", "once"));
        assertThat(json(claimed).get("amount").intValue()).isEqualTo(10);
        assertThat(v4(owner, "POST", "/quest-claims", claim(claim, "onboarding.check-in", "once")).body()).isEqualTo(claimed.body());
        assertCode(post(owner, "/quest-claims", claim(claim, "onboarding.check-in", "once")), "IDEMPOTENCY_KEY_REUSED");
        assertThat(balance(owner)).isEqualTo(75); assertThat(count("ledger", owner)).isEqualTo(settled.get("ledger") + 2);
        // Public avatars keep the actual ID; the existing app keeps its placeholder for an unknown one.
        assertThat(v4(owner, "PUT", "/customization", save(UUID.randomUUID(), "my-home-v4", 3, "outfit.honey-bee", "theme.sunny-forest")).statusCode()).isEqualTo(200);
        var manager = context.getBean(JdbcTransactionManager.class);
        var authors = new CommunityAuthorService(() -> true, new JdbcMyHomeStore(jdbc, terminal -> new byte[0]), new JdbcCommunityAuthorStore(jdbc),
            new MyHomeEconomicTransactions(manager), new SecurePlaygroundRandom());
        var author = authors.ensure(owner);
        assertThat(author.bodyId()).isEqualTo("body.acorn"); assertThat(author.outfitId()).isEqualTo("outfit.honey-bee");
        assertThat(authors.lookup(List.of(owner)).get(owner).outfitId()).isEqualTo("outfit.honey-bee");
    }

    @Test @Order(5) void originalV3AttendanceReceiptReplaysOnlyInItsOwnContractAfterV58() throws Exception {
        var before = economy(original);
        String receipt = receipt(original, attendanceId);
        var replay = post(original, "/attendance", attendance(attendanceId));
        assertThat(replay.statusCode()).isEqualTo(attendanceStatus);
        assertThat(replay.body().getBytes(StandardCharsets.UTF_8)).isEqualTo(attendanceBytes);
        var crossed = v4(original, "POST", "/attendance", attendance(attendanceId));
        assertThat(crossed.statusCode()).isEqualTo(409); assertCode(crossed, "IDEMPOTENCY_KEY_REUSED");
        assertThat(economy(original)).isEqualTo(before); assertThat(receipt(original, attendanceId)).isEqualTo(receipt);
        var fresh = json(v4(original, "POST", "/attendance", attendance(UUID.randomUUID())));
        assertThat(fresh.get("outcome").asString()).isEqualTo("ALREADY_GRANTED"); assertThat(fresh.get("amount").intValue()).isZero();
        assertThat(fresh.get("home").get("catalogVersion").asString()).isEqualTo("my-home-v4");
        assertThat(balance(original)).isEqualTo(105);
        // The existing app still claims its earned quest on V58, once, in its own contract.
        UUID claimed = UUID.randomUUID();
        var paid = post(original, "/quest-claims", claim(claimed, "onboarding.check-in", "once"));
        assertThat(paid.statusCode()).isEqualTo(200);
        assertThat(json(paid).get("outcome").asString()).isEqualTo("CLAIMED"); assertThat(json(paid).get("amount").intValue()).isEqualTo(10);
        assertThat(json(paid).get("home").get("catalogVersion").asString()).isEqualTo("my-home-v3");
        assertThat(post(original, "/quest-claims", claim(claimed, "onboarding.check-in", "once")).body()).isEqualTo(paid.body());
        assertCode(v4(original, "POST", "/quest-claims", claim(claimed, "onboarding.check-in", "once")), "IDEMPOTENCY_KEY_REUSED");
        assertThat(balance(original)).isEqualTo(115);
    }

    @Test @Order(6) void catalogHeaderAndBodyDisagreementIsRejectedWithoutAnyWrite() throws Exception {
        UUID owner = user(); get(owner, ""); setBalance(owner, 300);
        var before = economy(owner);
        for (var response : List.of(
                v4(owner, "POST", "/purchases", purchase(UUID.randomUUID(), "theme.sunny-forest", 100, "my-home-v3")),
                post(owner, "/purchases", purchase(UUID.randomUUID(), "theme.sunny-forest", 100, "my-home-v4")),
                v4(owner, "PUT", "/customization", save(UUID.randomUUID(), "my-home-v3", 0, null, "theme.cozy")),
                put(owner, save(UUID.randomUUID(), "my-home-v4", 0, null, "theme.cozy")))) {
            assertThat(response.statusCode()).isEqualTo(409); assertCode(response, "CATALOG_VERSION_UNSUPPORTED");
        }
        assertThat(economy(owner)).isEqualTo(before); assertThat(revision(owner)).isZero();
        rejectsMalformedCatalogHeaders(owner);
        // The quest policy header remains independent of the catalog header.
        var current = json(send(owner, "GET", "", new byte[0], Map.of("X-PinPop-Home-Catalog", "my-home-v4", "X-PinPop-Quest-Policy", "daily-weekly-current-v3")));
        assertThat(current.get("catalogVersion").asString()).isEqualTo("my-home-v4"); assertThat(current.get("quests").size()).isEqualTo(6);
        assertThat(json(send(owner, "GET", "", new byte[0], Map.of("X-PinPop-Quest-Policy", "daily-weekly-current-v3"))).get("catalogVersion").asString()).isEqualTo("my-home-v3");
    }

    static void rejectsMalformedCatalogHeaders(UUID owner) throws Exception {
        var before = economy(owner);
        for (String value : List.of("my-home-v3", "MY-HOME-V4", "my-home-v4, my-home-v4", "", "my-home-v5")) {
            assertThat(send(owner, "GET", "", new byte[0], Map.of("X-PinPop-Home-Catalog", value)).statusCode()).as(value).isEqualTo(400);
            assertThat(send(owner, "POST", "/attendance", attendance(UUID.randomUUID()).getBytes(StandardCharsets.UTF_8),
                Map.of("X-PinPop-Home-Catalog", value)).statusCode()).as(value).isEqualTo(400);
        }
        var duplicate = java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/catalog")).GET()
            .header("Authorization", "Bearer " + owner).header("X-PinPop-Home-Catalog", "my-home-v4").header("X-PinPop-Home-Catalog", "my-home-v4").build();
        assertThat(HTTP.send(duplicate, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
        assertThat(economy(owner)).isEqualTo(before);
    }
    static void contracts(UUID owner) throws Exception {
        var v3 = json(get(owner, "")); var v4 = json(send(owner, "GET", "", new byte[0], V4));
        assertThat(v3.get("catalogVersion").asString()).isEqualTo("my-home-v3"); assertThat(v4.get("catalogVersion").asString()).isEqualTo("my-home-v4");
        assertThat(v4.get("wallet")).isEqualTo(v3.get("wallet")); assertThat(v4.get("customization")).isEqualTo(v3.get("customization"));
        assertThat(json(get(owner, "/catalog")).get("offers").size()).isEqualTo(23);
        assertThat(json(send(owner, "GET", "/catalog", new byte[0], V4)).get("offers").size()).isEqualTo(29);
    }
    static HttpResponse<String> v4(UUID owner, String method, String path, String body) throws Exception {
        return send(owner, method, path, body.getBytes(StandardCharsets.UTF_8), V4);
    }
    static String purchase(UUID id, String item, int price, String catalog) {
        return MyHomeEconomyIntegrationTest.purchase(id, item, price).replace("\"my-home-v3\"", "\"" + catalog + "\"");
    }
    static String save(UUID id, String catalog, long revision, String outfit, String theme) {
        return body(id, revision).replace("\"my-home-v3\"", "\"" + catalog + "\"")
            .replace("\"outfitId\":null", "\"outfitId\":" + (outfit == null ? "null" : "\"" + outfit + "\"")).replace("theme.cozy", theme);
    }
    static JsonNode json(HttpResponse<String> response) { return JSON.readTree(response.body()); }
    static List<String> offers(JsonNode catalog) {
        var result = new ArrayList<String>(); for (var offer : catalog.get("offers")) result.add(offer.get("itemId").asString()); return result;
    }
    static List<String> owned(JsonNode home) {
        var result = new ArrayList<String>(); for (var id : home.get("ownedItemIds")) result.add(id.asString()); return result;
    }
    static String outfit(JsonNode home) {
        var value = home.get("customization").get("selection").get("outfitId"); return value.isNull() ? null : value.asString();
    }
    static String constraint(String table, String name) {
        return admin.sql("SELECT pg_get_constraintdef(oid,true) FROM pg_constraint WHERE conrelid=to_regclass(:table) AND conname=:name")
            .param("table", "pinpop." + table).param("name", name).query(String.class).single();
    }
    static String receipt(UUID owner, UUID id) {
        return admin.sql("SELECT operation||'|'||body_digest||'|'||terminal_status||'|'||encode(terminal_body,'hex') FROM pinpop.myhome_request WHERE owner_id=:owner AND request_id=:id")
            .param("owner", owner).param("id", id).query(String.class).single();
    }
    /** Every economic row count plus the wallet balance, compared before/after rejected requests. */
    static Map<String, Long> economy(UUID owner) {
        var result = new LinkedHashMap<String, Long>();
        for (String table : List.of("account", "wallet", "inventory", "ledger", "activity", "daily_reward", "quest", "request")) result.put(table, count(table, owner));
        result.put("balance", admin.sql("SELECT coalesce(max(balance),-1) FROM pinpop.myhome_wallet WHERE owner_id=:owner").param("owner", owner).query(Long.class).single());
        result.put("revision", admin.sql("SELECT coalesce(max(revision),-1) FROM pinpop.myhome_account WHERE owner_id=:owner").param("owner", owner).query(Long.class).single());
        return result;
    }
}
