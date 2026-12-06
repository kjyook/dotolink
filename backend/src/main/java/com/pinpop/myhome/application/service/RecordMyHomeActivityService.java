package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.pinpop.myhome.application.port.out.MyHomeActivityStore;
import com.pinpop.myhome.domain.ActivityPolicy;
import java.util.UUID;

public final class RecordMyHomeActivityService implements RecordMyHomeActivityUseCase {
    private final MyHomeActivityStore store;
    public RecordMyHomeActivityService(MyHomeActivityStore store) { this.store = store; }
    @Override public void prepareOwner(UUID owner) { store.prepareOwner(owner); }
    @Override public void recordNeutral(NeutralActivity activity) {
        if(!activity.firstEverSourceEffect()||!activity.rewardEligible())return;
        if(ActivityPolicy.eligible(true,store.cutover(),activity.dbOccurredAt(),true,true))
            store.appendNeutral(activity.ownerId(),activity.kind().name(),activity.rewardGroupId(),activity.sourceCardId(),activity.dbOccurredAt());
    }
    @Override public void record(Activity activity) {
        if (!activity.firstEverSourceEffect()) return;
        if (ActivityPolicy.eligible(true, store.cutover(), activity.dbOccurredAt(), true, true))
            store.append(activity.ownerId(), activity.kind().name(), activity.providerPlaceFk(), activity.sourceCardId(), activity.dbOccurredAt());
    }
}
