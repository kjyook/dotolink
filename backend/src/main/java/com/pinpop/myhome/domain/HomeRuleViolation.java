package com.pinpop.myhome.domain;

/** Sanitized business failure; HTTP mapping belongs to a future inbound adapter. */
public final class HomeRuleViolation extends RuntimeException {
    public enum Reason {
        INVALID_REQUEST(false, false), ITEM_NOT_FOUND(true, false), QUEST_NOT_FOUND(true, false),
        REVISION_CONFLICT(true, false), CATALOG_VERSION_UNSUPPORTED(true, false), OFFER_CHANGED(true, false),
        ITEM_NOT_OWNED(true, false), INSUFFICIENT_BALANCE(true, false), QUEST_NOT_COMPLETE(true, false),
        QUEST_EXPIRED(true, false), IDEMPOTENCY_KEY_REUSED(false, false),
        ACTIVITY_SYNC_PENDING(false, true), BALANCE_LIMIT(false, true), HOME_UNAVAILABLE(false, true);

        private final boolean terminalReceipt;
        private final boolean retryable;
        Reason(boolean terminalReceipt, boolean retryable) {
            this.terminalReceipt = terminalReceipt;
            this.retryable = retryable;
        }
        public boolean terminalReceipt() { return terminalReceipt; }
        public boolean retryable() { return retryable; }
    }
    private final Reason reason;
    public HomeRuleViolation(Reason reason) { super(reason.name()); this.reason = reason; }
    public Reason reason() { return reason; }
}
