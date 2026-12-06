package com.pinpop.myhome.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.myhome.application.port.in.MyHomeCommands;
import com.pinpop.myhome.application.port.in.MyHomeModels;
import com.pinpop.myhome.domain.AcornPolicy;
import com.pinpop.myhome.domain.HomeCatalog;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Golden receipt digests. The v3 values were computed from the pre-V58 server's length-framed SHA-256
 * (before the v4 contract existed), so every receipt it stored keeps replaying for an existing app.
 * The v4 values bind the contract and therefore never collide with a v3 receipt for the same key.
 */
class MyHomeReceiptDigestCompatibilityTest {
    static final UUID OWNER = UUID.fromString("58000000-0000-4000-8000-000000000001");
    static final UUID ID = UUID.fromString("58000000-0000-4000-8000-000000000002");

    static String economy(AcornPolicy.Operation operation, HomeCatalog.Contract contract, String... values) {
        return MyHomeEconomyService.request(OWNER, ID, operation, contract, values).canonicalBodyDigest();
    }
    static String customize(String catalogVersion, String outfitId, MyHomeModels.CatalogContract contract) {
        var selection = new MyHomeModels.Selection("body.acorn", outfitId,
            new MyHomeModels.Home("theme.cozy", new MyHomeModels.Slots(null, null, null, null, null)));
        return MyHomeStorageService.digest(new MyHomeCommands.Customize(OWNER, ID, catalogVersion, 0, selection, contract));
    }

    @Test void v3ReceiptsKeepThePreV58DigestBytes() {
        assertThat(economy(AcornPolicy.Operation.ATTENDANCE, HomeCatalog.Contract.V3))
            .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        assertThat(economy(AcornPolicy.Operation.PURCHASE, HomeCatalog.Contract.V3,
                "theme.sunny-forest", "my-home-v3", "acorn-v1:theme.sunny-forest", "100"))
            .isEqualTo("d7e55f30e3d28a7cdb1d33662892c634a10b875517791ce83bf9b827229c716c");
        assertThat(economy(AcornPolicy.Operation.QUEST_CLAIM, HomeCatalog.Contract.V3, "onboarding.check-in", "once", "acorn-v1"))
            .isEqualTo("88b2052a0ca3c15a3ddd4ac516fbce48e24f3ccefa7353fdb26cca9cf2519004");
        assertThat(customize("my-home-v3", null, MyHomeModels.CatalogContract.MY_HOME_V3))
            .isEqualTo("c3592d3dc48c57c21b9283a70a15aa9a769b10d313a25e845424c45dd7c705a8");
    }

    @Test void v4ReceiptsBindTheirContractAndDifferFromV3() {
        String attendance = economy(AcornPolicy.Operation.ATTENDANCE, HomeCatalog.Contract.V4);
        assertThat(attendance).isEqualTo("9bcf5a60abf9f86b6eac823d53b2720c3dcca286f495c24dab358c4bd6b955b2")
            .isNotEqualTo(economy(AcornPolicy.Operation.ATTENDANCE, HomeCatalog.Contract.V3));
        assertThat(economy(AcornPolicy.Operation.PURCHASE, HomeCatalog.Contract.V4,
                "outfit.honey-bee", "my-home-v4", "acorn-v1:outfit.honey-bee", "120"))
            .isEqualTo("71e89e8414f6ebf820f2726e3bcade15de378f801ebcfe19421debb4a20627c8");
        assertThat(customize("my-home-v4", "outfit.honey-bee", MyHomeModels.CatalogContract.MY_HOME_V4))
            .isEqualTo("76c5c43b0611a21cbb9eaa3c8027aefc3dfa1c344e50b9159ecaf0941cb2fa1a");
    }
}
