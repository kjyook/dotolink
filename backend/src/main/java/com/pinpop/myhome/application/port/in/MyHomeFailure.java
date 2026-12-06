package com.pinpop.myhome.application.port.in;

import java.util.Objects;

/** Closed inbound failure vocabulary; contains no HTTP or persistence type. */
public final class MyHomeFailure extends RuntimeException {
    public enum Code {
        INVALID_REQUEST, ITEM_NOT_FOUND, QUEST_NOT_FOUND, REVISION_CONFLICT, CATALOG_VERSION_UNSUPPORTED,
        OFFER_CHANGED, ITEM_NOT_OWNED, INSUFFICIENT_BALANCE, QUEST_NOT_COMPLETE, QUEST_EXPIRED,
        IDEMPOTENCY_KEY_REUSED, ACTIVITY_SYNC_PENDING, BALANCE_LIMIT, HOME_UNAVAILABLE
    }
    private final Code code;
    private final MyHomeModels.Customization currentCustomization;
    private final MyHomeModels.Offer currentOffer;
    public MyHomeFailure(Code code, MyHomeModels.Customization currentCustomization, MyHomeModels.Offer currentOffer) {
        super(Objects.requireNonNull(code).name());
        if ((code == Code.REVISION_CONFLICT) != (currentCustomization != null)
                || (code == Code.OFFER_CHANGED) != (currentOffer != null)) throw new IllegalArgumentException("Invalid failure details");
        this.code = code; this.currentCustomization = currentCustomization; this.currentOffer = currentOffer;
    }
    public Code code() { return code; }
    public MyHomeModels.Customization currentCustomization() { return currentCustomization; }
    public MyHomeModels.Offer currentOffer() { return currentOffer; }
    public boolean retryable() { return code == Code.ACTIVITY_SYNC_PENDING || code == Code.BALANCE_LIMIT || code == Code.HOME_UNAVAILABLE; }
}
