package com.pinpop.myhome.application.port.in;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.junit.jupiter.api.Assertions.*;

class MyHomeContractTest {
    private final UUID owner = UUID.randomUUID(), request = UUID.randomUUID();
    @Test void frameworkIndependentPublicPortsAndDomainKeepSeparateBoundaries() {
        var imported = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.pinpop.myhome");
        classes().that().resideInAPackage("com.pinpop.myhome.application.port.in..").should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "com.pinpop.myhome.application.port.in..").check(imported);
        classes().that().resideInAPackage("com.pinpop.myhome.domain..").should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "com.pinpop.myhome.domain..").check(imported);
    }
    @Test void typedRequestsEnforceSyntaxButPreserveUnknownBusinessIds() {
        var unknown = new MyHomeCommands.Purchase(owner, request, "accessory.old", "future", "old", 0, MyHomeModels.CatalogContract.MY_HOME_V3);
        assertEquals("accessory.old", unknown.itemId());
        for (long value : new long[]{-1, 2147483648L, Long.MAX_VALUE}) assertThrows(IllegalArgumentException.class,
            () -> new MyHomeCommands.Purchase(owner, request, "theme.sunny-forest", "my-home-v3", "acorn-v1:theme.sunny-forest", value, MyHomeModels.CatalogContract.MY_HOME_V3));
        for (String value : new String[]{"", "x".repeat(65), "한글", "body.\n", "a b"}) assertThrows(IllegalArgumentException.class,
            () -> new MyHomeCommands.Purchase(owner, request, value, "my-home-v3", "offer", 100, MyHomeModels.CatalogContract.MY_HOME_V3));
        assertThrows(IllegalArgumentException.class, () -> new MyHomeCommands.Attendance(owner, new UUID(0,0), MyHomeModels.CatalogContract.MY_HOME_V3));
        assertThrows(NullPointerException.class, () -> new MyHomeCommands.Attendance(null, request, MyHomeModels.CatalogContract.MY_HOME_V3));
        assertThrows(IllegalArgumentException.class, () -> new MyHomeCommands.QuestClaim(owner, request, "weekly.save", "2026-09-29", "acorn-v1", MyHomeModels.CatalogContract.MY_HOME_V3));
        assertEquals("once", new MyHomeCommands.QuestClaim(owner, request, "unknown", "once", "future", MyHomeModels.CatalogContract.MY_HOME_V3).periodKey());
        var selection = new MyHomeModels.Selection("body.acorn", null, new MyHomeModels.Home("theme.cozy", new MyHomeModels.Slots(null,null,null,null,null)));
        assertDoesNotThrow(() -> new MyHomeCommands.Customize(owner, request, "future", 9007199254740991L, selection, MyHomeModels.CatalogContract.MY_HOME_V3));
        assertThrows(IllegalArgumentException.class, () -> new MyHomeCommands.Customize(owner, request, "my-home-v3", 9007199254740992L, selection, MyHomeModels.CatalogContract.MY_HOME_V3));
        assertThrows(IllegalArgumentException.class, () -> new MyHomeModels.Wallet(2147483648L));
        assertThrows(NullPointerException.class, () -> new MyHomeCommands.Attendance(owner, request, null));
        assertEquals("my-home-v4", MyHomeModels.CatalogContract.MY_HOME_V4.version());
        assertEquals(29, MyHomeModels.CatalogContract.MY_HOME_V4.ownedLimit());
        assertEquals(23, MyHomeModels.CatalogContract.MY_HOME_V3.ownedLimit());
        var owned = java.util.stream.IntStream.range(0, 24).mapToObj(i -> "item." + i).toList();
        var customization = new MyHomeModels.Customization(0, selection);
        assertThrows(IllegalArgumentException.class, () -> new MyHomeModels.State(java.time.Instant.EPOCH, "my-home-v3", "acorn-v1",
            customization, new MyHomeModels.Wallet(0), owned, java.util.List.of(), MyHomeModels.PendingReason.NONE));
        assertDoesNotThrow(() -> new MyHomeModels.State(java.time.Instant.EPOCH, "my-home-v4", "acorn-v1",
            customization, new MyHomeModels.Wallet(0), owned, java.util.List.of(), MyHomeModels.PendingReason.NONE));
        assertThrows(IllegalArgumentException.class, () -> new MyHomeModels.State(java.time.Instant.EPOCH, "my-home-v5", "acorn-v1",
            customization, new MyHomeModels.Wallet(0), java.util.List.of(), java.util.List.of(), MyHomeModels.PendingReason.NONE));
    }
    @Test void failuresHaveOnlyTheirDeclaredDetails() {
        assertThrows(IllegalArgumentException.class, () -> new MyHomeFailure(MyHomeFailure.Code.REVISION_CONFLICT, null, null));
        assertThrows(IllegalArgumentException.class, () -> new MyHomeFailure(MyHomeFailure.Code.OFFER_CHANGED, null, null));
        assertTrue(new MyHomeFailure(MyHomeFailure.Code.BALANCE_LIMIT, null, null).retryable());
        assertFalse(new MyHomeFailure(MyHomeFailure.Code.ITEM_NOT_FOUND, null, null).retryable());
    }
}
