package com.pinpop.myhome.infrastructure;

import com.pinpop.myhome.application.port.out.PlaygroundRandom;
import java.security.SecureRandom;

public final class SecurePlaygroundRandom implements PlaygroundRandom {
    private final SecureRandom random = new SecureRandom();

    @Override public int nextInt(int bound) { return random.nextInt(bound); }

    @Override public byte[] seed() {
        byte[] seed = new byte[16];
        random.nextBytes(seed);
        return seed;
    }
}
