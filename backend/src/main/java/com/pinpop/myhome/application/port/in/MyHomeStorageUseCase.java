package com.pinpop.myhome.application.port.in;

import java.util.UUID;

/** W3 storage boundary. The immutable receipt representation is interpreted only by the inbound adapter. */
public interface MyHomeStorageUseCase {
    MyHomeModels.State getHome(UUID ownerId, MyHomeModels.CatalogContract contract);
    default MyHomeModels.State getDailyWeeklyHome(UUID ownerId, MyHomeModels.CatalogContract contract) { throw new MyHomeFailure(MyHomeFailure.Code.HOME_UNAVAILABLE, null, null); }
    default MyHomeModels.State getCurrentPeriodHome(UUID ownerId, MyHomeModels.CatalogContract contract) { throw new MyHomeFailure(MyHomeFailure.Code.HOME_UNAVAILABLE, null, null); }
    MyHomeModels.Catalog getCatalog(UUID ownerId, MyHomeModels.CatalogContract contract);
    Reply customize(MyHomeCommands.Customize command);

    record Reply(byte[] representation) {
        public Reply { representation = representation.clone(); }
        @Override public byte[] representation() { return representation.clone(); }
    }
    /** Semantic input to the inbound adapter's encoder, used only for a new terminal result. */
    record Decision(UUID requestId, MyHomeModels.Customization customization, MyHomeFailure.Code rejection) {}
}
