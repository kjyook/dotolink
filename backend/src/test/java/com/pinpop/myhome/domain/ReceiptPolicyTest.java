package com.pinpop.myhome.domain;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ReceiptPolicyTest {
    @Test void lockedReplayWinsOverNewBusinessRulesAndPreservesEntireTerminalSnapshot() {
        var request = new ReceiptPolicy.Request(UUID.randomUUID(), UUID.randomUUID(), AcornPolicy.Operation.PURCHASE, "a".repeat(64));
        // Synthetic opaque snapshots stand for future adapter-owned exact status/body; no DB claim.
        for (String snapshot : new String[] {"201:original-success", "409:original-insufficient-balance", "404:original-item-not-found"}) {
            var receipt = new ReceiptPolicy.Receipt<>(request, snapshot);
            var decision = ReceiptPolicy.afterOwnerLock(request, receipt);
            assertEquals(ReceiptPolicy.Action.REPLAY, decision.action()); assertSame(snapshot, decision.terminalSnapshot());
            var changed = new ReceiptPolicy.Request(request.ownerId(), request.requestId(), request.operation(), "b".repeat(64));
            assertEquals(ReceiptPolicy.Action.KEY_REUSED, ReceiptPolicy.afterOwnerLock(changed, receipt).action());
            var crossOperation = new ReceiptPolicy.Request(request.ownerId(), request.requestId(), AcornPolicy.Operation.QUEST_CLAIM, request.canonicalBodyDigest());
            assertEquals(ReceiptPolicy.Action.KEY_REUSED, ReceiptPolicy.afterOwnerLock(crossOperation, receipt).action());
            assertSame(snapshot, receipt.terminalSnapshot());
        }
        assertEquals(ReceiptPolicy.Action.EXECUTE_NEW, ReceiptPolicy.afterOwnerLock(request, null).action()); // rollback/nonterminal has no receipt
        assertEquals("ACCOUNT_LIFETIME", ReceiptPolicy.RETENTION);
    }
    @Test void lookupCannotReplayAnotherOwnerOrRequest() {
        var request = new ReceiptPolicy.Request(UUID.randomUUID(), UUID.randomUUID(), AcornPolicy.Operation.CUSTOMIZATION, "a".repeat(64));
        var otherOwner = new ReceiptPolicy.Request(UUID.randomUUID(), request.requestId(), request.operation(), request.canonicalBodyDigest());
        var otherKey = new ReceiptPolicy.Request(request.ownerId(), UUID.randomUUID(), request.operation(), request.canonicalBodyDigest());
        assertThrows(IllegalArgumentException.class, () -> ReceiptPolicy.afterOwnerLock(request, new ReceiptPolicy.Receipt<>(otherOwner, "private")));
        assertThrows(IllegalArgumentException.class, () -> ReceiptPolicy.afterOwnerLock(request, new ReceiptPolicy.Receipt<>(otherKey, "private")));
    }
}
