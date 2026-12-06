package com.pinpop.myhome.application.port.in;

import java.util.UUID;

/** Terminal representations are opaque and immutable, including historical receipt replay. */
public interface MyHomeEconomyUseCase {
    MyHomeStorageUseCase.Reply attend(MyHomeCommands.Attendance command);
    MyHomeStorageUseCase.Reply purchase(MyHomeCommands.Purchase command);
    MyHomeStorageUseCase.Reply claim(MyHomeCommands.QuestClaim command);
    record Decision(UUID requestId, String outcome, int amount, boolean purchase, MyHomeModels.State home,
                    MyHomeFailure.Code rejection, MyHomeModels.Offer currentOffer) {}
}
