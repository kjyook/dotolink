package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.out.MyHomeStore;
import com.pinpop.myhome.domain.*;
import java.util.UUID;

/** Owner mutex is already held. A capped event has no partial effects; the prefix can commit. */
public final class MyHomeActivitySync {
    private MyHomeActivitySync() {}
    public static void consume(MyHomeStore store, UUID owner) {
        long balance = AcornPolicy.balance(store.balance(owner));
        for (var activity : store.activities(owner)) {
            if (!AcornPolicy.VERSION.equals(activity.version())) throw new MyHomeStore.Unavailable();
            int reward = ActivityPolicy.directReward(activity.kind(), store.dailyCounter(owner, activity.kind(), ActivityPolicy.day(activity.occurredAt())));
            if (reward > AcornPolicy.MAX_BALANCE - balance) break;
            balance = AcornPolicy.credit(balance, reward);
            store.applyActivity(owner, activity, reward, balance);
        }
    }
}
