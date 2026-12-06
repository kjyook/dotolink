package com.pinpop.myhome.application.port.in;

import java.util.UUID;

/** Default-off composition and transaction implementations arrive in W3/W4.
 * Each mutation requires live auth/policy, strict syntax, common owner lock, then fresh receipt lookup.
 * Terminal replay precedes bootstrap, journal consumption and every new business decision.
 * A returned terminal snapshot is historical; clients GET current state after resolving an outcome.
 */
public interface MyHomeUseCase {
    MyHomeModels.State getHome(UUID authenticatedOwnerId);
    MyHomeModels.Catalog getCatalog(UUID authenticatedOwnerId);
    MyHomeModels.Saved customize(MyHomeCommands.Customize command);
    MyHomeModels.Attendance attend(MyHomeCommands.Attendance command);
    MyHomeModels.Purchase purchase(MyHomeCommands.Purchase command);
    MyHomeModels.Claim claim(MyHomeCommands.QuestClaim command);
}
