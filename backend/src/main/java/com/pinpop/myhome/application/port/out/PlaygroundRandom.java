package com.pinpop.myhome.application.port.out;

/** Uniform randomness; production is SecureRandom, tests inject fixed draws. */
public interface PlaygroundRandom {
    /** Uniform in {@code [0, bound)}. */
    int nextInt(int bound);
    byte[] seed();
}
