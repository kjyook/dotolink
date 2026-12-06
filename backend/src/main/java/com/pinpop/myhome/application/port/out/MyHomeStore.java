package com.pinpop.myhome.application.port.out;

import com.pinpop.myhome.domain.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** All methods run inside the bootstrap-owned READ COMMITTED owner transaction. */
public interface MyHomeStore {
    void lockActiveOwner(UUID ownerId);
    /** Any supported, consistently migrated release (my-home-v3 with no V58 history row, or my-home-v4 with only a successful V58). */
    Instant requireRelease();
    /** The v3 contract runs on either release; the v4 contract requires the migrated v4 release. */
    Instant requireRelease(HomeCatalog.Contract contract);
    void bootstrap(UUID ownerId);
    HomeSnapshot.Customization customization(UUID ownerId);
    Set<String> inventory(UUID ownerId);
    long balance(UUID ownerId);
    List<HomeSnapshot.Quest> quests(UUID ownerId, Instant now);
    default List<HomeSnapshot.Quest> dailyWeeklyQuests(UUID owner, Instant now) { throw new Unavailable(); }
    AcornPolicy.Pending pending(UUID ownerId, long balance);
    void save(UUID ownerId, HomeSnapshot.Customization next);
    ReceiptPolicy.Receipt<byte[]> receipt(UUID ownerId, UUID requestId);
    byte[] record(ReceiptPolicy.Request request, HomeSnapshot.Terminal decision);
    byte[] recordMonetary(ReceiptPolicy.Request request, HomeSnapshot.MonetaryTerminal decision);
    List<HomeSnapshot.Activity> activities(UUID owner);
    int dailyCounter(UUID owner, ActivityPolicy.Kind kind, LocalDate day);
    void applyActivity(UUID owner, HomeSnapshot.Activity activity, int reward, long balance);
    boolean attended(UUID owner, LocalDate day);
    void attend(UUID owner, Instant now, long nextBalance);
    void purchase(UUID owner, String item, int amount, long nextBalance);
    HomeSnapshot.Quest quest(UUID owner, QuestPolicy.Definition definition, String period);
    void claim(UUID owner, HomeSnapshot.Quest quest, Instant now, long nextBalance);
    default HomeSnapshot.State snapshot(UUID owner, Instant now) {
        return snapshot(owner, now, false);
    }
    default HomeSnapshot.State snapshot(UUID owner, Instant now, boolean dailyWeekly) {
        long current = balance(owner);
        return new HomeSnapshot.State(now, customization(owner), current, inventory(owner), dailyWeekly ? dailyWeeklyQuests(owner, now) : quests(owner, now), pending(owner, current));
    }

    final class InactiveOwner extends RuntimeException {}
    final class Unavailable extends RuntimeException {}
}
