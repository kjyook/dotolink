package com.pinpop.myhome.application.port.in;

import java.util.Objects;

/** Closed playground failure vocabulary; only three codes carry details. */
public final class PlaygroundFailure extends RuntimeException {
    public enum Code {
        INVALID_REQUEST(400, false, false), TICKET_NOT_FOUND(404, false, true), PLAY_NOT_FOUND(404, false, true),
        CHAIN_NOT_FOUND(404, false, true), CELEBRATION_NOT_FOUND(404, false, false), NO_TICKET(409, false, true),
        DAILY_PLAY_LIMIT(409, false, true), PLAY_IN_PROGRESS(409, false, true), PLAY_ALREADY_FINALIZED(409, false, true),
        PLAY_EXPIRED(409, false, true), INSUFFICIENT_BALANCE(409, false, true),
        DAILY_LOSS_LIMIT(409, false, true), ODD_EVEN_CLOSED(409, false, true), DOUBLE_UP_UNAVAILABLE(409, false, true),
        CHAIN_EXPIRED(409, false, true), BALANCE_LIMIT(409, false, false), IDEMPOTENCY_KEY_REUSED(409, false, false),
        ACTIVITY_SYNC_PENDING(409, true, false), REQUEST_TOO_LARGE(413, false, false), PLAYGROUND_UNAVAILABLE(503, true, false);
        private final int status;
        private final boolean retryable;
        private final boolean terminalReceipt;
        Code(int status, boolean retryable, boolean terminalReceipt) { this.status = status; this.retryable = retryable; this.terminalReceipt = terminalReceipt; }
        public int status() { return status; }
        public boolean retryable() { return retryable; }
        /** Business rejections become the request's terminal receipt; transient or rolled-back ones do not. */
        public boolean terminalReceipt() { return terminalReceipt; }
    }
    private final Code code;
    private final String blockedReason;
    private final PlaygroundModels.ActivePlay activePlay;
    private final PlaygroundModels.FinalizedPlay play;

    public PlaygroundFailure(Code code) { this(code, null, null, null); }
    private PlaygroundFailure(Code code, String blockedReason, PlaygroundModels.ActivePlay activePlay, PlaygroundModels.FinalizedPlay play) {
        super(Objects.requireNonNull(code).name());
        if ((code == Code.DOUBLE_UP_UNAVAILABLE) != (blockedReason != null) || (code == Code.PLAY_IN_PROGRESS) != (activePlay != null)
                || (code == Code.PLAY_ALREADY_FINALIZED) != (play != null)) throw new IllegalArgumentException("Invalid failure details");
        this.code = code; this.blockedReason = blockedReason; this.activePlay = activePlay; this.play = play;
    }
    public static PlaygroundFailure doubleUpUnavailable(String blockedReason) { return new PlaygroundFailure(Code.DOUBLE_UP_UNAVAILABLE, Objects.requireNonNull(blockedReason), null, null); }
    public static PlaygroundFailure playInProgress(PlaygroundModels.ActivePlay play) { return new PlaygroundFailure(Code.PLAY_IN_PROGRESS, null, Objects.requireNonNull(play), null); }
    public static PlaygroundFailure alreadyFinalized(PlaygroundModels.FinalizedPlay play) { return new PlaygroundFailure(Code.PLAY_ALREADY_FINALIZED, null, null, Objects.requireNonNull(play)); }
    public Code code() { return code; }
    public String blockedReason() { return blockedReason; }
    public PlaygroundModels.ActivePlay activePlay() { return activePlay; }
    public PlaygroundModels.FinalizedPlay play() { return play; }
}
