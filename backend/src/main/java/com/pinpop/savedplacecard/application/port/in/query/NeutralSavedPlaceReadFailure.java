package com.pinpop.savedplacecard.application.port.in.query;
public final class NeutralSavedPlaceReadFailure extends RuntimeException {
    public enum Code { PLACE_DATA_EPOCH_CHANGED,PLACE_DATA_RIGHTS_UNAVAILABLE }
    private final Code code;
    public NeutralSavedPlaceReadFailure(Code code){super("neutral saved place unavailable");this.code=java.util.Objects.requireNonNull(code);}
    public Code code(){return code;}
}
