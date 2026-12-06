package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.myhome.bootstrap.MyHomeStorageIntegrationTest.*;
import static com.pinpop.myhome.bootstrap.MyHomeEconomyIntegrationTest.*;
import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.service.*;
import com.pinpop.myhome.domain.AcornPolicy;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;

/** Actual V43 database and HTTP purchase, explicit selection and frozen-v2 replay. */
class MyHomeThemeCatalogIntegrationTest {
    UUID owner;
    @BeforeAll static void startThemes() throws Exception { MyHomeStorageIntegrationTest.start(); }
    @AfterAll static void stopThemes() { MyHomeStorageIntegrationTest.stop(); }
    @BeforeEach void seed() {
        admin.sql("UPDATE pinpop.myhome_release SET quest_policy_started_at=clock_timestamp()+interval '1 day'").update();
        admin.sql("DELETE FROM pinpop.auth_users").update(); owner=user();
    }
    @Test void bothNewThemesCost100AndRequireExplicitOwnedSelectionSave() throws Exception {
        for(String theme:List.of("theme.cozy-attic","theme.rainy-bookroom")) {
            owner=user(); get(owner,"");
            assertCode(put(owner,body(UUID.randomUUID(),0).replace("theme.cozy",theme)),"ITEM_NOT_OWNED");
            var bought=post(owner,"/purchases",purchase(UUID.randomUUID(),theme,100));
            assertThat(bought.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(bought.body()).path("chargedAmount").intValue()).isEqualTo(100);
            assertThat(balance(owner)).isZero(); assertThat(revision(owner)).isZero();
            assertThat(JSON.readTree(get(owner,"").body()).path("customization").path("selection").path("home").path("themeId").asString()).isEqualTo("theme.cozy");
            var duplicate=post(owner,"/purchases",purchase(UUID.randomUUID(),theme,100));
            assertThat(JSON.readTree(duplicate.body()).path("outcome").asString()).isEqualTo("ALREADY_OWNED");
            assertThat(JSON.readTree(duplicate.body()).path("chargedAmount").intValue()).isZero();
            assertThat(put(owner,body(UUID.randomUUID(),0).replace("theme.cozy",theme)).statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(get(owner,"").body()).path("customization").path("selection").path("home").path("themeId").asString()).isEqualTo(theme);
            assertThat(revision(owner)).isEqualTo(1); assertThat(count("inventory",owner)).isEqualTo(3);assertThat(count("ledger",owner)).isEqualTo(2);
            String other=theme.equals("theme.cozy-attic")?"theme.rainy-bookroom":"theme.cozy-attic";
            assertCode(post(owner,"/purchases",purchase(UUID.randomUUID(),other,100)),"INSUFFICIENT_BALANCE");
        }
    }
    @Test void v2ReceiptReplaysExactBytesBeforeCatalogCheckAndHasNoAdditionalEffects() throws Exception {
        get(owner,""); UUID id=UUID.randomUUID();
        var original=MyHomeEconomyService.request(owner,id,AcornPolicy.Operation.PURCHASE,com.pinpop.myhome.domain.HomeCatalog.Contract.V3,"theme.sunny-forest","my-home-v2","acorn-v1:theme.sunny-forest","100");
        String wire=purchase(id,"theme.sunny-forest",100).replace("my-home-v3","my-home-v2");
        String oldHome=get(owner,"").body().replace("my-home-v3","my-home-v2");
        byte[] bytes=("{\"requestId\":\""+id+"\",\"outcome\":\"PURCHASED\",\"chargedAmount\":100,\"home\":"+oldHome+"}").getBytes(StandardCharsets.UTF_8);
        receipt(id,"PURCHASE",original.canonicalBodyDigest(),bytes);
        for(int attempt=0;attempt<2;attempt++)assertThat(post(owner,"/purchases",wire).body().getBytes(StandardCharsets.UTF_8)).isEqualTo(bytes);
        assertCode(post(owner,"/purchases",wire.replace(id.toString(),UUID.randomUUID().toString())),"CATALOG_VERSION_UNSUPPORTED");
        assertCode(post(owner,"/purchases",wire.replace("expectedPrice\":100","expectedPrice\":99")),"IDEMPOTENCY_KEY_REUSED");
        UUID saved=UUID.randomUUID();var selection=command(owner,saved,0).selection();
        var customize=new MyHomeCommands.Customize(owner,saved,"my-home-v2",0,selection,MyHomeModels.CatalogContract.MY_HOME_V3);
        byte[] savedBytes=("{\"requestId\":\""+saved+"\",\"outcome\":\"SAVED\",\"customization\":{\"revision\":1,\"selection\":"+JSON.writeValueAsString(selection)+"}}").getBytes(StandardCharsets.UTF_8);
        receipt(saved,"CUSTOMIZATION",MyHomeStorageService.digest(customize),savedBytes);
        String savedWire=body(saved,0).replace("my-home-v3","my-home-v2");
        assertThat(put(owner,savedWire).body().getBytes(StandardCharsets.UTF_8)).isEqualTo(savedBytes);
        assertCode(put(owner,savedWire.replace(saved.toString(),UUID.randomUUID().toString())),"CATALOG_VERSION_UNSUPPORTED");
        assertThat(balance(owner)).isEqualTo(100);assertThat(revision(owner)).isZero();
        assertThat(count("inventory",owner)).isEqualTo(2);assertThat(count("ledger",owner)).isEqualTo(1);
    }
    void receipt(UUID id,String operation,String digest,byte[] bytes){
        admin.sql("INSERT INTO pinpop.myhome_request(owner_id,request_id,operation,body_digest,terminal_status,terminal_body) VALUES(:owner,:id,:operation,:digest,200,:body)")
            .param("owner",owner).param("id",id).param("operation",operation).param("digest",digest).param("body",bytes).update();
    }
}
