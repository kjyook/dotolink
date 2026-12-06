package com.pinpop.auth.application.port.in.login;

/** W2 supplies this only after account deletion/revoke and retained-token readers are connected. */
public interface AppleRevocationReadiness {
    boolean ready();
}
