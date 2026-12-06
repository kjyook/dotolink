package com.pinpop.clientreleasepolicy.application.port.in;

@FunctionalInterface
public interface ReadClientReleasePolicy {
    ClientReleasePolicy read();
}
